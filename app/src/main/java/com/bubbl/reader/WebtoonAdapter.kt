package com.bubbl.reader

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Adapter para modo webtoon (rolagem vertical contínua em [RecyclerView]).
 *
 * Cada item decodifica sua imagem em `Dispatchers.IO` usando `inSampleSize`
 * ajustado à largura do [RecyclerView], preservando as dimensões originais
 * (`srcW`, `srcH`) para mapear toques de volta à imagem fonte (ex.: balões).
 *
 * ponytail: páginas muito altas são subamostradas pela largura da tela (e limitadas
 * a [MAX_BITMAP_HEIGHT] px para evitar falha de textura GL); upgrade = view webtoon
 * com tiling por faixas verticais.
 */
class WebtoonAdapter(
    private val pages: List<Uri>,
    private val onTap: (view: ImageView, uri: Uri, srcX: Float, srcY: Float, srcW: Int, srcH: Int) -> Unit,
    externalScope: CoroutineScope? = null,
    /** Imagem pronta: posição e proporção altura/largura do item. */
    private val onPageReady: (position: Int, aspect: Float) -> Unit = { _, _ -> }
) : RecyclerView.Adapter<WebtoonAdapter.VH>() {

    companion object {
        private const val MAX_BITMAP_HEIGHT = 4096
        private const val MIN_FALLBACK_WIDTH = 256
    }

    private val ownedJob = SupervisorJob(externalScope?.coroutineContext?.get(Job))
    private val scope = CoroutineScope(
        (externalScope?.coroutineContext ?: Dispatchers.Main.immediate) + ownedJob
    )
    private var attachedWidth = 0
    private val layoutListener = android.view.View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        if (v.width > 0) attachedWidth = v.width
    }

    class VH(val image: ImageView, val placeholderMinHeight: Int) : RecyclerView.ViewHolder(image) {
        var job: Job? = null
        var bitmap: Bitmap? = null
        var boundUri: Uri? = null
        var srcW: Int = 0
        var srcH: Int = 0
    }

    private class DecodedPage(val bitmap: Bitmap, val srcW: Int, val srcH: Int)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        attachedWidth = recyclerView.width
        recyclerView.addOnLayoutChangeListener(layoutListener)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        recyclerView.removeOnLayoutChangeListener(layoutListener)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val image = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_webtoon_page, parent, false) as ImageView
        val holder = VH(image, image.minimumHeight)
        attachTap(holder)
        return holder
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        clear(holder)
        val uri = pages[position]
        holder.boundUri = uri
        holder.image.tag = uri
        holder.image.contentDescription =
            holder.image.context.getString(R.string.recent_progress, position + 1, pages.size)

        val targetW = holder.image.width.takeIf { it > 0 }
            ?: attachedWidth.takeIf { it > 0 }
            ?: holder.image.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val resolver = holder.image.context.applicationContext.contentResolver

        holder.job = scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                ensureActive()
                val res = decodeForWidth(resolver, uri, targetW)
                if (!isActive) {
                    res?.bitmap?.recycle()
                    return@withContext null
                }
                res
            } ?: return@launch

            if (holder.boundUri != uri) {
                decoded.bitmap.recycle()
                return@launch
            }
            holder.bitmap = decoded.bitmap
            holder.srcW = decoded.srcW
            holder.srcH = decoded.srcH
            // Remove altura mínima de placeholder para adjustViewBounds ajustar exatamente à proporção.
            holder.image.minimumHeight = 0
            holder.image.setImageBitmap(decoded.bitmap)
            onPageReady(position, decoded.bitmap.height.toFloat() / decoded.bitmap.width)
        }
    }

    override fun getItemCount(): Int = pages.size

    override fun onViewRecycled(holder: VH) {
        clear(holder)
    }

    /** Cancela decodificações pendentes quando o adapter não for mais usado. */
    fun release() {
        ownedJob.cancel()
    }

    private fun clear(holder: VH) {
        holder.job?.cancel()
        holder.job = null
        holder.image.setImageDrawable(null)
        holder.image.minimumHeight = holder.placeholderMinHeight
        holder.bitmap?.recycle()
        holder.bitmap = null
        holder.boundUri = null
        holder.image.tag = null
        holder.srcW = 0
        holder.srcH = 0
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTap(holder: VH) {
        val view = holder.image
        val detector = GestureDetector(
            view.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    val uri = holder.boundUri ?: return false
                    // Sem bitmap ainda (carregando/erro): ainda notifica p/ permitir alternar chrome.
                    if (holder.bitmap == null || holder.srcW <= 0 || holder.srcH <= 0) {
                        onTap(view, uri, 0f, 0f, 0, 0)
                        return true
                    }
                    val contentW = (view.width - view.paddingLeft - view.paddingRight).coerceAtLeast(1)
                    val contentH = (view.height - view.paddingTop - view.paddingBottom).coerceAtLeast(1)
                    val vx = (e.x - view.paddingLeft).coerceIn(0f, contentW.toFloat())
                    val vy = (e.y - view.paddingTop).coerceIn(0f, contentH.toFloat())
                    val srcX = vx / contentW * holder.srcW
                    val srcY = vy / contentH * holder.srcH
                    onTap(view, uri, srcX, srcY, holder.srcW, holder.srcH)
                    return true
                }
            }
        )
        view.setOnTouchListener { _, ev -> detector.onTouchEvent(ev) }
    }

    private fun decodeForWidth(resolver: ContentResolver, uri: Uri, targetW: Int): DecodedPage? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var sample = 1
        while (srcW / (sample * 2) >= targetW) sample *= 2
        while (srcH / sample > MAX_BITMAP_HEIGHT && srcW / (sample * 2) >= MIN_FALLBACK_WIDTH) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

        return DecodedPage(bmp, srcW, srcH)
    }
}
