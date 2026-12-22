package com.livetranslator.app

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import androidx.core.graphics.ColorUtils

/** White glass: a translucent body, a bright rim and light falling on the upper edge. */
object Glass {
    fun background(opacityPercent: Int, radius: Float, density: Float): Drawable {
        fun white(fraction: Float) =
            ColorUtils.setAlphaComponent(Color.WHITE, (255 * fraction).toInt().coerceIn(0, 255))

        val opacity = opacityPercent / 100f
        // Uneven density makes the pane look curved. This layer's outline also shapes the blur.
        val body = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(white(opacity * 1.12f), white(opacity * 0.86f), white(opacity)),
        ).apply {
            cornerRadius = radius
            setStroke((1.2f * density).toInt().coerceAtLeast(1), white(0.95f))
        }
        val shine = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(white(0.55f), white(0.08f), white(0f), white(0f), white(0.22f)),
        ).apply { cornerRadius = radius - 2 * density }
        return LayerDrawable(arrayOf(body, shine)).apply {
            val inset = (2 * density).toInt()
            setLayerInset(1, inset, inset, inset, inset)
        }
    }
}
