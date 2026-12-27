package com.bubbl.reader

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.net.Uri
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Rect as OpenCvRect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.IOException
import java.io.InputStream

/**
 * Detecta o balão sob o ponto tocado, em cascata:
 * 1. flood fill local (raio limitado em torno do toque);
 * 2. grade de células anti-vazamento (fecha micro-frestas no contorno);
 * 3. contornos via OpenCV (limiar adaptativo + morfologia);
 * 4. retícula/screentone via imagem integral (média de luminância em janela);
 * 5. flood fill global.
 * A silhueta (máscara) sai de um flood fill restrito ao bbox encontrado.
 *
 * ponytail: heurística p/ balão de interior uniforme ou retícula com contorno
 * fechado (mangá P&B típico). Balão colorido/aberto pode falhar -> null, e o
 * toque único não faz nada. Upgrade: modelo ML de detecção de balão.
 */
object BalloonDetector {

    private const val WORK_MAX = 1200        // maior dimensão p/ análise (px)
    private const val TOL = 40               // tolerância de brilho no flood fill
    private const val MAX_FILL_FRAC = 0.35f  // acima disso, vazou = não é balão
    private const val MIN_FILL_RATIO = 0.40f // preenchido/bbox baixo = vazou p/ calha
    private const val MIN_BALLOON_PX = 12    // rejeita pontos de retícula / ruído minúsculo
    private const val CELL_SIZE = 3          // lado da célula (px) p/ fechar micro-frestas
    private const val TONE_RADIUS = 3        // raio da janela (7x7) p/ média de retícula
    private const val TONE_TOL = 28          // tolerância de brilho no mapa suavizado
    private const val LOCAL_SEARCH_MAX_RATIO = 0.45f // área local máxima para um balão válido
    private const val LOCAL_SEARCH_RADIUS_FACTOR = 0.5f // raio local em torno do toque

    private const val MASK_MIN_FILL = 0.20f // abaixo disso a silhueta é o bbox inteiro
    private const val EDGE = 3 // px (escala reduzida) de folga p/ considerar encostado na borda
    private const val DILATE = 3  // px (escala reduzida) p/ englobar o contorno do balão

    /** Bounding box puro (sem android.graphics, p/ ser testável em JVM). */
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    /** Resultado: retângulo na resolução original + máscara alpha no formato do balão. */
    class Detection(val rect: Rect, val mask: Bitmap)

    /** Roda em thread de background. srcW/srcH = dimensões reais da página. */
    fun detect(
        resolver: ContentResolver, uri: Uri,
        srcX: Float, srcY: Float, srcW: Int, srcH: Int
    ): Detection? {
        if (srcW <= 0 || srcH <= 0) return null
        // faixa preta em volta da página: não é toque na imagem
        if (srcX < 0f || srcY < 0f || srcX >= srcW || srcY >= srcH) return null
        val small = decodeScaled(resolver, uri) ?: return null
        try {
            val w = small.width; val h = small.height
            val px = IntArray(w * h)
            small.getPixels(px, 0, w, 0, 0, w, h)

            var sx = (srcX / srcW * w).toInt().coerceIn(0, w - 1)
            var sy = (srcY / srcH * h).toInt().coerceIn(0, h - 1)
            adjustSeed(px, w, h, sx, sy)?.let { sx = it % w; sy = it / w }

            var usedMeanLum: IntArray? = null
            val box = localBalloonBounds(px, w, h, sx, sy, TOL, MAX_FILL_FRAC, MIN_FILL_RATIO)
                ?: cellGridBounds(px, w, h, sx, sy, CELL_SIZE, TOL, MAX_FILL_FRAC, MIN_FILL_RATIO)
                ?: contourBounds(small, sx, sy)
                ?: run {
                    val mean = boxMeanLuminance(px, w, h, TONE_RADIUS)
                    screentoneBalloonBoundsFromLum(mean, w, h, sx, sy, TONE_TOL, MAX_FILL_FRAC, MIN_FILL_RATIO)
                        ?.also { usedMeanLum = mean }
                }
                ?: floodFillBounds(px, w, h, sx, sy, TOL, MAX_FILL_FRAC, MIN_FILL_RATIO)
                ?: return null
            if (spansPage(box, w, h)) return null
            // silhueta do balão dentro do bbox, qualquer que seja o detector que achou
            val seen = usedMeanLum?.let { regionMaskFromLum(it, w, h, sx, sy, TONE_TOL, box) }
                ?: regionMask(px, w, h, sx, sy, TOL, box)

            // expande o bbox p/ dar espaço ao contorno (dilatação)
            val ex0 = (box.left - DILATE).coerceAtLeast(0)
            val ey0 = (box.top - DILATE).coerceAtLeast(0)
            val ex1 = (box.right + DILATE).coerceAtMost(w)
            val ey1 = (box.bottom + DILATE).coerceAtMost(h)
            val bw = ex1 - ex0; val bh = ey1 - ey0
            if (bw < 4 || bh < 4) return null

            // máscara: opaca onde a região (dilatada) cobre = formato do balão
            val maskPx = IntArray(bw * bh)
            for (yy in 0 until bh) for (xx in 0 until bw) {
                maskPx[yy * bw + xx] = if (dilatedAt(seen, w, h, ex0 + xx, ey0 + yy, DILATE)) -1 else 0
            }
            val mask = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            mask.setPixels(maskPx, 0, bw, 0, 0, bw, bh)

            val fx = srcW.toFloat() / w; val fy = srcH.toFloat() / h
            val rect = Rect(
                (ex0 * fx).toInt().coerceIn(0, srcW - 1),
                (ey0 * fy).toInt().coerceIn(0, srcH - 1),
                (ex1 * fx).toInt().coerceIn(1, srcW),
                (ey1 * fy).toInt().coerceIn(1, srcH)
            )
            if (rect.width() <= 8 || rect.height() <= 8) { mask.recycle(); return null }
            return Detection(rect, mask)
        } finally {
            small.recycle()
        }
    }

