package com.livetranslator.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.livetranslator.app.databinding.ActivityMainBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var views: ActivityMainBinding
    private lateinit var settings: Settings
    private var modelsReady = false

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasMicrophonePermission()) startCaptions() else toast(R.string.need_record_permission)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settings = Settings(this)
        views = ActivityMainBinding.inflate(layoutInflater)
        setContentView(views.root)
        ViewCompat.setOnApplyWindowInsetsListener(views.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.updatePadding(top = bars.top, bottom = bars.bottom, left = bars.left, right = bars.right)
            insets
        }
        setUpChoices()
        setUpOnlineTranslation()
        views.start.setOnClickListener { onStartClick() }
        views.download.setOnClickListener { ModelDownloads.start(this, settings.lang) }
        views.history.setOnClickListener { startActivity(Intent(this, HistoryActivity::class.java)) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(ModelDownloads.state, CaptionService.isRunning, ::Pair).collect { (download, running) ->
                    views.start.setText(if (running) R.string.action_stop else R.string.action_start)
                    showLanguage()
                    // While running, the source is switched in the floating window.
                    views.sourceInternal.isEnabled = !running
                    views.sourceMic.isEnabled = !running
                    views.sources.check(if (settings.useMicrophone) R.id.source_mic else R.id.source_internal)
                    showModels(download)
                }
            }
        }
    }

    private fun setUpChoices() {
        SourceLang.entries.forEach { lang ->
            val chip = Chip(this).apply {
                id = android.view.View.generateViewId()
                tag = lang
                setText(lang.label)
                isCheckable = true
                setOnClickListener { selectLanguage(lang) }
            }
            views.languages.addView(chip)
        }
        views.sources.check(if (settings.useMicrophone) R.id.source_mic else R.id.source_internal)
        views.sources.addOnButtonCheckedListener { _, id, checked ->
            if (checked && !CaptionService.isRunning.value) settings.useMicrophone = id == R.id.source_mic
        }
        views.saveHistory.isChecked = settings.saveHistory
        views.saveHistory.setOnCheckedChangeListener { _, on -> settings.saveHistory = on }
        views.textSize.value = settings.textSize.toFloat()
        views.textSize.addOnChangeListener { _, value, _ -> settings.textSize = value.toInt() }
    }

    private fun setUpOnlineTranslation() {
        views.cloud.isChecked = settings.useCloud
        views.cloudFields.isVisible = settings.useCloud
        views.cloud.setOnCheckedChangeListener { _, on ->
            settings.useCloud = on
            views.cloudFields.isVisible = on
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

    private fun selectLanguage(lang: SourceLang) {
        if (CaptionService.isRunning.value) toast(R.string.change_in_overlay) else settings.lang = lang
        showLanguage()
        lifecycleScope.launch { showModels(ModelDownloads.state.value) }
    }

    private fun showLanguage() {
        for (i in 0 until views.languages.childCount) {
            val chip = views.languages.getChildAt(i) as Chip
            chip.isChecked = chip.tag == settings.lang
        }
    }

    private suspend fun showModels(download: DownloadState) {
        val lang = settings.lang
        val speechReady = CaptionService.modelStore(this).isReady(lang.speechModel)
        val translationReady = try {
            OfflineTranslator.isReady(lang.translateCodes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Cannot query translation models", e)
            false
        }
        modelsReady = speechReady && (translationReady || settings.cloudConfigured)
        val busy = download is DownloadState.Speech || download is DownloadState.Translation
        val megabytes = lang.speechModel.totalBytes / 1_000_000
        views.modelStatus.text = when {
            download is DownloadState.Speech -> getString(R.string.models_downloading_speech, download.percent, megabytes)
            download is DownloadState.Translation -> getString(R.string.models_downloading_translation)
            speechReady && translationReady -> getString(R.string.models_ready)
            download is DownloadState.SpeechFailed -> getString(R.string.models_failed_speech)
            download is DownloadState.TranslationFailed -> getString(R.string.models_failed_translation)
            speechReady -> getString(R.string.models_missing_translation)
            else -> getString(R.string.models_missing, megabytes)
        }
        views.progress.isVisible = busy
        views.progress.isIndeterminate = download is DownloadState.Translation
        if (download is DownloadState.Speech) views.progress.setProgressCompat(download.percent, false)
        views.download.isVisible = !busy && !(speechReady && translationReady)
    }

    private fun onStartClick() {
        if (CaptionService.isRunning.value) {
            CaptionService.stop(this)
            return
        }
        if (!modelsReady) {
            toast(R.string.need_models)
            return
        }
        if (!android.provider.Settings.canDrawOverlays(this)) {
            toast(R.string.need_overlay_permission)
            startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
            )
            return
        }
        if (hasMicrophonePermission()) {
            startCaptions()
        } else {
            val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) wanted += Manifest.permission.POST_NOTIFICATIONS
            permissions.launch(wanted.toTypedArray())
        }
    }

    private fun startCaptions() {
        startActivity(CaptureConsentActivity.intent(this, settings.useMicrophone))
    }

    private fun hasMicrophonePermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}
