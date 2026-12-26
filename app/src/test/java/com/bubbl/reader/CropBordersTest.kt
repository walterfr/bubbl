package com.bubbl.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CropBordersTest {

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun makeImage(
        w: Int,
        h: Int,
        borderColor: Int,
        artLeft: Int,
        artTop: Int,
        artRight: Int,
        artBottom: Int,
        artColor: Int = rgb(80, 120, 180)
    ): IntArray {
        val px = IntArray(w * h) { borderColor }
        for (y in artTop until artBottom) {
            for (x in artLeft until artRight) {
                px[y * w + x] = artColor
            }
        }
        return px
    }

    @Test fun whiteBorderCroppedToExactBox() {
        val px = makeImage(
            w = 200, h = 200,
            borderColor = rgb(255, 255, 255),
            artLeft = 20, artTop = 10, artRight = 175, artBottom = 185
        )
        val box = CropBorders.contentBounds(px, 200, 200)
        assertEquals(CropBorders.Box(20, 10, 175, 185), box)
    }

    @Test fun blackBorderCroppedToExactBox() {
        val px = makeImage(
            w = 200, h = 200,
            borderColor = rgb(0, 0, 0),
            artLeft = 15, artTop = 25, artRight = 190, artBottom = 170
        )
        val box = CropBorders.contentBounds(px, 200, 200)
        assertEquals(CropBorders.Box(15, 25, 190, 170), box)
    }

    @Test fun fullBleedArtReturnsNull() {
        val w = 200
        val h = 200
        // Arte sangrada com textura/xadrez e cor intermediária até a borda
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if ((x + y) % 4 == 0) rgb(40, 40, 40) else rgb(160, 170, 180)
        }
        assertNull(CropBorders.contentBounds(px, w, h))
    }

    @Test fun uniformMidGrayBorderIsNotCropped() {
        val px = makeImage(
            w = 200, h = 200,
            borderColor = rgb(128, 128, 128),
            artLeft = 30, artTop = 30, artRight = 170, artBottom = 170,
            artColor = rgb(20, 20, 20)
        )
        assertNull(CropBorders.contentBounds(px, 200, 200))
    }

    @Test fun maxCropFracIsRespected() {
        // Borda branca de 40% em cada lado (80 px de 200), mas maxCropFrac=0.25 limita em 50 px
        val px = makeImage(
            w = 200, h = 200,
            borderColor = rgb(255, 255, 255),
            artLeft = 80, artTop = 80, artRight = 120, artBottom = 120
        )
        val box = CropBorders.contentBounds(px, 200, 200, maxCropFrac = 0.25f)
        assertEquals(CropBorders.Box(50, 50, 150, 150), box)
    }

    @Test fun noisyWhiteBorderIsTolerated() {
        val w = 200
        val h = 200
        // Borda off-white (lum ~245) com variação de brilho dentro da tolerância
        val px = makeImage(
            w = w, h = h,
            borderColor = rgb(245, 245, 245),
            artLeft = 24, artTop = 20, artRight = 180, artBottom = 176
        )
        // Injeta 1 pixel preto ruidoso (0.5% <= 1%) em cada linha/coluna de borda
        for (y in 0 until 20) px[y * w + (y * 7) % w] = rgb(0, 0, 0)
        for (y in 176 until h) px[y * w + (y * 11) % w] = rgb(0, 0, 0)
        for (x in 0 until 24) px[((x * 5) % h) * w + x] = rgb(0, 0, 0)
        for (x in 180 until w) px[((x * 9) % h) * w + x] = rgb(0, 0, 0)

        val box = CropBorders.contentBounds(px, w, h)
        assertNotNull(box)
        assertEquals(CropBorders.Box(24, 20, 180, 176), box)
    }

    @Test fun tinyBorderBelowOnePercentReturnsNull() {
        // 1 px em 200 px por lado = 0.5% (ou 1 px de um lado só = 0.5% < 1%)
        val px = makeImage(
            w = 200, h = 200,
            borderColor = rgb(255, 255, 255),
            artLeft = 1, artTop = 0, artRight = 200, artBottom = 200
        )
        assertNull(CropBorders.contentBounds(px, 200, 200))
    }

    @Test fun degenerateInputsReturnNull() {
        assertNull(CropBorders.contentBounds(IntArray(0), 0, 0))
        assertNull(CropBorders.contentBounds(IntArray(10), 10, 2))
        assertNull(CropBorders.contentBounds(IntArray(100), 10, 10, maxCropFrac = 0f))
    }
}
