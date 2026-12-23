package com.livetranslator.app

import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.ArrayAdapter
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.livetranslator.app.databinding.DialogModelsBinding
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
        fun showColor() = views.captionColor.check(settings.captionColor.button)
        showColor()
        views.captionColor.addOnButtonCheckedListener { _, id, checked ->
            val color = CaptionColor.entries.first { it.button == id }
            if (checked && color != settings.captionColor) settings.captionColor = color
        }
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
            showColor()
            views.bilingual.isChecked = settings.bilingual
            views.speak.isChecked = settings.speak
            preview.refresh()
        }
        preview.refresh()
    }

    private fun bindOffline(views: FragmentSettingsBinding, settings: Settings) {
        val store = CaptionService.modelStore(requireContext())
        val preciseModels = SourceLang.entries.mapNotNull { it.preciseModel }.distinct()
        fun showDelete() {
            views.localDrafts.isVisible = settings.largeModel
            views.deletePrecise.isVisible = !settings.preciseSpeech && preciseModels.any(store::takesSpace)
            views.deleteLarge.isVisible = !settings.largeModel && store.takesSpace(AppModel.TRANSLATION)
        }
        showDelete()
        views.offlineModel.check(if (settings.largeModel) R.id.offline_large else R.id.offline_small)
        views.offlineModel.addOnButtonCheckedListener { _, id, checked ->
            if (checked) settings.largeModel = id == R.id.offline_large
            showDelete()
        }
        views.localDrafts.bind({ settings.localDrafts }) { settings.localDrafts = it }
        views.preciseSpeech.bind({ settings.preciseSpeech }) {
            settings.preciseSpeech = it
            showDelete()
        }
        views.deletePrecise.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) { preciseModels.forEach(store::delete) }
                showDelete()
            }
        }
        views.deleteLarge.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) { store.delete(AppModel.TRANSLATION) }
                showDelete()
            }
        }
    }

    private fun bindOnline(views: FragmentSettingsBinding, settings: Settings) {
        fun showUrlError() {
            val url = settings.serviceUrl
            views.cloudUrlLayout.error =
                if (url.isEmpty() || Endpoint.clean(url) != null) null else getString(R.string.cloud_url_invalid)
        }
        fun showService() {
            views.cloudFields.isVisible = settings.useCloud
            views.service.text = getString(R.string.service, getString(settings.service.label))
            views.serviceHint.setText(settings.service.hint)
            views.cloudUrlLayout.isVisible = settings.service == AiService.CUSTOM
            views.cloudUrl.setText(settings.serviceUrl)
            views.cloudKey.setText(settings.serviceKey)
            views.cloudModel.setText(settings.serviceModel)
            views.testResult.text = null
            showUrlError()
        }
        // The system would otherwise fill in what was typed for another service.
        listOf(views.cloudUrl, views.cloudKey, views.cloudModel).forEach { it.isSaveEnabled = false }
        showService()
        views.cloud.bind({ settings.useCloud }) {
            settings.useCloud = it
            showService()
        }
        views.service.setOnClickListener {
            val labels = AiService.entries.map { getString(it.label) }.toTypedArray()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.service_title)
                .setSingleChoiceItems(labels, settings.service.ordinal) { dialog, index ->
                    dialog.dismiss()
                    settings.service = AiService.entries[index]
                    showService()
                }
                .show()
        }
        views.cloudUrl.doAfterTextChanged {
            settings.serviceUrl = it.toString().trim()
            showUrlError()
        }
        views.cloudKey.doAfterTextChanged { settings.serviceKey = it.toString().trim() }
        views.cloudModel.doAfterTextChanged { settings.serviceModel = it.toString().trim() }
        views.chooseModel.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                views.chooseModel.isEnabled = false
                chooseModel(settings, views)
                views.chooseModel.isEnabled = true
            }
        }
        views.liveDrafts.bind({ settings.liveDrafts }) { settings.liveDrafts = it }
        fun showUsage() {
            val usage = settings.usage
            val text = if (usage.dollars > 0) R.string.usage_priced else R.string.usage
            views.usage.text = getString(text, usage.input, usage.output, usage.dollars)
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
    }

    private suspend fun chooseModel(settings: Settings, views: FragmentSettingsBinding) {
        val endpoints = settings.service.endpoints(settings.serviceUrl, settings.serviceModel)
        if (endpoints.isEmpty()) {
            views.testResult.setText(R.string.need_address)
            return
        }
        views.testResult.setText(R.string.models_loading)
        val key = settings.serviceKey
        val names = try {
            withContext(Dispatchers.IO) { OnlineTranslator.models(endpoints, key) }
        } catch (e: OnlineException) {
            Log.w("Cannot list models: ${e.problem}", e)
            views.testResult.text = getString(R.string.models_none, e.reply.ifEmpty { e.message.orEmpty() })
            return
        }
        views.testResult.text = null
        val dialog = DialogModelsBinding.inflate(layoutInflater)
        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_list_item_1, names.toMutableList())
        dialog.list.adapter = adapter
        dialog.search.doAfterTextChanged { typed ->
            adapter.clear()
            adapter.addAll(names.filter { it.contains(typed.toString().trim(), ignoreCase = true) })
        }
        val shown = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.choose_model).setView(dialog.root).show()
        dialog.list.setOnItemClickListener { _, _, position, _ ->
            views.cloudModel.setText(adapter.getItem(position))
            shown.dismiss()
        }
    }

    /** Translates a sentence and says how it went. */
    private suspend fun test(settings: Settings): String {
        // Whoever tests may have changed something at the service.
        settings.forgetEndpoint()
        var thought = false
        val translator = settings.onlineTranslator { thought = it.thought } ?: return getString(R.string.online_incomplete)
        val sample = resources.getStringArray(R.array.preview_original).last()
        return try {
            // The first request also finds out how to talk to the service, so only the second is timed.
            translator.translate(sample, emptyList())
            val started = SystemClock.elapsedRealtime()
            val translation = (settings.onlineTranslator { thought = it.thought } ?: translator).translate(sample, emptyList())
            buildString {
                append(getString(R.string.online_test_result, (SystemClock.elapsedRealtime() - started) / 1000f, sample, translation))
                settings.endpoints().singleOrNull()?.let {
                    append('\n').append(getString(R.string.online_format, "${it.format.title} · ${it.base}"))
                }
                if (thought) append("\n").append(getString(R.string.online_thinks))
            }
        } catch (e: OnlineException) {
            Log.w("Online translation test failed: ${e.problem}", e)
            // The part about falling back does not apply to a test.
            getString(e.problem.text).substringBefore('，') + "（${e.message}）" + if (e.reply.isEmpty()) "" else "\n${e.reply}"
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
