package com.livetranslator.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keeps listening, translating and showing captions while other apps are in front. */
class CaptionService : Service(), CaptionOverlay.Actions {
    private val scope = MainScope()
    private val main = Handler(Looper.getMainLooper())
    private val offline = OfflineTranslator()
    private val finals = Channel<Caption>(Channel.UNLIMITED)
    private val partials = MutableStateFlow<Caption?>(null)

    private lateinit var settings: Settings
    private var overlay: CaptionOverlay? = null
    private var worker: SpeechWorker? = null
    private var input: AudioInput? = null
    private var projection: MediaProjection? = null
    private var speech: TextToSpeech? = null
    private var speechReady = false
    private var workerState = WorkerState.LOADING
    private var inputLost = false
    private var translateFailed = false
    private var latestSegment = 0L
    private var lastFinal = 0L
    private val recent = ArrayDeque<String>()
    private var sessionId: Long? = null
    @Volatile private var paused = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        scope.launch { partials.filterNotNull().collect { translatePartial(it) } }
        scope.launch { for (caption in finals) translateFinal(caption) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_PAUSE -> onPauseClick()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        val consent = IntentCompat.getParcelableExtra(intent, EXTRA_CONSENT, Intent::class.java)
        try {
            // Android requires the matching service type before audio or the projection is used.
            val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION.takeIf { consent != null } ?: 0
            ServiceCompat.startForeground(this, NOTIFICATION, notification(), types or microphoneType())
            closeInput()
            projection = consent?.let(::openProjection)
            settings.useMicrophone = projection == null
            if (overlay == null) overlay = CaptionOverlay(this, settings, this)
            ensureWorker()
            input = AudioInput(projection, ::onAudio) { main.post(::onInputLost) }
        } catch (e: Exception) {
            Log.e("Cannot start captions, microphone=${consent == null}", e)
            Toast.makeText(this, R.string.start_failed, Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        inputLost = false
        paused = false
        running.value = true
        overlay?.setPaused(false)
        overlay?.refreshSettings()
        if (settings.speak) enableSpeech()
        showStatus()
    }

    // The microphone type only exists since Android 11; before that no type is needed for it.
    private fun microphoneType(): Int =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }

    private fun openProjection(consent: Intent): MediaProjection? {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val new = manager.getMediaProjection(Activity.RESULT_OK, consent) ?: return null
        new.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    if (projection === new) onInputLost()
                }
            },
            main,
        )
        return new
    }

    private fun ensureWorker() {
        worker?.let {
            it.discardPending()
            return
        }
        val vad = File(filesDir, "silero_vad.onnx")
        if (!vad.exists()) {
            val temp = File(filesDir, "silero_vad.tmp")
            assets.open("silero_vad.onnx").use { from -> temp.outputStream().use(from::copyTo) }
            check(temp.renameTo(vad)) { "Cannot save voice detector" }
        }
        worker = SpeechWorker(
            modelStore(this),
            vad,
            settings.lang,
            onState = { state ->
                main.post {
                    workerState = state
                    showStatus()
                }
            },
            onCaption = { caption -> main.post { onCaption(caption) } },
        )
    }

    private fun onAudio(window: FloatArray) {
        if (!paused) worker?.offer(window)
    }

    private fun onInputLost() {
        if (input == null) return
        inputLost = true
        closeInput()
        showStatus()
    }

    private fun closeInput() {
        input?.close()
        input = null
        val old = projection
        projection = null
        old?.stop()
    }

    private fun showStatus() {
        val overlay = overlay ?: return
        val lowSignal = workerState == WorkerState.SILENT
        when {
            workerState == WorkerState.FAILED -> overlay.setStatus(R.string.status_failed, false)
            inputLost -> overlay.setStatus(R.string.status_input_lost, false)
            paused -> overlay.setStatus(R.string.status_paused, true)
            workerState == WorkerState.LOADING -> overlay.setStatus(R.string.status_loading, true)
            lowSignal && !settings.useMicrophone -> overlay.setStatus(R.string.status_silent, false)
            lowSignal -> overlay.setStatus(R.string.status_mic_silent, false)
            translateFailed -> overlay.setStatus(R.string.status_translate_failed, false)
            else -> overlay.setStatus(R.string.status_listening, true)
        }
    }

    private fun onCaption(caption: Caption) {
        val overlay = overlay ?: return
        if (paused) return
        if (caption.segment != latestSegment) {
            // The finished sentence stays readable above the new one.
            if (lastFinal == latestSegment) overlay.showPrevious(recent.lastOrNull().orEmpty())
            overlay.showTranslation("")
            latestSegment = caption.segment
        }
        overlay.showOriginal(caption.text)
        if (caption.isFinal) finals.trySend(caption) else partials.value = caption
    }

    /** Partial captions always use the on-device translator, which is fast and free. */
    private suspend fun translatePartial(caption: Caption) {
        val text = translateOffline(caption) ?: return
        // The sentence may have been completed or replaced while it was being translated.
        if (partials.value == caption && caption.segment == latestSegment && caption.segment > lastFinal) {
            overlay?.showTranslation(text)
        }
    }

    private suspend fun translateFinal(caption: Caption) {
        lastFinal = caption.segment
        val time = System.currentTimeMillis()
        val text = translateOnline(caption) ?: translateOffline(caption)
        translateFailed = text == null
        showStatus()
        if (text != null) {
            // Once the next sentence is on screen, this one moves to the line above it.
            if (caption.segment == latestSegment) {
                overlay?.showPrevious(recent.lastOrNull().orEmpty())
                overlay?.showTranslation(text)
            } else {
                overlay?.showPrevious(text)
            }
            recent.addLast(text)
            if (recent.size > CONTEXT_LINES) recent.removeFirst()
            speak(text)
        }
        if (settings.saveHistory) save(CaptionRecord(time, caption.text, text.orEmpty()))
    }

    private suspend fun translateOnline(caption: Caption): String? {
        if (!settings.cloudConfigured || caption.lang !in OfflineTranslator.SUPPORTED) return null
        return try {
            CloudTranslator(settings.cloudUrl, settings.cloudKey, settings.cloudModel)
                .translate(caption.text, recent.toList())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Online translation failed, using on-device translation", e)
            null
        }
    }

    private suspend fun translateOffline(caption: Caption): String? = try {
        offline.translate(caption.text, caption.lang)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("On-device translation failed for ${caption.lang}", e)
        null
    }

    private suspend fun save(record: CaptionRecord) {
        val store = HistoryStore.get(this)
        try {
            sessionId = withContext(Dispatchers.IO) {
                val id = sessionId ?: store.newSession(record.timeMillis)
                store.add(id, record)
                id
            }
        } catch (e: android.database.SQLException) {
            // Also reached when the current session was deleted from the history screen.
            Log.e("Cannot save caption", e)
            sessionId = null
        }
    }

    private fun enableSpeech() {
        if (speech != null) return
        speech = TextToSpeech(this) { status ->
            main.post {
                val engine = speech ?: return@post
                speechReady = status == TextToSpeech.SUCCESS &&
                    engine.setLanguage(Locale.SIMPLIFIED_CHINESE) >= TextToSpeech.LANG_AVAILABLE
                if (speechReady) {
                    engine.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                } else {
                    settings.speak = false
                    overlay?.refreshSettings()
                    Toast.makeText(this, R.string.speak_unavailable, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun speak(text: String) {
        // Through the microphone the app would hear and translate itself.
        if (settings.speak && speechReady && !settings.useMicrophone) {
            speech?.speak(text, TextToSpeech.QUEUE_ADD, null, null)
        }
    }

    override fun onLanguageClick() {
        // Skip languages whose speech model has not been downloaded.
        var next = settings.lang.next()
        while (next != settings.lang && !modelStore(this).isReady(next.speechModel)) next = next.next()
        if (next == settings.lang) return
        settings.lang = next
        worker?.setLanguage(next)
        overlay?.refreshSettings()
        scope.launch {
            val ready = runCatching { OfflineTranslator.isReady(next.translateCodes) }.getOrDefault(false)
            if (!ready) {
                Toast.makeText(this@CaptionService, R.string.translate_model_missing, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onSourceClick() {
        startActivity(CaptureConsentActivity.intent(this, microphone = !settings.useMicrophone))
    }

    override fun onSpeakClick() {
        settings.speak = !settings.speak
        if (settings.speak) {
            enableSpeech()
            if (settings.useMicrophone) Toast.makeText(this, R.string.speak_needs_internal, Toast.LENGTH_LONG).show()
        } else {
            speech?.stop()
        }
        overlay?.refreshSettings()
    }

    override fun onPauseClick() {
        if (overlay == null) return
        if (inputLost) {
            // Android ended the capture; it can only resume with a new permission.
            startActivity(CaptureConsentActivity.intent(this, settings.useMicrophone))
            return
        }
        paused = !paused
        if (paused) speech?.stop()
        worker?.discardPending()
        overlay?.setPaused(paused)
        showStatus()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())
    }

    override fun onCloseClick() = stopSelf()

    override fun onDestroy() {
        running.value = false
        closeInput()
        worker?.close()
        overlay?.remove()
        overlay = null
        speech?.shutdown()
        scope.cancel()
        offline.close()
        super.onDestroy()
    }

    private fun notification(): Notification {
        fun service(action: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, CaptionService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_caption)
            .setContentTitle(getString(if (paused) R.string.status_paused else R.string.notification_title))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, getString(if (paused) R.string.action_resume else R.string.action_pause), service(ACTION_PAUSE, 1))
            .addAction(0, getString(R.string.action_stop), service(ACTION_STOP, 2))
            .build()
    }

    companion object {
        private const val CHANNEL = "captions"
        private const val NOTIFICATION = 1
        private const val CONTEXT_LINES = 4
        private const val ACTION_START = "start"
        private const val ACTION_PAUSE = "pause"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_CONSENT = "consent"

        private val running = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = running.asStateFlow()

        fun modelStore(context: Context) = ModelStore(File(context.filesDir, "models"))

        fun startMicrophone(context: Context) = start(context, null)

        fun startInternal(context: Context, consent: Intent) = start(context, consent)

        fun stop(context: Context) {
            context.stopService(Intent(context, CaptionService::class.java))
        }

        private fun start(context: Context, consent: Intent?) {
            val intent = Intent(context, CaptionService::class.java).setAction(ACTION_START)
            if (consent != null) intent.putExtra(EXTRA_CONSENT, consent)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
