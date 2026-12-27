package com.bubbl.reader

import org.opencv.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BalloonDetectorTest {

    private val WHITE = 0xFFFFFFFF.toInt()
    private val BLACK = 0xFF000000.toInt()

    /** Retângulo branco (balão) sobre fundo preto: bbox deve casar com o retângulo. */
    @Test fun findsWhiteRectBounds() {
        val w = 40; val h = 40
        val px = IntArray(w * h) { BLACK }
        // retângulo branco x=[10,29], y=[8,27]
        for (y in 8..27) for (x in 10..29) px[y * w + x] = WHITE

        val box = BalloonDetector.floodFillBounds(px, w, h, 15, 15, 45, 0.5f)
        assertNotNull(box)
        assertEquals(10, box!!.left)
        assertEquals(8, box.top)
        assertEquals(30, box.right)   // maxX 29 + 1
        assertEquals(28, box.bottom)  // maxY 27 + 1
    }

    /** Texto escuro (buraco) dentro do balão não impede o bbox de cobrir o balão. */
    @Test fun holesInsideDoNotBreakBounds() {
        val w = 40; val h = 40
        val px = IntArray(w * h) { BLACK }
        for (y in 8..27) for (x in 10..29) px[y * w + x] = WHITE
        px[15 * w + 15] = BLACK // "letra" isolada no meio

        val box = BalloonDetector.floodFillBounds(px, w, h, 12, 12, 45, 0.5f)!!
        assertEquals(10, box.left); assertEquals(8, box.top)
        assertEquals(30, box.right); assertEquals(28, box.bottom)
    }

    /** Imagem uniforme: região vaza p/ tudo (encosta nas 4 bordas) -> null. */
    @Test fun regionSpanningThePageIsBackground() {
        assertTrue(BalloonDetector.spansPage(BalloonDetector.Bounds(0, 10, 100, 60), 100, 200))
        assertTrue(BalloonDetector.spansPage(BalloonDetector.Bounds(10, 1, 60, 199), 100, 200))
        // balão cortado por uma borda, ou no canto, continua valendo
        assertFalse(BalloonDetector.spansPage(BalloonDetector.Bounds(0, 0, 60, 60), 100, 200))
    }

    @Test fun uniformImageSpillsToNull() {
        val w = 30; val h = 30
        val px = IntArray(w * h) { WHITE }
        assertNull(BalloonDetector.floodFillBounds(px, w, h, 15, 15, 45, 0.5f))
    }

    /** Região local de balão deve ser aceita mesmo quando a imagem inteira é muito maior. */
    @Test fun localBalloonBoundsFindsRectAroundTouch() {
        val w = 80; val h = 80
        val px = IntArray(w * h) { BLACK }
        for (y in 24..54) for (x in 22..58) px[y * w + x] = WHITE

        val box = BalloonDetector.localBalloonBounds(px, w, h, 40, 40, 45, 0.35f, 0.4f)
        assertNotNull(box)
        assertEquals(22, box!!.left)
        assertEquals(24, box.top)
        assertEquals(59, box.right)
        assertEquals(55, box.bottom)
    }

    /** Fundo uniforme não pode vazar por se destacar como balão no raio local. */
    @Test fun localBalloonBoundsRejectsUniformBackground() {
        val w = 80; val h = 80
        val px = IntArray(w * h) { WHITE }
        assertNull(BalloonDetector.localBalloonBounds(px, w, h, 40, 40, 45, 0.35f, 0.4f))
    }

    /** Regressão: a máscara nunca pode sair vazia, seja qual for o detector do bbox. */
    @Test fun regionMaskCoversBalloonInsideBox() {
        val w = 40; val h = 40
        val px = IntArray(w * h) { BLACK }
        for (y in 8..27) for (x in 10..29) px[y * w + x] = WHITE
        val box = BalloonDetector.Bounds(10, 8, 30, 28)

        val mask = BalloonDetector.regionMask(px, w, h, 15, 15, 45, box)
        assertTrue(mask[15 * w + 15])
        assertTrue(mask[27 * w + 29])
        assertFalse(mask[5 * w + 5])       // fora do bbox
        assertEquals(20 * 20, mask.count { it })
    }

    /** Toque em texto escuro (região esparsa no bbox): a máscara cai no bbox inteiro. */
    @Test fun regionMaskFallsBackToWholeBox() {
        val w = 40; val h = 40
        val px = IntArray(w * h) { WHITE }
        px[15 * w + 15] = BLACK
        val box = BalloonDetector.Bounds(10, 8, 30, 28)

        val mask = BalloonDetector.regionMask(px, w, h, 15, 15, 45, box)
        assertEquals(20 * 20, mask.count { it })
        assertFalse(mask[0])
    }

    @Test fun contourCandidateMustContainTouchNotJustBoundingBox() {
        val triangle = arrayOf(
            Point(0.0, 0.0),
            Point(10.0, 0.0),
            Point(0.0, 10.0)
        )

        assertTrue(BalloonDetector.pointInsidePolygon(triangle, 2.0, 2.0))
        assertFalse(BalloonDetector.pointInsidePolygon(triangle, 8.0, 8.0))
        assertTrue(BalloonDetector.pointInsidePolygon(triangle, 5.0, 0.0))
    }

    @Test fun contoursWithTooFewPointsCannotContainTouch() {
        assertFalse(
            BalloonDetector.pointInsidePolygon(
                arrayOf(Point(0.0, 0.0), Point(10.0, 10.0)),
                5.0,
                5.0
            )
        )
    }

    /** Texto grosso (ex.: bloco 7x7 preto) dentro do balão deve ser preenchido na silhueta, sem afetar o exterior. */
    @Test fun regionMaskFillsLargeInteriorHolesWithoutTouchingExterior() {
        val w = 50; val h = 50
        val px = IntArray(w * h) { BLACK }
        // Balão oval/losango ou retangular menor que o bbox para ter pixels externos dentro do bbox
        // Balão branco em x=[12,37], y=[12,37], mas bbox um pouco mais largo x=[8,42], y=[8,42]
        for (y in 12..37) for (x in 12..37) px[y * w + x] = WHITE
        // Bloco 7x7 de "texto em negrito" preto bem no meio do balão: x=[22,28], y=[22,28]
        for (y in 22..28) for (x in 22..28) px[y * w + x] = BLACK

        val box = BalloonDetector.Bounds(8, 8, 42, 42)
        val mask = BalloonDetector.regionMask(px, w, h, 15, 15, 45, box)

        // Todo o bloco 7x7 interno ao balão deve ficar true na máscara (buraco preenchido)
        for (y in 22..28) for (x in 22..28) {
            assertTrue("Esperava buraco interno preenchido em ($x, $y)", mask[y * w + x])
        }
        // Pixels fora do balão (mesmo dentro do bbox) devem continuar false
        assertFalse(mask[9 * w + 9])
        assertFalse(mask[40 * w + 40])
        assertFalse(mask[2 * w + 2])
        assertEquals(26 * 26, mask.count { it })
    }

    /** adjustSeed deve sair de texto escuro para o interior claro (inclusive em balão com retícula/cinza claro). */
    @Test fun adjustSeedReseedsFromDarkTextInsideLightBalloon() {
        val w = 40; val h = 40
        val screentoneLight = 0xFFD0D0D0.toInt() // lum ~208
        val px = IntArray(w * h) { screentoneLight }
        // Traço de texto preto de 3x3 no centro (20, 20)
        for (y in 19..21) for (x in 19..21) px[y * w + x] = BLACK

        val seed = BalloonDetector.adjustSeed(px, w, h, 20, 20)
        assertNotNull(seed)
        val sx = seed!! % w; val sy = seed / w
        assertEquals(screentoneLight, px[sy * w + sx])
    }

    /** adjustSeed deve sair de texto branco para o interior escuro em balão invertido/preto. */
    @Test fun adjustSeedReseedsFromLightTextInsideDarkInvertedBalloon() {
        val w = 40; val h = 40
        val darkInterior = 0xFF181818.toInt() // lum ~24
        val px = IntArray(w * h) { darkInterior }
        // Letra branca 3x3 em (20, 20) dentro do balão escuro
        for (y in 19..21) for (x in 19..21) px[y * w + x] = WHITE

        val seed = BalloonDetector.adjustSeed(px, w, h, 20, 20)
        assertNotNull(seed)
        val sx = seed!! % w; val sy = seed / w
        assertEquals(darkInterior, px[sy * w + sx])
    }

    /** Grade de células deve vedar fresta fina (2px) no contorno que faria o flood fill por pixel vazar. */
    @Test fun cellGridBoundsSealsThinGapInOutline() {
        val w = 100; val h = 100
        val px = IntArray(w * h) { WHITE }
        // Contorno preto de 2px em torno de x=[25..65], y=[25..65]
        for (x in 25..65) {
            px[25 * w + x] = BLACK; px[26 * w + x] = BLACK
            px[64 * w + x] = BLACK; px[65 * w + x] = BLACK
        }
        for (y in 25..65) {
            px[y * w + 25] = BLACK; px[y * w + 26] = BLACK
            px[y * w + 64] = BLACK; px[y * w + 65] = BLACK
        }
        // Abre fresta de 2px no topo (x=44..45)
        for (y in 25..26) for (x in 44..45) px[y * w + x] = WHITE

        // Pixel a pixel vaza pela fresta para a página inteira
        assertNull(BalloonDetector.localBalloonBounds(px, w, h, 45, 45, 40, 0.35f, 0.4f))

        // Grade 3x3 veda a fresta de 2px e encontra o balão
        val box = BalloonDetector.cellGridBounds(px, w, h, 45, 45, cellSize = 3, tol = 40, maxFrac = 0.35f, minFillRatio = 0.4f)
        assertNotNull(box)
        assertTrue(box!!.left in 24..30)
        assertTrue(box.top in 24..30)
        assertTrue(box.right in 60..66)
        assertTrue(box.bottom in 60..66)
    }

    /** Fundo uniforme deve ser rejeitado pela grade de células. */
    @Test fun cellGridBoundsRejectsUniformBackground() {
        val w = 80; val h = 80
        val px = IntArray(w * h) { WHITE }
        assertNull(BalloonDetector.cellGridBounds(px, w, h, 40, 40))
    }

    /** Imagem integral deve suavizar um padrão xadrez (retícula) para luminância média ~127-128. */
    @Test fun boxMeanLuminanceAveragesCheckerboard() {
        val w = 40; val h = 40
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if ((x + y) % 2 == 0) WHITE else BLACK
        }
        val mean = BalloonDetector.boxMeanLuminance(px, w, h, radius = 3)
        val center = mean[20 * w + 20]
        assertTrue("Esperava média próxima de 127..128, recebeu $center", center in 120..135)
    }

    /** Balão preenchido com retícula xadrez falha no flood fill pixel a pixel, mas é detectado via imagem integral. */
    @Test fun screentoneBalloonBoundsFindsHalftoneBalloon() {
        val w = 100; val h = 100
        val px = IntArray(w * h) { WHITE }
        // Interior xadrez em x=[25..74], y=[25..74] com contorno preto de 2px
        for (y in 25..74) for (x in 25..74) {
            val isBorder = x <= 26 || x >= 73 || y <= 26 || y >= 73
            px[y * w + x] = when {
                isBorder -> BLACK
                (x + y) % 2 == 0 -> WHITE
                else -> BLACK
            }
        }

        // Ponto isolado da retícula tem tamanho < MIN_BALLOON_PX -> flood fill local rejeita
        assertNull(BalloonDetector.localBalloonBounds(px, w, h, 50, 50, 40, 0.35f, 0.4f))

        val mean = BalloonDetector.boxMeanLuminance(px, w, h, radius = 3)
        val box = BalloonDetector.screentoneBalloonBoundsFromLum(mean, w, h, 50, 50, 28, 0.35f, 0.4f)
        assertNotNull(box)
        assertTrue(box!!.left in 22..32)
        assertTrue(box.top in 22..32)
        assertTrue(box.right in 68..78)
        assertTrue(box.bottom in 68..78)

        val mask = BalloonDetector.regionMaskFromLum(mean, w, h, 50, 50, 28, box)
        assertTrue(mask[50 * w + 50])
        assertFalse(mask[10 * w + 10])
    }

    /** Fundo uniforme deve ser rejeitado pelo detector de retícula. */
    @Test fun screentoneBalloonBoundsRejectsUniformBackground() {
        val w = 80; val h = 80
        val px = IntArray(w * h) { WHITE }
        assertNull(BalloonDetector.screentoneBalloonBounds(px, w, h, 40, 40))
    }
}
