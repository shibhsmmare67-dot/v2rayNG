package com.livetranslator.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.livetranslator.app.databinding.FragmentDashboardBinding
import com.livetranslator.app.databinding.TileBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Status, quick choices and the start button. */
class DashboardFragment : Fragment(R.layout.fragment_dashboard) {
    private var modelsReady = false

    /** Bumped whenever a setting changes. */
    private val settingsVersion = MutableStateFlow(0)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasMicrophonePermission()) startCaptions() else toast(R.string.need_record_permission)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val views = FragmentDashboardBinding.bind(view)
        val settings = Settings(requireContext())
        val preview = OverlayPreview(views.preview, settings)

        views.language.set(R.drawable.ic_language, R.string.section_language) { chooseLanguage(settings) }
        views.source.set(R.drawable.ic_mic, R.string.section_source) { chooseSource(settings) }
        views.engine.set(R.drawable.ic_translate, R.string.section_engine) { openTab(R.id.tab_settings) }
        views.records.set(R.drawable.ic_history, R.string.action_history) { openTab(R.id.tab_history) }
        views.previewCard.setOnClickListener { openTab(R.id.tab_settings) }
        views.download.setOnClickListener { ModelDownloads.start(requireContext(), settings) }
        views.start.setOnClickListener { onStartClick(settings) }

        views.notice.setOnClickListener { showNotice() }
        if (settings.noticeSeen < NOTICE) {
            settings.noticeSeen = NOTICE
            showNotice()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val observer = settings.observe { settingsVersion.value++ }
                try {
                    launch { CaptionService.runningSince.collectLatest { showRunning(views, it) } }
                    launch { showRecordCount(views) }
                    combine(ModelDownloads.state, settingsVersion, ::Pair).collect { (download, _) ->
                        preview.refresh()
                        views.language.value.setText(settings.lang.label)
                        views.source.value.setText(if (settings.useMicrophone) R.string.source_mic else R.string.source_internal)
                        views.engine.value.setText(
                            when {
                                settings.cloudConfigured -> settings.service.label
                                settings.largeModel -> R.string.engine_large
                                else -> R.string.engine_offline
                            },
                        )
                        showModels(views, settings, download)
                    }
                } finally {
                    observer.close()
                }
            }
        }
    }

    /** Which parts work in mainland China. */
    private fun showNotice() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.notice_title)
            .setMessage(getText(R.string.notice_text))
            .setPositiveButton(R.string.notice_close, null)
            .show()
    }

    private fun TileBinding.set(icon: Int, title: Int, onClick: () -> Unit) {
        this.icon.setImageResource(icon)
        this.title.setText(title)
        root.setOnClickListener { onClick() }
    }

    private fun openTab(id: Int) = (requireActivity() as MainActivity).openTab(id)

    private suspend fun showRunning(views: FragmentDashboardBinding, since: Long?) {
        views.start.setIconResource(if (since == null) R.drawable.ic_play else R.drawable.ic_stop)
        views.state.setText(if (since == null) R.string.state_stopped else R.string.state_running)
        views.state.setTextColor(
            MaterialColors.getColor(
                views.state,
                if (since == null) com.google.android.material.R.attr.colorOnSurfaceVariant else androidx.appcompat.R.attr.colorPrimary,
            ),
        )
        if (since == null) {
            views.start.setText(R.string.action_start)
            return
        }
        views.start.contentDescription = getString(R.string.action_stop)
        while (true) {
            views.start.text = DateUtils.formatElapsedTime((SystemClock.elapsedRealtime() - since) / 1000)
            delay(1000)
        }
    }

    private suspend fun showRecordCount(views: FragmentDashboardBinding) {
        val store = HistoryStore.get(requireContext())
        while (true) {
            val count = withContext(Dispatchers.IO) { store.captionCount() }
            views.records.value.text = getString(R.string.caption_count, count)
            delay(5000)
        }
    }

    private suspend fun showModels(views: FragmentDashboardBinding, settings: Settings, download: DownloadState) {
        val lang = settings.lang
        val store = CaptionService.modelStore(requireContext())
        val speechReady = store.isReady(lang.speechModel)
        val largeReady = settings.largeModel && store.isReady(AppModel.TRANSLATION)
        val smallReady = try {
            OfflineTranslator.isReady(lang.translateCodes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Cannot query translation models", e)
            false
        }
        // The small model is enough to start with, but the chosen one is still offered.
        val translationReady = if (settings.largeModel) largeReady else smallReady
        modelsReady = speechReady && (translationReady || smallReady || settings.cloudConfigured)
        val busy = download is DownloadState.Speech || download is DownloadState.Large ||
            download is DownloadState.Translation || download is DownloadState.Precise
        val preciseReady = settings.preciseModel?.let(store::isReady) ?: true
        val preciseMegabytes = (lang.preciseModel?.totalBytes ?: 0) / 1_000_000
        val megabytes = lang.speechModel.totalBytes / 1_000_000
        val largeMegabytes = AppModel.TRANSLATION.totalBytes / 1_000_000
        views.modelStatus.text = when {
            download is DownloadState.Speech -> getString(R.string.models_downloading_speech, download.percent, megabytes)
            download is DownloadState.Large -> getString(R.string.models_downloading_large, download.percent, largeMegabytes)
            download is DownloadState.Translation -> getString(R.string.models_downloading_translation)
            download is DownloadState.Precise -> getString(R.string.models_downloading_precise, download.percent, preciseMegabytes)
            speechReady && translationReady && preciseReady -> getString(R.string.models_ready)
            speechReady && translationReady ->
                getString(if (download is DownloadState.PreciseFailed) R.string.models_failed_precise else R.string.models_missing_precise, preciseMegabytes)
            download is DownloadState.SpeechFailed -> getString(R.string.models_failed_speech)
            download is DownloadState.LargeFailed -> getString(R.string.models_failed_large)
            download is DownloadState.TranslationFailed -> getString(R.string.models_failed_translation)
            speechReady && settings.largeModel -> getString(R.string.models_missing_large, largeMegabytes)
            speechReady -> getString(R.string.models_missing_translation)
            settings.largeModel -> getString(R.string.models_missing_with_large, megabytes, largeMegabytes)
            else -> getString(R.string.models_missing, megabytes)
        }
        views.progress.isVisible = busy
        views.progress.isIndeterminate = download is DownloadState.Translation
        if (download is DownloadState.Speech) views.progress.setProgressCompat(download.percent, false)
        if (download is DownloadState.Large) views.progress.setProgressCompat(download.percent, false)
        if (download is DownloadState.Precise) views.progress.setProgressCompat(download.percent, false)
        views.download.isVisible = !busy && !(speechReady && translationReady && preciseReady)
    }

    private fun chooseLanguage(settings: Settings) {
        val labels = SourceLang.entries.map { getString(it.label) }.toTypedArray()
        choose(R.string.section_language, labels, settings.lang.ordinal) { index ->
            val lang = SourceLang.entries[index]
            // A running service would fail on a model that is not there.
            if (CaptionService.runningSince.value != null &&
                !CaptionService.modelStore(requireContext()).isReady(lang.speechModel)
            ) {
                toast(R.string.stop_to_download)
            } else {
                settings.lang = lang
            }
        }
    }

    private fun chooseSource(settings: Settings) {
        val labels = arrayOf(getString(R.string.source_internal), getString(R.string.source_mic))
        choose(R.string.section_source, labels, if (settings.useMicrophone) 1 else 0) { index ->
            val microphone = index == 1
            if (CaptionService.runningSince.value == null) {
                settings.useMicrophone = microphone
            } else if (microphone != settings.useMicrophone) {
                startActivity(CaptureConsentActivity.intent(requireContext(), microphone))
            }
        }
    }

    private fun choose(title: Int, labels: Array<String>, selected: Int, onChosen: (Int) -> Unit) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setSingleChoiceItems(labels, selected) { dialog, index ->
                dialog.dismiss()
                onChosen(index)
            }
            .show()
    }

    private fun onStartClick(settings: Settings) {
        val context = requireContext()
        when {
            CaptionService.runningSince.value != null -> CaptionService.stop(context)
            !modelsReady -> toast(R.string.need_models)
            !android.provider.Settings.canDrawOverlays(context) -> {
                toast(R.string.need_overlay_permission)
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ),
                )
            }
            hasMicrophonePermission() -> startCaptions()
            else -> {
                val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) wanted += Manifest.permission.POST_NOTIFICATIONS
                permissions.launch(wanted.toTypedArray())
            }
        }
    }

    private fun startCaptions() {
        val context = requireContext()
        startActivity(CaptureConsentActivity.intent(context, Settings(context).useMicrophone))
    }

    private fun hasMicrophonePermission() = ContextCompat.checkSelfPermission(
        requireContext(), Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED

    private fun toast(text: Int) = Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

    private companion object {
        /** Raise this when the notice changes, to show it once more. */
        const val NOTICE = 1
    }
}
