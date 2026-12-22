package com.livetranslator.app

import android.os.Bundle
import android.os.SystemClock
import android.view.View
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.radiobutton.MaterialRadioButton
import com.livetranslator.app.databinding.FragmentSettingsBinding
import com.livetranslator.app.databinding.SettingSliderBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        views.theme.check(if (settings.dark) R.id.theme_black else R.id.theme_white)
        views.theme.addOnButtonCheckedListener { _, id, checked ->
            val dark = id == R.id.theme_black
            if (checked && dark != settings.dark) {
                settings.dark = dark
                App.applyTheme(dark)
            }
        }
        bindOffline(views, settings)
        bindOnline(views, settings)

        // Also follows changes made in the floating window.
        observer = settings.observe {
            sliders.forEach { show -> show() }
            views.bilingual.isChecked = settings.bilingual
            views.speak.isChecked = settings.speak
            preview.refresh()
        }
        preview.refresh()
    }

    private fun bindOffline(views: FragmentSettingsBinding, settings: Settings) {
        val store = CaptionService.modelStore(requireContext())
        fun showDelete() {
            views.localDrafts.isVisible = settings.largeModel
            views.deleteLarge.isVisible = !settings.largeModel && store.takesSpace(AppModel.TRANSLATION)
        }
        showDelete()
        views.offlineModel.check(if (settings.largeModel) R.id.offline_large else R.id.offline_small)
        views.offlineModel.addOnButtonCheckedListener { _, id, checked ->
            if (checked) settings.largeModel = id == R.id.offline_large
            showDelete()
        }
        views.localDrafts.bind({ settings.localDrafts }) { settings.localDrafts = it }
        views.deleteLarge.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) { store.delete(AppModel.TRANSLATION) }
                showDelete()
            }
        }
    }

    private fun bindOnline(views: FragmentSettingsBinding, settings: Settings) {
        fun showFields() {
            views.cloudFields.isVisible = settings.useCloud
            views.claudeFields.isVisible = settings.useClaude
            views.otherFields.isVisible = !settings.useClaude
        }
        showFields()
        views.cloud.bind({ settings.useCloud }) {
            settings.useCloud = it
            showFields()
        }
        views.provider.check(if (settings.useClaude) R.id.provider_claude else R.id.provider_other)
        views.provider.addOnButtonCheckedListener { _, id, checked ->
            if (checked) settings.useClaude = id == R.id.provider_claude
            showFields()
        }
        views.claudeKey.setText(settings.claudeKey)
        views.claudeKey.doAfterTextChanged { settings.claudeKey = it.toString().trim() }
        for (model in ClaudeModel.entries) {
            val button = MaterialRadioButton(requireContext())
            button.setText(model.label)
            button.id = View.generateViewId()
            button.isSaveEnabled = false
            views.claudeModel.addView(button)
            button.isChecked = model == settings.claudeModel
            button.setOnCheckedChangeListener { _, checked -> if (checked) settings.claudeModel = model }
        }
        views.liveDrafts.bind({ settings.liveDrafts }) { settings.liveDrafts = it }
        fun showUsage() {
            val usage = settings.claudeUsage
            views.usage.text = getString(R.string.usage, usage.input, usage.output, usage.dollars)
        }
        views.usageReset.setOnClickListener {
            settings.resetUsage()
            showUsage()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    showUsage()
                    delay(2000)
                }
            }
        }
        views.test.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                views.test.isEnabled = false
                views.testResult.setText(R.string.online_testing)
                views.testResult.text = test(settings)
                views.test.isEnabled = true
            }
        }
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
    }

    /** Translates a sentence and says how it went. */
    private suspend fun test(settings: Settings): String {
        val translator = settings.onlineTranslator() ?: return getString(R.string.online_incomplete)
        val sample = resources.getStringArray(R.array.preview_original).last()
        val started = SystemClock.elapsedRealtime()
        return try {
            val translation = translator.translate(sample, emptyList())
            getString(R.string.online_test_result, (SystemClock.elapsedRealtime() - started) / 1000f, sample, translation)
        } catch (e: OnlineException) {
            Log.w("Online translation test failed: ${e.problem}", e)
            // The part about falling back does not apply to a test.
            getString(e.problem.text).substringBefore('，') + "（${e.message}）"
        }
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
