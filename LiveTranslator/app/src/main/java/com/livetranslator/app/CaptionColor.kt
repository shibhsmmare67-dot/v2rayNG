package com.livetranslator.app

import androidx.annotation.ColorInt
import androidx.annotation.IdRes
import androidx.annotation.StringRes

/**
 * Colours the captions can have. Each brings the glass on which it is easiest to read: dark glass for light text,
 * white glass for dark text.
 *
 * @property text colour of the translation
 * @property minOpacity how solid the glass is at least, because colours need more contrast than black and white
 */
enum class CaptionColor(
    @param:ColorInt val text: Int,
    private val onDark: Boolean,
    private val minOpacity: Int,
    @param:StringRes val label: Int,
    @param:IdRes val button: Int,
) {
    WHITE(0xFFFFFFFF.toInt(), true, 50, R.string.color_white, R.id.color_white),
    BLACK(0xFF0B1220.toInt(), false, Settings.MIN_OPACITY, R.string.color_black, R.id.color_black),
    RED(0xFFC4161C.toInt(), false, 78, R.string.color_red, R.id.color_red),
    BLUE(0xFF1746C7.toInt(), false, 63, R.string.color_blue, R.id.color_blue),
    ORANGE(0xFFFFA51F.toInt(), true, 63, R.string.color_orange, R.id.color_orange);

    val glass: Glass get() = if (onDark) Glass.DARK else Glass.WHITE

    /** The opacity to use when the user has chosen [wanted]: the slider keeps its effect, but never spoils the text. */
    fun opacity(wanted: Int): Int {
        val fraction = (wanted - Settings.MIN_OPACITY) / (100f - Settings.MIN_OPACITY)
        return (minOpacity + (100 - minOpacity) * fraction).toInt().coerceIn(minOpacity, 100)
    }

    fun next(): CaptionColor = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromName(name: String?): CaptionColor = entries.firstOrNull { it.name == name } ?: BLACK
    }
}
