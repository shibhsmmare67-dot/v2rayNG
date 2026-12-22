package com.livetranslator.app

import android.os.Bundle
import android.view.View
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import com.google.android.material.materialswitch.MaterialSwitch
import com.livetranslator.app.databinding.FragmentSettingsBinding
import com.livetranslator.app.databinding.SettingSliderBinding

/** Every change is applied at once, also to a floating window that is already open. */
class SettingsFragment : Fragment(R.layout.fragment_settings) {
    private var observer: AutoCloseable? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val views = FragmentSettingsBinding.bind(view)
        val settings = Settings(requireContext())
        val preview = OverlayPreview(views.preview, settings)
        val metrics = resources.displayMetrics
        val screenWidth = (metrics.widthPixels / metrics.density).toInt().coerceAtLeast(Settings.MIN_WIDTH + 1)

        val sliders = listOf(
            views.width.bind(R.string.overlay_width, R.string.value_dp, Settings.MIN_WIDTH..screenWidth, { settings.overlayWidth }) { settings.overlayWidth = it },
            views.height.bind(R.string.overlay_height, R.string.value_dp, Settings.MIN_HEIGHT..Settings.MAX_HEIGHT, { settings.overlayHeight }) { settings.overlayHeight = it },
            views.textSize.bind(R.string.text_size, R.string.value_sp, Settings.MIN_TEXT..Settings.MAX_TEXT, { settings.textSize }) { settings.textSize = it },
            views.opacity.bind(R.string.overlay_opacity, R.string.value_percent, Settings.MIN_OPACITY..100, { settings.overlayOpacity }) { settings.overlayOpacity = it },
        )
        views.reset.setOnClickListener { settings.resetOverlay() }

        views.bilingual.bind({ settings.bilingual }) { settings.bilingual = it }
        views.speak.bind({ settings.speak }) { settings.speak = it }
        views.saveHistory.bind({ settings.saveHistory }) { settings.saveHistory = it }
        views.cloud.bind({ settings.useCloud }) {
            settings.useCloud = it
            views.cloudFields.isVisible = it
        }
        views.cloudFields.isVisible = settings.useCloud
        views.cloudUrl.setText(settings.cloudUrl)
        views.cloudKey.setText(settings.cloudKey)
        views.cloudModel.setText(settings.cloudModel)
        views.cloudUrl.doAfterTextChanged {
            val url = it.toString().trim()
            settings.cloudUrl = url
            views.cloudUrlLayout.error =
                if (url.isEmpty() || url.startsWith("https://")) null else getString(R.string.cloud_url_https)
        }
        views.cloudKey.doAfterTextChanged { settings.cloudKey = it.toString().trim() }
        views.cloudModel.doAfterTextChanged { settings.cloudModel = it.toString().trim() }

        // Also follows changes made in the floating window.
        observer = settings.observe {
            sliders.forEach { show -> show() }
            views.bilingual.isChecked = settings.bilingual
            views.speak.isChecked = settings.speak
            preview.refresh()
        }
        preview.refresh()
    }

    override fun onDestroyView() {
        observer?.close()
        observer = null
        super.onDestroyView()
    }

    /** Returns a function that shows the current value. */
    private fun SettingSliderBinding.bind(title: Int, unit: Int, range: IntRange, read: () -> Int, write: (Int) -> Unit): () -> Unit {
        this.title.setText(title)
        slider.contentDescription = getString(title)
        slider.valueFrom = range.first.toFloat()
        slider.valueTo = range.last.toFloat()
        slider.stepSize = 1f
        // A fragment restored by the system must show the setting, not the old slider state.
        slider.isSaveEnabled = false
        val show = {
            val value = read().coerceIn(range)
            this.value.text = getString(unit, value)
            if (slider.value.toInt() != value) slider.value = value.toFloat()
        }
        show()
        slider.addOnChangeListener { _, value, fromUser -> if (fromUser) write(value.toInt()) }
        return show
    }

    private fun MaterialSwitch.bind(read: () -> Boolean, write: (Boolean) -> Unit) {
        isSaveEnabled = false
        isChecked = read()
        setOnCheckedChangeListener { _, on -> if (on != read()) write(on) }
    }
}
