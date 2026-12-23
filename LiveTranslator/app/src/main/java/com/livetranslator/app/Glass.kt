package com.livetranslator.app

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.core.graphics.ColorUtils

/**
 * Glass with a translucent body, a bright rim and light falling on the upper edge.
 *
 * @property body colour of the glass itself
 * @property ink for buttons and messages on it
 * @property dim for text that matters less
 */
enum class Glass(
    @param:ColorInt val body: Int,
    @param:ColorRes val ink: Int,
    @param:ColorRes val dim: Int,
    @param:ColorRes val problem: Int,
    private val rim: Float,
    /** Strength of the light; on dark glass it would wash out light text. */
    private val light: Float,
) {
    WHITE(Color.WHITE, R.color.glass_text, R.color.glass_text_dim, R.color.glass_problem, 0.95f, 1f),
    DARK(0xFF0B1220.toInt(), R.color.glass_dark_text, R.color.glass_dark_text_dim, R.color.glass_dark_problem, 0.4f, 0.2f);

    fun background(opacityPercent: Int, radius: Float, density: Float): Drawable {
        fun alpha(@ColorInt color: Int, fraction: Float) =
            ColorUtils.setAlphaComponent(color, (255 * fraction).toInt().coerceIn(0, 255))
        fun shine(fraction: Float) = alpha(Color.WHITE, fraction * light)

        val opacity = opacityPercent / 100f
        // Uneven density makes the pane look curved. This layer's outline also shapes the blur.
        val pane = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(alpha(body, opacity * 1.12f), alpha(body, opacity * WEAKEST), alpha(body, opacity)),
        ).apply {
            cornerRadius = radius
            setStroke((1.2f * density).toInt().coerceAtLeast(1), alpha(Color.WHITE, rim))
        }
        val shine = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(shine(0.55f), shine(0.08f), shine(0f), shine(0f), shine(0.22f)),
        ).apply { cornerRadius = radius - 2 * density }
        return LayerDrawable(arrayOf(pane, shine)).apply {
            val inset = (2 * density).toInt()
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    companion object {
        /** Part of the chosen opacity that is left where the glass is thinnest. */
        const val WEAKEST = 0.86f
    }
}
