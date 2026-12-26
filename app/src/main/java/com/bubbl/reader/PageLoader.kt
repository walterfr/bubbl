package com.bubbl.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry

/** Progresso da carga: (páginas prontas, total ou nulo se desconhecido). */
typealias LoadProgress = (done: Int, total: Int?) -> Unit

/**
 * Converte qualquer entrada (arquivo comic ou pasta) numa lista ordenada de Uris de página.
 * Estratégia única: extrai/renderiza tudo para o noBackupFilesDir como imagens e devolve file:// Uris,
 * assim o SubsamplingScaleImageView faz tiling nativo em qualquer formato.
 *
 * As cargas são `suspend` e canceláveis (checam o Job a cada página). [LoadProgress] recebe
 * páginas prontas e o total (nulo quando desconhecido, como no ZIP lido por stream);
 * é chamado na thread de IO — quem atualiza UI deve repostar na main.
 */
object PageLoader {

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private const val MAX_COMIC_INFO_BYTES = 512 * 1024

    class UnsupportedFormat(msg: String) : Exception(msg)

    /** Ordena páginas de forma natural: 1,2,10 (não 1,10,2). Extraído p/ ser testável. */
    val naturalOrder = Comparator<String> { a, b -> compareNatural(a, b) }

    fun compareNatural(a: String, b: String): Int {
        var i = 0; var j = 0
        val sa = a.lowercase(); val sb = b.lowercase()
        while (i < sa.length && j < sb.length) {
            val ca = sa[i]; val cb = sb[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ni = i; while (ni < sa.length && sa[ni].isDigit()) ni++
                var nj = j; while (nj < sb.length && sb[nj].isDigit()) nj++
                // compara numericamente ignorando zeros à esquerda
                val na = sa.substring(i, ni).trimStart('0').ifEmpty { "0" }
                val nb = sb.substring(j, nj).trimStart('0').ifEmpty { "0" }
                if (na.length != nb.length) return na.length - nb.length
                val cmp = na.compareTo(nb)
                if (cmp != 0) return cmp
                i = ni; j = nj
            } else {
                if (ca != cb) return ca - cb
                i++; j++
            }
        }
        return (sa.length - i) - (sb.length - j)
    }

    /** Chamada em thread de IO. Devolve páginas prontas. */
    suspend fun load(ctx: Context, uri: Uri, onProgress: LoadProgress = { _, _ -> }): List<Uri> {
        val name = displayName(ctx, uri)
        BookHolder.title = name.substringBeforeLast('.')
        val sourceKey = uri.toString()
        val bookDir = bookDir(ctx)

        cachedPagesIn(bookDir, sourceKey)?.let { cached ->
            readCachedTitle(bookDir)?.let { BookHolder.title = it }
            onProgress(cached.size, cached.size)
            return cached.map { Uri.fromFile(it) }
        }

        val work = freshDir(ctx)
        val ext = extensionOf(ctx, uri, name)
        val files = when {
            ext in IMAGE_EXT -> listOf(copyToFile(ctx, uri, File(work, "0.$ext"))).also { onProgress(1, 1) }
            ext == "cbz" || ext == "zip" || ext == "epub" -> fromZip(ctx, uri, work, onProgress)
            ext in setOf("cbr", "rar", "cb7", "7z", "cbt", "tar") -> fromArchive(ctx, uri, work, onProgress)
            ext == "pdf" -> fromPdf(ctx, uri, work, onProgress)
            else -> throw UnsupportedFormat("Formato não suportado: .$ext")
        }
        writeCacheManifest(work, sourceKey, files)
        writeCachedTitle(work, BookHolder.title)
        return files.map { Uri.fromFile(it) }
    }

    /**
     * Devolve as páginas em cache se `.source` bater com [expectedSourceKey] e todos os
     * arquivos listados no manifesto existirem; caso contrário, devolve `null`.
     */
    internal fun cachedPagesIn(dir: File, expectedSourceKey: String): List<File>? {
        val manifest = File(dir, ".source")
        if (!manifest.isFile) return null
        val lines = manifest.readLines()
        if (lines.size < 2 || lines[0] != expectedSourceKey) return null
        val files = lines.drop(1).filter { it.isNotEmpty() }.map { File(dir, it) }
        return files.takeIf { it.isNotEmpty() && it.all(File::isFile) }
    }

    /** Grava `.source` (linha 1 = chave da origem, linhas 2..N = nomes na ordem final) após extração. */
    internal fun writeCacheManifest(dir: File, sourceKey: String, files: List<File>) {
        File(dir, ".source").writeText(
            buildString {
                append(sourceKey)
                for (f in files) append('\n').append(f.name)
            }
        )
    }

