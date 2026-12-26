package com.bubbl.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Armazena miniaturas das capas em `filesDir/covers/<sha1(key)>.jpg` (~240px de largura).
 * Helpers puros ficam isolados para serem testáveis em JVM.
 */
object CoverStore {

    private const val DIR = "covers"
    private const val TARGET_WIDTH = 240
    private const val MAX_HEIGHT = 480
    private const val JPEG_QUALITY = 85

    fun fileFor(ctx: Context, key: String): File =
        File(File(ctx.filesDir, DIR), fileNameFor(key))

    fun deleteFor(ctx: Context, key: String) {
        runCatching { fileFor(ctx, key).delete() }
    }

    /** Gera a capa da primeira página em disco caso ainda não exista. */
    fun saveIfMissing(ctx: Context, key: String, firstPage: Uri) {
        val out = fileFor(ctx, key)
        if (out.isFile) return
        runCatching {
            out.parentFile?.mkdirs()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(firstPage)?.use {
                BitmapFactory.decodeStream(it, null, bounds) // só dimensões: devolve sempre null
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return

            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, TARGET_WIDTH, MAX_HEIGHT)
            }
            val decoded = ctx.contentResolver.openInputStream(firstPage)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return

            var finalBmp: Bitmap = decoded
            val tmp = File(out.parentFile, "${out.name}.tmp")
            try {
                if (decoded.width > TARGET_WIDTH || decoded.height > MAX_HEIGHT) {
                    val scale = minOf(
                        TARGET_WIDTH.toFloat() / decoded.width,
                        MAX_HEIGHT.toFloat() / decoded.height
                    ).coerceAtMost(1f)
                    val w = (decoded.width * scale).toInt().coerceAtLeast(1)
                    val h = (decoded.height * scale).toInt().coerceAtLeast(1)
                    finalBmp = Bitmap.createScaledBitmap(decoded, w, h, true)
                }
                FileOutputStream(tmp).use { fos ->
                    finalBmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
                }
                if (!tmp.renameTo(out)) {
                    tmp.copyTo(out, overwrite = true)
                }
            } finally {
                if (finalBmp !== decoded) decoded.recycle()
                finalBmp.recycle()
                tmp.delete()
            }
        }
    }

    // ---- helpers puros (testáveis em JVM) ----

    internal fun fileNameFor(key: String): String = "${sha1(key)}.jpg"

    internal fun sha1(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                if (v < 0x10) append('0')
                append(v.toString(16))
            }
        }
    }

    internal fun computeInSampleSize(srcWidth: Int, targetWidth: Int): Int {
        if (srcWidth <= 0 || targetWidth <= 0) return 1
        var sample = 1
        while (srcWidth / (sample * 2) >= targetWidth) {
            sample *= 2
        }
        return sample
    }

    internal fun computeInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        targetWidth: Int,
        maxHeight: Int
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || targetWidth <= 0 || maxHeight <= 0) return 1
        var sample = 1
        while (srcWidth / (sample * 2) >= targetWidth || srcHeight / (sample * 2) >= maxHeight) {
            sample *= 2
        }
        return sample
    }

    internal fun scaledHeight(srcWidth: Int, srcHeight: Int, targetWidth: Int): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || targetWidth <= 0) return 1
        return (srcHeight.toFloat() * targetWidth / srcWidth).toInt().coerceAtLeast(1)
    }
}
