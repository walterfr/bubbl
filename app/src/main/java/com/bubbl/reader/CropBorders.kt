package com.bubbl.reader

import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Detecção de margens uniformes (brancas ou pretas) e cache por Uri do retângulo
 * de recorte na resolução original.
 *
 * [contentBounds] é puro (sem dependências Android em tempo de execução) para
 * permitir testes unitários diretos na JVM.
 */
object CropBorders {

    /** Fração máxima de pixels ruidosos tolerados numa linha/coluna de margem. */
    private const val MAX_NOISE_FRAC = 0.01f

    /** Recorte mínimo total por eixo (1%) para valer a pena aplicar o crop. */
    private const val MIN_CROP_FRAC = 0.01f

    /** Caixa de conteúdo em coordenadas [left, right) x [top, bottom). */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    // Cache em processo preenchido pelo CroppingRegionDecoder na leitura da página.
    private val cache = ConcurrentHashMap<String, Rect>()

    /**
     * Deslocamento (left, top) do recorte aplicado em [uri], ou `(0, 0)` se não
     * houver recorte. Útil para converter toques da view recortada para a imagem
     * original (ex.: detecção de balões).
     */
    fun offsetFor(uri: Uri): Point {
        val r = cache[uri.toString()] ?: return Point(0, 0)
        return Point(r.left, r.top)
    }

    internal fun cropFor(uri: Uri): Rect? = cache[uri.toString()]

    internal fun putCrop(uri: Uri, rect: Rect?) {
        val key = uri.toString()
        if (rect == null) cache.remove(key) else cache[key] = Rect(rect)
    }

    /** Limpa o cache de recortes ao trocar/fechar o livro. */
    internal fun clear() {
        cache.clear()
    }

    /**
     * Varre a partir de cada borda para dentro enquanto a linha/coluna for
     * quase uniforme branca OU quase uniforme preta (luminância dentro de [tol]
     * da cor da borda, tolerando até 1% de pixels ruidosos).
     *
     * Nunca recorta mais que [maxCropFrac] por lado. Retorna `null` se a entrada
     * for degenerada ou se o recorte encontrado for desprezível (< 1% por eixo).
     */
    fun contentBounds(
        px: IntArray,
        w: Int,
        h: Int,
        tol: Int = 24,
        maxCropFrac: Float = 0.25f
    ): Box? {
        if (w <= 0 || h <= 0 || px.size < w * h || tol < 0 || maxCropFrac <= 0f) return null

        val maxV = (h * maxCropFrac).toInt().coerceAtMost(h / 2)
        val maxH = (w * maxCropFrac).toInt().coerceAtMost(w / 2)

        val top = scanHorizontalEdge(px, w, h, startRow = 0, step = 1, maxSteps = maxV, tol = tol)
        val bottom = h - scanHorizontalEdge(
            px, w, h, startRow = h - 1, step = -1,
            maxSteps = maxV.coerceAtMost(h - top - 1), tol = tol
        )
        if (top >= bottom) return null

        val left = scanVerticalEdge(px, w, top, bottom, startCol = 0, step = 1, maxSteps = maxH, tol = tol)
        val right = w - scanVerticalEdge(
            px, w, top, bottom, startCol = w - 1, step = -1,
            maxSteps = maxH.coerceAtMost(w - left - 1), tol = tol
        )
        if (left >= right) return null

        val croppedX = left + (w - right)
        val croppedY = top + (h - bottom)
        if (croppedX < w * MIN_CROP_FRAC && croppedY < h * MIN_CROP_FRAC) return null

        return Box(left, top, right, bottom)
    }

    private fun scanHorizontalEdge(
        px: IntArray,
        w: Int,
        h: Int,
        startRow: Int,
        step: Int,
        maxSteps: Int,
        tol: Int
    ): Int {
        if (maxSteps <= 0 || startRow !in 0 until h) return 0
        val edgeLum = edgeLuminanceRow(px, w, startRow)
        if (!isWhiteOrBlack(edgeLum, tol)) return 0

        val maxNoise = (w * MAX_NOISE_FRAC).toInt()
        var cropped = 0
        while (cropped < maxSteps) {
            val rowOffset = (startRow + cropped * step) * w
            var noise = 0
            var col = 0
            while (col < w) {
                if (abs(luminance(px[rowOffset + col]) - edgeLum) > tol) {
                    noise++
                    if (noise > maxNoise) return cropped
                }
                col++
            }
            cropped++
        }
        return cropped
    }

    private fun scanVerticalEdge(
        px: IntArray,
        w: Int,
        top: Int,
        bottom: Int,
        startCol: Int,
        step: Int,
        maxSteps: Int,
        tol: Int
    ): Int {
        val span = bottom - top
        if (maxSteps <= 0 || span <= 0 || startCol !in 0 until w) return 0
        val edgeLum = edgeLuminanceCol(px, w, top, bottom, startCol)
        if (!isWhiteOrBlack(edgeLum, tol)) return 0

        val maxNoise = (span * MAX_NOISE_FRAC).toInt()
        var cropped = 0
        while (cropped < maxSteps) {
            val col = startCol + cropped * step
            var noise = 0
            var row = top
            while (row < bottom) {
                if (abs(luminance(px[row * w + col]) - edgeLum) > tol) {
                    noise++
                    if (noise > maxNoise) return cropped
                }
                row++
            }
            cropped++
        }
        return cropped
    }

    private fun edgeLuminanceRow(px: IntArray, w: Int, row: Int): Int {
        val hist = IntArray(256)
        val base = row * w
        for (c in 0 until w) hist[luminance(px[base + c])]++
        return medianFromHist(hist, w)
    }

    private fun edgeLuminanceCol(px: IntArray, w: Int, top: Int, bottom: Int, col: Int): Int {
        val hist = IntArray(256)
        for (r in top until bottom) hist[luminance(px[r * w + col])]++
        return medianFromHist(hist, bottom - top)
    }

    private fun medianFromHist(hist: IntArray, total: Int): Int {
        val half = total / 2
        var acc = 0
        for (i in 0..255) {
            acc += hist[i]
            if (acc > half) return i
        }
        return 0
    }

    private fun isWhiteOrBlack(lum: Int, tol: Int): Boolean =
        lum >= 255 - tol || lum <= tol

    private fun luminance(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (77 * r + 150 * g + 29 * b) shr 8
    }
}
