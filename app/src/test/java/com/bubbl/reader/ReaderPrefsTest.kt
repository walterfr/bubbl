package com.bubbl.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderPrefsTest {

    @Test fun clampBrightnessPreservesAutoAndBoundsManual() {
        assertEquals(ReaderPrefs.BRIGHTNESS_AUTO, ReaderPrefs.clampBrightness(-1f), 0f)
        assertEquals(ReaderPrefs.BRIGHTNESS_AUTO, ReaderPrefs.clampBrightness(-0.5f), 0f)
        assertEquals(ReaderPrefs.BRIGHTNESS_AUTO, ReaderPrefs.clampBrightness(Float.NaN), 0f)
        assertEquals(ReaderPrefs.MIN_BRIGHTNESS, ReaderPrefs.clampBrightness(0f), 0f)
        assertEquals(0.45f, ReaderPrefs.clampBrightness(0.45f), 1e-5f)
        assertEquals(ReaderPrefs.MAX_BRIGHTNESS, ReaderPrefs.clampBrightness(1.5f), 0f)
    }

    @Test fun clampDimmerBoundsRange() {
        assertEquals(0f, ReaderPrefs.clampDimmer(-0.2f), 0f)
        assertEquals(0f, ReaderPrefs.clampDimmer(Float.NaN), 0f)
        assertEquals(0.35f, ReaderPrefs.clampDimmer(0.35f), 1e-5f)
        assertEquals(ReaderPrefs.MAX_DIMMER, ReaderPrefs.clampDimmer(0.95f), 0f)
    }

    @Test fun calculateInSampleSizeHandlesNormalAndEdgeSizes() {
        // dimensões inválidas ou menores que o alvo -> 1
        assertEquals(1, ReaderPrefs.calculateInSampleSize(0, 100, 320, 320))
        assertEquals(1, ReaderPrefs.calculateInSampleSize(300, 400, 480, 480))

        // página padrão 2400x3600 para alvo 480x480 -> inSampleSize 4 (600x900)
        assertEquals(4, ReaderPrefs.calculateInSampleSize(2400, 3600, 480, 480))

        // tira webtoon muito alta (800x10000) não pode ficar em inSampleSize 1
        val webtoonSample = ReaderPrefs.calculateInSampleSize(800, 10000, 480, 480)
        assert(webtoonSample >= 8) { "esperado >= 8 para tira alta, veio $webtoonSample" }
    }
}
