package com.bubbl.reader

import android.content.Context
import androidx.core.content.edit

/**
 * Preferências globais do leitor persistidas em SharedPreferences ("reader_prefs").
 * As funções puras de clamp e subamostragem ficam aqui para serem testáveis em JVM.
 */
object ReaderPrefs {

    private const val PREFS = "reader_prefs"

    private const val KEY_CROP_BORDERS = "crop_borders"
    private const val KEY_DOUBLE_PAGE = "double_page"
    private const val KEY_SPREAD_SHIFT = "spread_shift"
    private const val KEY_WEBTOON = "webtoon"
    private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
    private const val KEY_BRIGHTNESS = "brightness"
    private const val KEY_DIMMER = "dimmer"

    const val BRIGHTNESS_AUTO = -1f
    const val MIN_BRIGHTNESS = 0.01f
    const val MAX_BRIGHTNESS = 1f
    const val MIN_DIMMER = 0f
    const val MAX_DIMMER = 0.8f

    fun cropBorders(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_CROP_BORDERS, false)
    fun setCropBorders(ctx: Context, value: Boolean) = prefs(ctx).edit { putBoolean(KEY_CROP_BORDERS, value) }

    fun doublePage(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_DOUBLE_PAGE, true)
    fun setDoublePage(ctx: Context, value: Boolean) = prefs(ctx).edit { putBoolean(KEY_DOUBLE_PAGE, value) }

    fun spreadShift(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SPREAD_SHIFT, false)
    fun setSpreadShift(ctx: Context, value: Boolean) = prefs(ctx).edit { putBoolean(KEY_SPREAD_SHIFT, value) }

    fun webtoon(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_WEBTOON, false)
    fun setWebtoon(ctx: Context, value: Boolean) = prefs(ctx).edit { putBoolean(KEY_WEBTOON, value) }

    fun keepScreenOn(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_KEEP_SCREEN_ON, true)
    fun setKeepScreenOn(ctx: Context, value: Boolean) = prefs(ctx).edit { putBoolean(KEY_KEEP_SCREEN_ON, value) }

    fun brightness(ctx: Context): Float =
        clampBrightness(prefs(ctx).getFloat(KEY_BRIGHTNESS, BRIGHTNESS_AUTO))

    fun setBrightness(ctx: Context, value: Float) =
        prefs(ctx).edit { putFloat(KEY_BRIGHTNESS, clampBrightness(value)) }

    fun dimmer(ctx: Context): Float =
        clampDimmer(prefs(ctx).getFloat(KEY_DIMMER, 0f))

    fun setDimmer(ctx: Context, value: Float) =
        prefs(ctx).edit { putFloat(KEY_DIMMER, clampDimmer(value)) }

    /** Negativo representa brilho automático do sistema (-1f); manual fica em [0.01f, 1f]. */
    fun clampBrightness(value: Float): Float = when {
        value.isNaN() || value < 0f -> BRIGHTNESS_AUTO
        else -> value.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
    }

    /** Opacidade do filtro escuro limitada a [0f, 0.8f] para nunca apagar a tela por completo. */
    fun clampDimmer(value: Float): Float =
        if (value.isNaN()) MIN_DIMMER else value.coerceIn(MIN_DIMMER, MAX_DIMMER)

    /** Potência de 2 para BitmapFactory.Options.inSampleSize, evitando alocar bitmaps gigantes em tiras webtoon. */
    fun calculateInSampleSize(srcWidth: Int, srcHeight: Int, reqWidth: Int, reqHeight: Int): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || reqWidth <= 0 || reqHeight <= 0) return 1
        var inSampleSize = 1
        val halfHeight = srcHeight / 2
        val halfWidth = srcWidth / 2
        while (
            ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) ||
            (srcHeight / inSampleSize) > reqHeight * 4 ||
            (srcWidth / inSampleSize) > reqWidth * 4
        ) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
