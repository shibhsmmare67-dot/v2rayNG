package com.livetranslator.app

import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.livetranslator.app.databinding.OverlayBinding

/** Fills the caption layout, both in the floating window and in the preview inside the app. */
class CaptionPanel(private val views: OverlayBinding, private val settings: Settings) {
    init {
        // When the text outgrows the window, the newest line stays visible.
        views.captions.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            views.scroll.post { views.scroll.scrollTo(0, views.captions.height) }
        }
    }

    fun refreshSettings() {
        views.language.setText(settings.lang.shortLabel)
        views.source.setText(if (settings.useMicrophone) R.string.source_mic_short else R.string.source_internal_short)
        views.bilingual.setText(if (settings.bilingual) R.string.mode_bilingual else R.string.mode_translation)
        views.speak.setImageResource(if (settings.speak) R.drawable.ic_volume_on else R.drawable.ic_volume_off)
        views.original.isVisible = settings.bilingual && views.original.text.isNotEmpty()
        val size = settings.textSize.toFloat()
        views.translation.textSize = size
        views.original.textSize = size * 0.8f
        views.previous.textSize = size * 0.8f
    }

    /** @param text shown only when there is something the user should know. */
    fun setStatus(@StringRes text: Int?, healthy: Boolean) {
        views.status.isVisible = text != null
        if (text != null) views.status.setText(text)
        val color = views.root.context.getColor(if (healthy) R.color.glass_accent else R.color.glass_problem)
        views.status.setTextColor(color)
        views.dot.setColorFilter(color)
    }

    fun showOriginal(text: String) {
        views.original.text = text
        views.original.isVisible = settings.bilingual && text.isNotEmpty()
    }

    fun showTranslation(text: String) {
        views.translation.text = text
    }

    fun showPrevious(text: String) {
        views.previous.text = text
        views.previous.isVisible = text.isNotEmpty()
    }
}