    private fun contourBounds(bitmap: Bitmap, sx: Int, sy: Int): Bounds? {
        if (!ensureOpenCvLoaded()) return null

        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null

        val rgba = Mat()
        val gray = Mat()
        val blurred = Mat()
        val threshold = Mat()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))

        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)
            Imgproc.adaptiveThreshold(
                blurred, threshold, 255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY_INV,
                31,
                10.0
            )
            Imgproc.morphologyEx(threshold, threshold, Imgproc.MORPH_CLOSE, kernel)

            Imgproc.findContours(
                threshold,
                contours,
                hierarchy,
                Imgproc.RETR_LIST,
                Imgproc.CHAIN_APPROX_SIMPLE
            )

            val maxArea = (width * height * 0.40f).toDouble()
            val minArea = (width * height * 0.003f).toDouble()
            var best: Bounds? = null
            var bestScore = Float.NEGATIVE_INFINITY

            for (contour in contours) {
                val box = Imgproc.boundingRect(contour)
                val area = box.width * box.height
                if (area <= 0 || area < minArea || area > maxArea) continue

                val contourArea = Imgproc.contourArea(contour)
                val fillRatio = if (area > 0) contourArea / area.toDouble() else 0.0
                if (fillRatio < 0.12 || fillRatio > 0.95) continue

                val polygon = contour.toArray()
                if (!pointInsidePolygon(polygon, sx.toDouble(), sy.toDouble())) continue

                val centerX = box.x + box.width / 2.0
                val centerY = box.y + box.height / 2.0
                val distance = kotlin.math.hypot(sx - centerX, sy - centerY)
                val localRadius = maxOf(
                    24.0,
                    minOf(width.toDouble(), height.toDouble()) * LOCAL_SEARCH_RADIUS_FACTOR
                )
                if (distance > localRadius) continue

                // Bônus para contornos mais justos (balão dentro de quadro > borda do quadro)
                val tightnessBonus = (1.0f - (area.toDouble() / maxArea).toFloat()).coerceIn(0f, 1f) * 1.5f
                val score = (fillRatio.toFloat() * 4.0f) - ((distance / localRadius).toFloat() * 1.5f) + tightnessBonus
                if (score > bestScore) {
                    bestScore = score
                    best = Bounds(box.x, box.y, box.x + box.width, box.y + box.height)
                }
            }

            return best
        } catch (_: Throwable) {
            return null  // falha nativa do OpenCV: segue para o flood fill
        } finally {
            rgba.release()
            gray.release()
            blurred.release()
            threshold.release()
            hierarchy.release()
            kernel.release()
            contours.forEach { it.release() }
        }
    }

    /** Carrega o OpenCV uma vez; false se a lib nativa não carregar (sem crash). */
    private val openCvLoaded: Boolean by lazy {
        try { OpenCVLoader.initDebug() } catch (_: Throwable) { false }
    }

    private fun ensureOpenCvLoaded(): Boolean = openCvLoaded

    private fun dilatedAt(seen: BooleanArray, w: Int, h: Int, gx: Int, gy: Int, r: Int): Boolean {
        var dy = -r
        while (dy <= r) {
            var dx = -r
            while (dx <= r) {
                val nx = gx + dx; val ny = gy + dy
                if (nx in 0 until w && ny in 0 until h && seen[ny * w + nx]) return true
                dx++
            }
            dy++
        }
        return false
    }

    /** Recorte no formato do balão: recorte nítido do bbox mascarado pela silhueta. */
    fun shapedCrop(resolver: ContentResolver, uri: Uri, det: Detection): Bitmap? {
        val crop = crop(resolver, uri, det.rect)
        if (crop == null) { det.mask.recycle(); return null }
        val scaledMask = Bitmap.createScaledBitmap(det.mask, crop.width, crop.height, true)
        val out = Bitmap.createBitmap(crop.width, crop.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawBitmap(crop, 0f, 0f, null)
            drawBitmap(scaledMask, 0f, 0f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                })
        }
        crop.recycle(); scaledMask.recycle(); det.mask.recycle()
        return out
    }

    /** Recorte retangular nítido do balão em alta resolução. */
    private fun crop(resolver: ContentResolver, uri: Uri, rect: Rect): Bitmap? {
        return open(resolver, uri)?.use { ins ->
            @Suppress("DEPRECATION")
            val dec = BitmapRegionDecoder.newInstance(ins, false) ?: return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleFor(rect.width(), rect.height(), 1600)
            }
            try { dec.decodeRegion(rect, opts) } finally { dec.recycle() }
        }
    }

    // --- lógica pura, testável ---

    /** Região que vai de uma borda da página à oposta é fundo (céu, chão, margem), não balão. */
    internal fun spansPage(b: Bounds, w: Int, h: Int): Boolean =
        (b.left <= EDGE && b.right >= w - EDGE) || (b.top <= EDGE && b.bottom >= h - EDGE)

    /**
     * Busca o balão dentro de um raio local em torno do toque para evitar que um
     * fundo uniforme ou uma área grande do quadro seja aceita como balão.
     */
    fun localBalloonBounds(
        px: IntArray, w: Int, h: Int, sx: Int, sy: Int,
        tol: Int, maxFrac: Float, minFillRatio: Float = 0f
    ): Bounds? {
        if (sx !in 0 until w || sy !in 0 until h) return null
        if (w <= 0 || h <= 0) return null

        val base = lum(px[sy * w + sx])
        val n = w * h
        val maxRadius = maxOf(
            32,
            (minOf(w, h) * LOCAL_SEARCH_RADIUS_FACTOR).toInt()
        ).coerceAtMost(minOf(w, h))
        val seen = BooleanArray(n)
        val stack = IntArray(n)
        var sp = 0
        stack[sp++] = sy * w + sx
        seen[sy * w + sx] = true

        var minX = sx; var maxX = sx; var minY = sy; var maxY = sy
        var count = 0
        val limit = (n * maxFrac).toInt()

        while (sp > 0) {
            val idx = stack[--sp]
            val x = idx % w; val y = idx / w

            if (minX > x) minX = x
            if (maxX < x) maxX = x
            if (minY > y) minY = y
            if (maxY < y) maxY = y
            count++
            if (count > limit) return null

            val dxBase = x - sx; val dyBase = y - sy
            // encostou no raio: a região continua além dele (fundo) e sairia cortada; o balão
            // largo de verdade é achado inteiro adiante, pelo flood fill global
            if (dxBase * dxBase + dyBase * dyBase > (maxRadius - 1) * (maxRadius - 1)) return null

            if (x > 0)     sp = tryPushLocal(px, seen, stack, sp, idx - 1, base, tol, sx, sy, maxRadius, w)
            if (x < w - 1) sp = tryPushLocal(px, seen, stack, sp, idx + 1, base, tol, sx, sy, maxRadius, w)
            if (y > 0)     sp = tryPushLocal(px, seen, stack, sp, idx - w, base, tol, sx, sy, maxRadius, w)
            if (y < h - 1) sp = tryPushLocal(px, seen, stack, sp, idx + w, base, tol, sx, sy, maxRadius, w)
        }

        if (count == 0) return null
        val touchesAll = minX == 0 && minY == 0 && maxX == w - 1 && maxY == h - 1
        if (touchesAll) return null

        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        if (bw < MIN_BALLOON_PX || bh < MIN_BALLOON_PX) return null
        if (count < minFillRatio * bw * bh) return null
        if ((bw * bh).toFloat() > w * h * LOCAL_SEARCH_MAX_RATIO) return null
        return Bounds(minX, minY, maxX + 1, maxY + 1)
    }

    /**
     * Flood fill em grade de células: uma célula só é considerada interior quando
     * todos os seus pixels combinam com o brilho do toque. Fecha micro-frestas de
     * até `cellSize - 1` px no contorno (técnica adaptada do MihonWT).
     */
    internal fun cellGridBounds(
        px: IntArray, w: Int, h: Int, sx: Int, sy: Int,
        cellSize: Int = CELL_SIZE, tol: Int = TOL,
        maxFrac: Float = MAX_FILL_FRAC, minFillRatio: Float = MIN_FILL_RATIO
    ): Bounds? {
        if (sx !in 0 until w || sy !in 0 until h) return null
        if (w <= 0 || h <= 0 || cellSize < 2) return null

        val cols = (w + cellSize - 1) / cellSize
        val rows = (h + cellSize - 1) / cellSize
        if (cols < 3 || rows < 3) return null

        val base = lum(px[sy * w + sx])
        val gridN = cols * rows
        val matching = BooleanArray(gridN)
        for (cy in 0 until rows) {
            val py0 = cy * cellSize
            val py1 = minOf(h, py0 + cellSize)
            for (cx in 0 until cols) {
                val px0 = cx * cellSize
                val px1 = minOf(w, px0 + cellSize)
                var ok = true
                var y = py0
                while (y < py1 && ok) {
                    var x = px0
                    val rowOff = y * w
                    while (x < px1) {
                        if (kotlin.math.abs(lum(px[rowOff + x]) - base) > tol) {
                            ok = false
                            break
                        }
                        x++
                    }
                    y++
                }
                matching[cy * cols + cx] = ok
            }
        }

        var seedCx = sx / cellSize
        var seedCy = sy / cellSize
        if (!matching[seedCy * cols + seedCx]) {
            var bestDist = Int.MAX_VALUE
            var found = false
            for (dcy in -2..2) for (dcx in -2..2) {
                val ncx = seedCx + dcx
                val ncy = seedCy + dcy
                if (ncx !in 0 until cols || ncy !in 0 until rows) continue
                if (!matching[ncy * cols + ncx]) continue
                val d2 = dcx * dcx + dcy * dcy
                if (d2 < bestDist) {
                    bestDist = d2
                    seedCx = ncx
                    seedCy = ncy
                    found = true
                }
            }
            if (!found) return null
        }

        val maxRadiusCells = (maxOf(
            32,
            (minOf(w, h) * LOCAL_SEARCH_RADIUS_FACTOR).toInt()
        ).coerceAtMost(minOf(w, h)) / cellSize).coerceAtLeast(8)
        val maxRadiusSq = maxRadiusCells * maxRadiusCells
        val limit = (gridN * maxFrac).toInt()

        val seen = BooleanArray(gridN)
        val stack = IntArray(gridN)
        var sp = 0
        val startIdx = seedCy * cols + seedCx
        stack[sp++] = startIdx
        seen[startIdx] = true

        var minCx = seedCx; var maxCx = seedCx; var minCy = seedCy; var maxCy = seedCy
        var count = 0

        fun tryPushCell(idx: Int, cx: Int, cy: Int) {
            if (seen[idx] || !matching[idx]) return
            val dx = cx - seedCx; val dy = cy - seedCy
            if (dx * dx + dy * dy > maxRadiusSq) return
            seen[idx] = true
            stack[sp++] = idx
        }

        while (sp > 0) {
            val idx = stack[--sp]
            val cx = idx % cols; val cy = idx / cols
            val rx = cx - seedCx; val ry = cy - seedCy
            if (rx * rx + ry * ry > (maxRadiusCells - 1) * (maxRadiusCells - 1)) return null
            if (minCx > cx) minCx = cx
            if (maxCx < cx) maxCx = cx
            if (minCy > cy) minCy = cy
            if (maxCy < cy) maxCy = cy
            count++
            if (count > limit) return null

            if (cx > 0)        tryPushCell(idx - 1, cx - 1, cy)
            if (cx < cols - 1) tryPushCell(idx + 1, cx + 1, cy)
            if (cy > 0)        tryPushCell(idx - cols, cx, cy - 1)
            if (cy < rows - 1) tryPushCell(idx + cols, cx, cy + 1)
        }

        if (count == 0) return null
        val touchesAll = minCx == 0 && minCy == 0 && maxCx == cols - 1 && maxCy == rows - 1
        if (touchesAll) return null

        val bwCells = maxCx - minCx + 1; val bhCells = maxCy - minCy + 1
        if (count < minFillRatio * bwCells * bhCells) return null
        if ((bwCells * bhCells).toFloat() > gridN * LOCAL_SEARCH_MAX_RATIO) return null

        val left = minCx * cellSize
        val top = minCy * cellSize
        val right = ((maxCx + 1) * cellSize).coerceAtMost(w)
        val bottom = ((maxCy + 1) * cellSize).coerceAtMost(h)
        if (right - left < MIN_BALLOON_PX || bottom - top < MIN_BALLOON_PX) return null
        return Bounds(left, top, right, bottom)
    }

    /**
     * Mapa de luminância média em janela `(2*radius+1)x(2*radius+1)` via imagem integral
     * (O(1) por pixel). Suaviza pontilhados de retícula/screentone em tons uniformes.
     */
    internal fun boxMeanLuminance(
        px: IntArray, w: Int, h: Int, radius: Int = TONE_RADIUS
    ): IntArray {
        if (w <= 0 || h <= 0) return IntArray(0)
        val stride = w + 1
        val sums = LongArray(stride * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0L
            val rowOff = y * w
            val prevSumRow = y * stride
            val curSumRow = (y + 1) * stride
            for (x in 0 until w) {
                rowSum += lum(px[rowOff + x])
                sums[curSumRow + x + 1] = sums[prevSumRow + x + 1] + rowSum
            }
        }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y0 = (y - radius).coerceAtLeast(0)
            val y1 = (y + radius + 1).coerceAtMost(h)
            val rowOff = y * w
            val s0 = y0 * stride
            val s1 = y1 * stride
            val dy = y1 - y0
            for (x in 0 until w) {
                val x0 = (x - radius).coerceAtLeast(0)
                val x1 = (x + radius + 1).coerceAtMost(w)
                val total = sums[s1 + x1] - sums[s0 + x1] - sums[s1 + x0] + sums[s0 + x0]
                out[rowOff + x] = (total / ((x1 - x0) * dy)).toInt()
            }
        }
        return out
    }

    /** Atalho testável que suaviza retículas via imagem integral e executa o flood fill local. */
    internal fun screentoneBalloonBounds(
        px: IntArray, w: Int, h: Int, sx: Int, sy: Int,
        radius: Int = TONE_RADIUS, tol: Int = TONE_TOL,
        maxFrac: Float = MAX_FILL_FRAC, minFillRatio: Float = MIN_FILL_RATIO
    ): Bounds? {
        if (sx !in 0 until w || sy !in 0 until h) return null
        if (w <= 0 || h <= 0) return null
        val mean = boxMeanLuminance(px, w, h, radius)
        return screentoneBalloonBoundsFromLum(mean, w, h, sx, sy, tol, maxFrac, minFillRatio)
    }

    /** Busca local de balão sobre o mapa de luminância média já calculado. */
    internal fun screentoneBalloonBoundsFromLum(
        meanLum: IntArray, w: Int, h: Int, sx: Int, sy: Int,
        tol: Int = TONE_TOL, maxFrac: Float = MAX_FILL_FRAC, minFillRatio: Float = MIN_FILL_RATIO
    ): Bounds? {
        if (sx !in 0 until w || sy !in 0 until h) return null
        if (w <= 0 || h <= 0 || meanLum.size < w * h) return null

        val base = meanLum[sy * w + sx]
        val n = w * h
        val maxRadius = maxOf(
            32,
            (minOf(w, h) * LOCAL_SEARCH_RADIUS_FACTOR).toInt()
        ).coerceAtMost(minOf(w, h))
        val maxRadiusSq = maxRadius * maxRadius
        val seen = BooleanArray(n)
        val stack = IntArray(n)
        var sp = 0
        stack[sp++] = sy * w + sx
        seen[sy * w + sx] = true

        var minX = sx; var maxX = sx; var minY = sy; var maxY = sy
        var count = 0
        val limit = (n * maxFrac).toInt()

        fun tryPushLum(idx: Int, x: Int, y: Int) {
            if (seen[idx]) return
            val dx = x - sx; val dy = y - sy
            if (dx * dx + dy * dy > maxRadiusSq) return
            if (kotlin.math.abs(meanLum[idx] - base) > tol) return
            seen[idx] = true
            stack[sp++] = idx
        }

        while (sp > 0) {
            val idx = stack[--sp]
            val x = idx % w; val y = idx / w
            val rx = x - sx; val ry = y - sy
            if (rx * rx + ry * ry > (maxRadius - 1) * (maxRadius - 1)) return null
            if (minX > x) minX = x
            if (maxX < x) maxX = x
            if (minY > y) minY = y
            if (maxY < y) maxY = y
            count++
            if (count > limit) return null

            if (x > 0)     tryPushLum(idx - 1, x - 1, y)
            if (x < w - 1) tryPushLum(idx + 1, x + 1, y)
            if (y > 0)     tryPushLum(idx - w, x, y - 1)
            if (y < h - 1) tryPushLum(idx + w, x, y + 1)
        }

        if (count == 0) return null
        val touchesAll = minX == 0 && minY == 0 && maxX == w - 1 && maxY == h - 1
        if (touchesAll) return null

        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        if (bw < MIN_BALLOON_PX || bh < MIN_BALLOON_PX) return null
        if (count < minFillRatio * bw * bh) return null
        if ((bw * bh).toFloat() > n * LOCAL_SEARCH_MAX_RATIO) return null
        return Bounds(minX, minY, maxX + 1, maxY + 1)
    }

    /** Silhueta do balão sobre mapa de luminância suavizada (retícula/screentone). */
    internal fun regionMaskFromLum(
        meanLum: IntArray, w: Int, h: Int, sx: Int, sy: Int, tol: Int, box: Bounds
    ): BooleanArray {
        val seen = BooleanArray(w * h)
        val x0 = box.left.coerceIn(0, w); val x1 = box.right.coerceIn(0, w)
        val y0 = box.top.coerceIn(0, h); val y1 = box.bottom.coerceIn(0, h)
        var count = 0
        if (sx in x0 until x1 && sy in y0 until y1 && meanLum.size >= w * h) {
            val base = meanLum[sy * w + sx]
            val stack = IntArray(w * h)
            var sp = 0
            stack[sp++] = sy * w + sx
            seen[sy * w + sx] = true

            fun tryPushMask(idx: Int) {
                if (seen[idx]) return
                if (kotlin.math.abs(meanLum[idx] - base) > tol) return
                seen[idx] = true
                stack[sp++] = idx
            }

            while (sp > 0) {
                val idx = stack[--sp]
                count++
                val x = idx % w; val y = idx / w
                if (x > x0)     tryPushMask(idx - 1)
                if (x < x1 - 1) tryPushMask(idx + 1)
                if (y > y0)     tryPushMask(idx - w)
                if (y < y1 - 1) tryPushMask(idx + w)
            }
        }
        val area = (x1 - x0) * (y1 - y0)
        if (count < MASK_MIN_FILL * area) {
            for (y in y0 until y1) for (x in x0 until x1) seen[y * w + x] = true
        } else {
            fillInteriorHoles(seen, w, h, box)
        }
        return seen
    }

    internal fun pointInsidePolygon(
        points: Array<Point>,
        x: Double,
        y: Double
    ): Boolean {
        if (points.size < 3) return false

        var inside = false
        var previous = points.last()
        for (current in points) {
            val cross = (x - previous.x) * (current.y - previous.y) -
                (y - previous.y) * (current.x - previous.x)
            if (kotlin.math.abs(cross) < 1e-9 &&
                x >= minOf(previous.x, current.x) && x <= maxOf(previous.x, current.x) &&
                y >= minOf(previous.y, current.y) && y <= maxOf(previous.y, current.y)
            ) {
                return true
            }

            if ((current.y > y) != (previous.y > y)) {
                val intersectionX =
                    (previous.x - current.x) * (y - current.y) /
                        (previous.y - current.y) + current.x
                if (x < intersectionX) inside = !inside
            }
            previous = current
        }
        return inside
    }

    private fun tryPushLocal(
        px: IntArray, seen: BooleanArray, stack: IntArray, sp: Int,
        idx: Int, base: Int, tol: Int, sx: Int, sy: Int,
        maxRadius: Int, w: Int
    ): Int {
        if (idx !in 0 until px.size) return sp
        if (seen[idx]) return sp
        val x = idx % w; val y = idx / w
        val dx = x - sx; val dy = y - sy
        if (dx * dx + dy * dy > maxRadius * maxRadius) return sp
        if (kotlin.math.abs(lum(px[idx]) - base) > tol) return sp
        seen[idx] = true
        stack[sp] = idx
        return sp + 1
    }

    /**
     * Silhueta do balão: flood fill a partir do toque, restrito ao bbox detectado.
     * Se a região ficar esparsa (ex.: toque em texto/contorno achado pelo OpenCV),
     * cai no bbox inteiro — nunca devolve máscara vazia.
     */
    fun regionMask(
        px: IntArray, w: Int, h: Int, sx: Int, sy: Int, tol: Int, box: Bounds
    ): BooleanArray {
        val seen = BooleanArray(w * h)
        val x0 = box.left.coerceIn(0, w); val x1 = box.right.coerceIn(0, w)
        val y0 = box.top.coerceIn(0, h); val y1 = box.bottom.coerceIn(0, h)
        var count = 0
        if (sx in x0 until x1 && sy in y0 until y1) {
            val base = lum(px[sy * w + sx])
            val stack = IntArray(w * h)
            var sp = 0
            stack[sp++] = sy * w + sx
            seen[sy * w + sx] = true
            while (sp > 0) {
                val idx = stack[--sp]
                count++
                val x = idx % w; val y = idx / w
                if (x > x0)     sp = tryPush(px, seen, stack, sp, idx - 1, base, tol)
                if (x < x1 - 1) sp = tryPush(px, seen, stack, sp, idx + 1, base, tol)
                if (y > y0)     sp = tryPush(px, seen, stack, sp, idx - w, base, tol)
                if (y < y1 - 1) sp = tryPush(px, seen, stack, sp, idx + w, base, tol)
            }
        }
        val area = (x1 - x0) * (y1 - y0)
        if (count < MASK_MIN_FILL * area) {
            for (y in y0 until y1) for (x in x0 until x1) seen[y * w + x] = true
        } else {
            fillInteriorHoles(seen, w, h, box)
        }
        return seen
    }

    /**
     * Preenche buracos internos (texto grosso, pontuação, retículas) completamente cercados
     * pela silhueta do balão dentro do bbox, preservando o contorno externo exato.
     */
    internal fun fillInteriorHoles(seen: BooleanArray, w: Int, h: Int, box: Bounds) {
        val x0 = box.left.coerceIn(0, w); val x1 = box.right.coerceIn(0, w)
        val y0 = box.top.coerceIn(0, h); val y1 = box.bottom.coerceIn(0, h)
        if (x1 <= x0 || y1 <= y0) return

        val exterior = BooleanArray(w * h)
        val stack = IntArray((x1 - x0) * (y1 - y0))
        var sp = 0

        fun pushExt(idx: Int) {
            if (!seen[idx] && !exterior[idx]) {
                exterior[idx] = true
                stack[sp++] = idx
            }
        }

        for (x in x0 until x1) {
            pushExt(y0 * w + x)
            pushExt((y1 - 1) * w + x)
        }
        for (y in y0 until y1) {
            pushExt(y * w + x0)
            pushExt(y * w + (x1 - 1))
        }

        while (sp > 0) {
            val idx = stack[--sp]
            val x = idx % w; val y = idx / w
            if (x > x0)     pushExt(idx - 1)
            if (x < x1 - 1) pushExt(idx + 1)
            if (y > y0)     pushExt(idx - w)
            if (y < y1 - 1) pushExt(idx + w)
        }

        for (y in y0 until y1) for (x in x0 until x1) {
            val idx = y * w + x
            if (!exterior[idx]) seen[idx] = true
        }
    }

    /**
     * Cresce região a partir de (sx,sy) sobre pixels com |brilho - brilho0| <= tol.
     * Devolve bounding box, ou null se a região vazou (> maxFrac da imagem) ou
     * encostou nas 4 bordas (fundo, não balão).
     */
    fun floodFillBounds(
        px: IntArray, w: Int, h: Int, sx: Int, sy: Int,
        tol: Int, maxFrac: Float, minFillRatio: Float = 0f
    ): Bounds? {
        val n = w * h
        if (sx !in 0 until w || sy !in 0 until h) return null
        val base = lum(px[sy * w + sx])
        val seen = BooleanArray(n)
        val stack = IntArray(n)
        var sp = 0
        stack[sp++] = sy * w + sx
        seen[sy * w + sx] = true

        var minX = sx; var maxX = sx; var minY = sy; var maxY = sy
        var count = 0
        val limit = (n * maxFrac).toInt()

        while (sp > 0) {
            val idx = stack[--sp]
            val x = idx % w; val y = idx / w
            if (minX > x) minX = x
            if (maxX < x) maxX = x
            if (minY > y) minY = y
            if (maxY < y) maxY = y
            count++
            if (count > limit) return null   // vazou

            if (x > 0)     sp = tryPush(px, seen, stack, sp, idx - 1, base, tol)
            if (x < w - 1) sp = tryPush(px, seen, stack, sp, idx + 1, base, tol)
            if (y > 0)     sp = tryPush(px, seen, stack, sp, idx - w, base, tol)
            if (y < h - 1) sp = tryPush(px, seen, stack, sp, idx + w, base, tol)
        }

        val touchesAll = minX == 0 && minY == 0 && maxX == w - 1 && maxY == h - 1
        if (touchesAll) return null
        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        if (bw < MIN_BALLOON_PX || bh < MIN_BALLOON_PX) return null
        // região esparsa dentro do bbox = vazou por calhas/frestas, não é balão
        if (count < minFillRatio * bw * bh) return null
        return Bounds(minX, minY, maxX + 1, maxY + 1)
    }

    private fun tryPush(
        px: IntArray, seen: BooleanArray, stack: IntArray, sp: Int,
        idx: Int, base: Int, tol: Int
    ): Int {
        if (seen[idx]) return sp
        if (kotlin.math.abs(lum(px[idx]) - base) > tol) return sp
        seen[idx] = true
        stack[sp] = idx
        return sp + 1
    }

    /**
     * Se o toque caiu em texto dentro do balão (escuro em balão claro/retícula, ou
     * claro em balão escuro/invertido), re-semeia p/ um pixel do interior do balão.
     */
    internal fun adjustSeed(px: IntArray, w: Int, h: Int, sx: Int, sy: Int): Int? {
        if (sx !in 0 until w || sy !in 0 until h) return null
        val here = lum(px[sy * w + sx])
        if (here in 120..150) return null
        val r = 14
        var sum = 0; var cnt = 0
        var bestIdx = -1; var bestLum = here; var bestDist = Int.MAX_VALUE
        var minIdx = -1; var minLum = here; var minDist = Int.MAX_VALUE
        for (dy in -r..r) for (dx in -r..r) {
            val x = sx + dx; val y = sy + dy
            if (x !in 0 until w || y !in 0 until h) continue
            val l = lum(px[y * w + x]); sum += l; cnt++
            val d2 = dx * dx + dy * dy
            if (l > bestLum + 4 || (l >= bestLum - 4 && l > here && d2 < bestDist)) {
                if (l > bestLum) bestLum = l
                bestIdx = y * w + x
                bestDist = d2
            }
            if (l < minLum - 4 || (l <= minLum + 4 && l < here && d2 < minDist)) {
                if (l < minLum) minLum = l
                minIdx = y * w + x
                minDist = d2
            }
        }
        val mean = if (cnt > 0) sum / cnt else here
        // Texto escuro em balão claro ou com retícula -> re-semeia no interior claro
        if (here < 120 && mean > 135 && bestLum > 160 && bestIdx >= 0) return bestIdx
        // Texto claro em balão escuro/invertido -> re-semeia no interior escuro
        if (here > 150 && mean < 100 && minLum < 60 && minIdx >= 0) return minIdx
        return null
    }

    private fun lum(c: Int): Int {
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    /** null se a página sumiu ou o acesso foi revogado: vira "sem balão", não crash. */
    private fun open(resolver: ContentResolver, uri: Uri): InputStream? = try {
        resolver.openInputStream(uri)
    } catch (_: IOException) { null } catch (_: SecurityException) { null }

    private fun decodeScaled(resolver: ContentResolver, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(resolver, uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, WORK_MAX * 2)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = open(resolver, uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null
        val maxDim = maxOf(decoded.width, decoded.height)
        if (maxDim <= WORK_MAX) return decoded
        val scale = WORK_MAX.toFloat() / maxDim
        val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
        val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
        return shrunkTo(decoded, targetW, targetH)
    }

    /** Reduz em metades sucessivas para preservar traços finos de contorno. */
    private fun shrunkTo(src: Bitmap, width: Int, height: Int): Bitmap {
        var cur = src
        while (cur.width / 2 >= width && cur.height / 2 >= height) {
            val half = Bitmap.createScaledBitmap(cur, cur.width / 2, cur.height / 2, true)
            cur.recycle()
            cur = half
        }
        if (cur.width == width && cur.height == height) return cur
        val scaled = Bitmap.createScaledBitmap(cur, width, height, true)
        if (cur !== scaled) cur.recycle()
        return scaled
    }

    private fun sampleFor(w: Int, h: Int, target: Int): Int {
        var s = 1
        while (maxOf(w, h) / s > target) s *= 2
        return s
    }
}
