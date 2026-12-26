package com.bubbl.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder

/**
 * [ImageRegionDecoder] que envolve o [SkiaImageRegionDecoder] removendo margens
 * uniformes (brancas ou pretas) detectadas por [CropBorders].
 *
 * Na inicialização, decodifica uma subamostra (~400 px), calcula os limites do
 * conteúdo, escala para a resolução original e registra no cache de [CropBorders].
 * Cada chamada a [decodeRegion] desloca o retângulo pedido pela origem do recorte.
 *
 * Uso:
 * `ssiv.setRegionDecoderFactory(CompatDecoderFactory(CroppingRegionDecoder::class.java))`
 */
class CroppingRegionDecoder @JvmOverloads constructor(
    bitmapConfig: Bitmap.Config? = null
) : ImageRegionDecoder {

    companion object {
        private const val ANALYSIS_TARGET_PX = 400
        private const val MIN_SAMPLE_DIM_PX = 64
    }

    private val delegate = if (bitmapConfig != null) {
        SkiaImageRegionDecoder(bitmapConfig)
    } else {
        SkiaImageRegionDecoder()
    }

    private var cropLeft = 0
    private var cropTop = 0

    override fun init(context: Context, uri: Uri): Point {
        val fullSize = delegate.init(context, uri)
        val fullW = fullSize.x
        val fullH = fullSize.y
        if (fullW <= 0 || fullH <= 0) {
            CropBorders.putCrop(uri, null)
            return fullSize
        }

        val sample = decodeSubsample(context, uri, fullW, fullH)
        if (sample == null) {
            cropLeft = 0
            cropTop = 0
            CropBorders.putCrop(uri, null)
            return fullSize
        }

        val sw = sample.width
        val sh = sample.height
        val px = IntArray(sw * sh)
        sample.getPixels(px, 0, sw, 0, 0, sw, sh)
        sample.recycle()

        val box = CropBorders.contentBounds(px, sw, sh)
        if (box == null) {
            cropLeft = 0
            cropTop = 0
            CropBorders.putCrop(uri, null)
            return fullSize
        }

        val left = (box.left.toLong() * fullW / sw).toInt().coerceIn(0, fullW - 1)
        val top = (box.top.toLong() * fullH / sh).toInt().coerceIn(0, fullH - 1)
        val right = (box.right.toLong() * fullW / sw).toInt().coerceIn(left + 1, fullW)
        val bottom = (box.bottom.toLong() * fullH / sh).toInt().coerceIn(top + 1, fullH)

        val cropRect = Rect(left, top, right, bottom)
        cropLeft = left
        cropTop = top
        CropBorders.putCrop(uri, cropRect)
        return Point(cropRect.width(), cropRect.height())
    }

    override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap {
        val shifted = Rect(
            sRect.left + cropLeft,
            sRect.top + cropTop,
            sRect.right + cropLeft,
            sRect.bottom + cropTop
        )
        return delegate.decodeRegion(shifted, sampleSize)
    }

    override fun isReady(): Boolean = delegate.isReady

    override fun recycle() = delegate.recycle()

    private fun decodeSubsample(context: Context, uri: Uri, fullW: Int, fullH: Int): Bitmap? {
        val maxDim = maxOf(fullW, fullH)
        val minDim = minOf(fullW, fullH)
        var sample = 1
        while (maxDim / (sample * 2) >= ANALYSIS_TARGET_PX && minDim / (sample * 2) >= MIN_SAMPLE_DIM_PX) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
    }
}
