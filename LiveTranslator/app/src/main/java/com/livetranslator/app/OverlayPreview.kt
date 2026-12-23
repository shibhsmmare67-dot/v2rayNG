package com.livetranslator.app

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.isVisible
import com.livetranslator.app.databinding.OverlayBinding
import kotlin.math.roundToInt

/** Shows inside the app how the floating window will look with the current settings. */
class OverlayPreview(private val container: FrameLayout, private val settings: Settings) {
    private val views = OverlayBinding.inflate(LayoutInflater.from(container.context), container, false)
    private val transcript = Transcript()
    private val panel = CaptionPanel(views, settings, transcript)

    init {
        container.addView(views.root)
        container.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        views.resize.isVisible = false
        panel.setStatus(null, healthy = true)
        val original = container.resources.getStringArray(R.array.preview_original)
        val translation = container.resources.getStringArray(R.array.preview_translation)
        original.forEachIndexed { index, text ->
            val revision = checkNotNull(transcript.hear(index.toLong(), text, isFinal = true))
            transcript.translate(index.toLong(), revision, translation[index])
        }
        container.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) container.post { refresh() }
        }
    }

    fun refresh() {
        val metrics = container.resources.displayMetrics
        val density = metrics.density
        fun px(dp: Int) = (dp * density).roundToInt()
        panel.refreshSettings()
        views.root.background = settings.captionColor.let { it.glass.background(it.opacity(settings.overlayOpacity), 24 * density, density) }
        val margin = px(14)
        val height = px(settings.overlayHeight)
        views.root.layoutParams = FrameLayout.LayoutParams(px(settings.overlayWidth), height, Gravity.CENTER)
        // Wide windows are scaled down so that their proportions stay true.
        val room = container.width - 2 * margin
        val scale = if (room > 0) minOf(1f, room.toFloat() / px(settings.overlayWidth)) else 1f
        views.root.scaleX = scale
        views.root.scaleY = scale
        val wanted = (height * scale).roundToInt() + 2 * margin
        if (container.layoutParams.height != wanted) {
            container.layoutParams = container.layoutParams.apply { this.height = wanted }
        }
    }
}