    internal fun readCachedTitle(dir: File): String? {
        val f = File(dir, ".title")
        if (!f.isFile) return null
        return f.readText().trim().takeIf { it.isNotEmpty() }
    }

    internal fun writeCachedTitle(dir: File, title: String) {
        val clean = title.trim()
        if (clean.isNotEmpty()) File(dir, ".title").writeText(clean)
    }

    /** Pasta escolhida via ACTION_OPEN_DOCUMENT_TREE. */
    suspend fun loadFolder(ctx: Context, treeUri: Uri, onProgress: LoadProgress = { _, _ -> }): List<Uri> {
        val dir = DocumentFile.fromTreeUri(ctx, treeUri)
            ?: throw UnsupportedFormat("Pasta inválida")
        BookHolder.title = dir.name ?: "Pasta"
        val files = dir.listFiles()
        // cada name/isFile é uma consulta ao provider: progresso e cancelamento por item
        val images = mutableListOf<Pair<String, Uri>>()
        files.forEachIndexed { i, f ->
            currentCoroutineContext().ensureActive()
            val name = f.name ?: ""
            if (f.isFile && name.substringAfterLast('.', "").lowercase() in IMAGE_EXT) images.add(name to f.uri)
            onProgress(i + 1, files.size)
        }
        return images.sortedWith(compareBy(naturalOrder) { it.first }).map { it.second }
    }

    // ---- formatos ----

    private suspend fun fromZip(ctx: Context, uri: Uri, work: File, onProgress: LoadProgress): List<File> {
        val out = mutableListOf<Pair<String, File>>()
        ctx.contentResolver.openInputStream(uri)!!.use { ins ->
            ZipInputStream(ins).use { zip ->
                var e = zip.nextEntry
                var idx = 0
                while (e != null) {
                    currentCoroutineContext().ensureActive()
                    val entryName = e.name
                    if (!e.isDirectory) {
                        if (isComicInfo(entryName)) {
                            applyComicInfo(readBoundedBytes(zip, MAX_COMIC_INFO_BYTES))
                        } else if (entryName.substringAfterLast('.', "").lowercase() in IMAGE_EXT) {
                            val f = File(work, "%05d_%s".format(idx++, entryName.substringAfterLast('/')))
                            FileOutputStream(f).use { zip.copyTo(it) }
                            out.add(entryName to f)
                            onProgress(out.size, null) // stream: total desconhecido
                        }
                    }
                    zip.closeEntry()
                    e = zip.nextEntry
                }
            }
        }
        if (out.isEmpty()) throw UnsupportedFormat("Nenhuma imagem no arquivo")
        return out.sortedWith(compareBy(naturalOrder) { it.first }).map { it.second }
    }

