package com.bubbl.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class PageSliderTest {

    @Test fun ltrMapsIndexToOneBasedValue() {
        assertEquals(1f, PageSlider.valueFor(0, 10, rtl = false), 0f)
        assertEquals(10f, PageSlider.valueFor(9, 10, rtl = false), 0f)
        assertEquals(0, PageSlider.indexFor(1f, 10, rtl = false))
        assertEquals(9, PageSlider.indexFor(10f, 10, rtl = false))
    }

    @Test fun rtlInvertsSlider() {
        // página 1 na ponta direita; arrastar p/ a direita volta páginas
        assertEquals(10f, PageSlider.valueFor(0, 10, rtl = true), 0f)
        assertEquals(1f, PageSlider.valueFor(9, 10, rtl = true), 0f)
        assertEquals(0, PageSlider.indexFor(10f, 10, rtl = true))
        assertEquals(9, PageSlider.indexFor(1f, 10, rtl = true))
        assert(PageSlider.indexFor(8f, 10, rtl = true) < PageSlider.indexFor(7f, 10, rtl = true))
    }

    @Test fun roundTripBothDirections() {
        for (rtl in listOf(false, true)) {
            for (i in 0 until 7) {
                assertEquals(i, PageSlider.indexFor(PageSlider.valueFor(i, 7, rtl), 7, rtl))
            }
        }
    }

    @Test fun valuesStayInSliderRange() {
        for (rtl in listOf(false, true)) {
            for (i in -2 until 12) {
                val v = PageSlider.valueFor(i, 10, rtl)
                assert(v in 1f..10f) { "valor $v fora de 1..10 (i=$i, rtl=$rtl)" }
            }
        }
    }

    @Test fun indexClampsOutOfRangeAndRounds() {
        assertEquals(0, PageSlider.indexFor(0f, 10, rtl = false))
        assertEquals(9, PageSlider.indexFor(50f, 10, rtl = false))
        assertEquals(2, PageSlider.indexFor(2.6f, 10, rtl = false))
    }

    @Test fun centeredBalloonNeedsNoTranslation() {
        val p = BalloonLayout.place(
            tlX = 400f, tlY = 700f, brX = 600f, brY = 900f,
            containerW = 1080, containerH = 1920,
            targetScale = 2f, margin = 12
        )
        assertEquals(400, p.left)
        assertEquals(700, p.top)
        assertEquals(200, p.width)
        assertEquals(200, p.height)
        assertEquals(2f, p.scale, 1e-4f)
        assertEquals(0f, p.translationX, 1e-4f)
        assertEquals(0f, p.translationY, 1e-4f)
    }

    @Test fun topLeftEdgeBalloonShiftsInwardToMargin() {
        // Caixa 100x80 em (10, 5): centro (60, 45); 2x -> [-40..160] x [-35..125]
        val p = BalloonLayout.place(
            tlX = 10f, tlY = 5f, brX = 110f, brY = 85f,
            containerW = 1080, containerH = 1920,
            targetScale = 2f, margin = 12
        )
        assertEquals(2f, p.scale, 1e-4f)
        val cx = p.left + p.width / 2f
        val cy = p.top + p.height / 2f
        val finalLeft = cx - p.width * p.scale / 2f + p.translationX
        val finalTop = cy - p.height * p.scale / 2f + p.translationY
        assert(p.translationX > 0f && p.translationY > 0f)
        assertEquals(12f, finalLeft, 1e-4f)
        assertEquals(12f, finalTop, 1e-4f)
    }

    @Test fun bottomRightEdgeBalloonShiftsInwardToMargin() {
        // Caixa 120x100 encostada no canto inferior direito
        val p = BalloonLayout.place(
            tlX = 955f, tlY = 1815f, brX = 1075f, brY = 1915f,
            containerW = 1080, containerH = 1920,
            targetScale = 2f, margin = 12
        )
        assertEquals(2f, p.scale, 1e-4f)
        val cx = p.left + p.width / 2f
        val cy = p.top + p.height / 2f
        val finalRight = cx + p.width * p.scale / 2f + p.translationX
        val finalBottom = cy + p.height * p.scale / 2f + p.translationY
        assert(p.translationX < 0f && p.translationY < 0f)
        assertEquals(1080f - 12f, finalRight, 1e-4f)
        assertEquals(1920f - 12f, finalBottom, 1e-4f)
    }

    @Test fun hugeBalloonCapsScaleToFitContainer() {
        // Largura 800 num container de 1000 com margem 20 -> disponível = 960 -> scale = 1.2f
        val p = BalloonLayout.place(
            tlX = 100f, tlY = 200f, brX = 900f, brY = 600f,
            containerW = 1000, containerH = 1600,
            targetScale = 2f, margin = 20
        )
        assertEquals(960f / 800f, p.scale, 1e-4f)
        assertEquals(0f, p.translationX, 1e-4f)
        assertEquals(0f, p.translationY, 1e-4f)
    }
}