    /** CBR/RAR (RAR4/RAR5), CB7/7z e CBT/TAR via libarchive (100% FOSS). */
    private suspend fun fromArchive(ctx: Context, uri: Uri, work: File, onProgress: LoadProgress): List<File> {
        val tmp = copyToFile(ctx, uri, File(work, "_in.arc"))
        val out = mutableListOf<Pair<String, File>>()
        try {
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                val archive = Archive.readNew()
                try {
                    Archive.setCharset(archive, Charsets.UTF_8.name().toByteArray())
                    Archive.readSupportFilterAll(archive)
                    Archive.readSupportFormatAll(archive)
                    Archive.readOpenFd(archive, pfd.fd, 16384L)
                    val buf = ByteBuffer.allocateDirect(65536)
                    var idx = 0
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val entry = Archive.readNextHeader(archive)
                        if (entry == 0L) break
                        if (ArchiveEntry.filetype(entry) != ArchiveEntry.AE_IFREG) continue
                        val rawName = ArchiveEntry.pathnameUtf8(entry)
                            ?: ArchiveEntry.pathname(entry)?.decodeToString()
                            ?: continue
                        val entryName = rawName.replace('\\', '/')
                        if (isComicInfo(entryName)) {
                            val bos = ByteArrayOutputStream()
                            val chunk = ByteArray(4096)
                            while (bos.size() < MAX_COMIC_INFO_BYTES) {
                                buf.clear()
                                Archive.readData(archive, buf)
                                val n = buf.position()
                                if (n == 0) break
                                buf.flip()
                                var rem = minOf(n, MAX_COMIC_INFO_BYTES - bos.size())
                                while (rem > 0) {
                                    val step = minOf(rem, chunk.size)
                                    buf.get(chunk, 0, step)
                                    bos.write(chunk, 0, step)
                                    rem -= step
                                }
                            }
                            applyComicInfo(bos.toByteArray())
                            continue
                        }
                        if (entryName.substringAfterLast('.', "").lowercase() !in IMAGE_EXT) continue
                        val f = File(work, "%05d_%s".format(idx++, entryName.substringAfterLast('/')))
                        FileOutputStream(f).use { fos ->
                            val ch = fos.channel
                            while (true) {
                                buf.clear()
                                Archive.readData(archive, buf)
                                if (buf.position() == 0) break
                                buf.flip()
                                while (buf.hasRemaining()) ch.write(buf)
                            }
                        }
                        out.add(entryName to f)
                        onProgress(out.size, null)
                    }
                } finally {
                    Archive.readFree(archive)
                }
            }
        } finally {
            tmp.delete()
        }
        if (out.isEmpty()) throw UnsupportedFormat("Nenhuma imagem no arquivo")
        return out.sortedWith(compareBy(naturalOrder) { it.first }).map { it.second }
    }

    private suspend fun fromPdf(ctx: Context, uri: Uri, work: File, onProgress: LoadProgress): List<File> {
        val tmp = copyToFile(ctx, uri, File(work, "_in.pdf"))
        val pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
        val pages = mutableListOf<File>()
        PdfRenderer(pfd).use { renderer ->
            for (i in 0 until renderer.pageCount) {
                currentCoroutineContext().ensureActive()
                renderer.openPage(i).use { page ->
                    // ~2000px de largura p/ leitura nítida sem estourar memória
                    val scale = (2000f / page.width).coerceIn(1f, 4f)
                    val w = (page.width * scale).toInt()
                    val h = (page.height * scale).toInt()
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val f = File(work, "%05d.jpg".format(i))
                    FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                    bmp.recycle()
                    pages.add(f)
                    onProgress(pages.size, renderer.pageCount)
                }
            }
        }
        tmp.delete()
        if (pages.isEmpty()) throw UnsupportedFormat("PDF sem páginas")
        return pages
    }

    // ---- util ----

    private fun isComicInfo(entryName: String): Boolean =
        entryName.replace('\\', '/').substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true)

    private fun applyComicInfo(bytes: ByteArray) {
        ComicInfo.parse(bytes)?.displayTitle()?.let { BookHolder.title = it }
    }

    private fun readBoundedBytes(ins: InputStream, limit: Int): ByteArray {
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (total < limit) {
            val n = ins.read(buf, 0, minOf(buf.size, limit - total))
            if (n <= 0) break
            bos.write(buf, 0, n)
            total += n
        }
        return bos.toByteArray()
    }

    /** Fora do cacheDir: com pouco espaço, o Android apagaria o livro durante a leitura. */
    private fun bookDir(ctx: Context) = File(ctx.noBackupFilesDir, "book")

    private fun freshDir(ctx: Context): File {
        File(ctx.cacheDir, "book").deleteRecursively() // local usado até a 0.3.0
        val d = bookDir(ctx)
        if (d.exists()) d.deleteRecursively()
        d.mkdirs()
        return d
    }

    private fun copyToFile(ctx: Context, uri: Uri, dest: File): File {
        ctx.contentResolver.openInputStream(uri)!!.use { ins ->
            FileOutputStream(dest).use { ins.copyTo(it) }
        }
        return dest
    }

    /** Extensão pelo nome; sem extensão conhecida (comum no "Abrir com"), deduz pelo MIME. */
    private fun extensionOf(ctx: Context, uri: Uri, name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext in IMAGE_EXT || ext in setOf("cbz", "zip", "epub", "cbr", "rar", "cb7", "7z", "cbt", "tar", "pdf")) return ext
        val mime = ctx.contentResolver.getType(uri)?.lowercase() ?: return ext
        return when (mime) {
            "application/vnd.comicbook+zip", "application/x-cbz" -> "cbz"
            "application/vnd.comicbook-rar", "application/x-cbr",
            "application/x-rar-compressed", "application/vnd.rar" -> "cbr"
            "application/x-cb7", "application/x-7z-compressed" -> "cb7"
            "application/x-cbt", "application/x-tar" -> "cbt"
            "application/zip" -> "zip"
            "application/epub+zip" -> "epub"
            "application/pdf" -> "pdf"
            "image/x-ms-bmp" -> "bmp"
            else -> mime.removePrefix("image/").takeIf { mime.startsWith("image/") && it in IMAGE_EXT } ?: ext
        }
    }

    private fun displayName(ctx: Context, uri: Uri): String {
        if (uri.scheme == "file") return File(uri.path!!).name
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) return c.getString(i)
        }
        return uri.lastPathSegment ?: "livro"
    }
}
