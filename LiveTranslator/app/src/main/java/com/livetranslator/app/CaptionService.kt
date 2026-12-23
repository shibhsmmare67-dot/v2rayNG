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
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** @property revision which version of the sentence this is, as numbered by [Transcript] */
private class Heard(val caption: Caption, val revision: Int) {
    private val at = SystemClock.elapsedRealtime()
    val age: Long get() = SystemClock.elapsedRealtime() - at
}

/** Keeps listening, translating and showing captions while other apps are in front. */
class CaptionService : Service(), CaptionOverlay.Actions {
    private val scope = MainScope()
    private val main = Handler(Looper.getMainLooper())
    private val offline = OfflineTranslator()
    private var local: LocalModel? = null
    private val finals = Channel<Heard>(Channel.UNLIMITED)
    private val partials = MutableStateFlow<Heard?>(null)
    private val transcript = Transcript()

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
    private var onlineProblem: OnlineProblem? = null
    private var onlineRequests = 0
    private var draft: Job? = null
    private var lastDraft: Heard? = null
    private var lastDraftAt = 0L
    private var nextLocalDraftAt = 0L
    private var settingsObserver: AutoCloseable? = null
    private var sessionId: Long? = null
    @Volatile private var paused = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        settingsObserver = settings.observe(::onSettingsChanged)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        scope.launch {
            partials.filterNotNull().collect { heard ->
                // A job of its own, so that a finished sentence can cancel its last draft.
                draft = scope.launch { translatePartial(heard) }.also { it.join() }
            }
        }
        scope.launch { for (heard in finals) translateFinal(heard) }
        // A model that has just arrived is used from the next sentence on.
        scope.launch {
            ModelDownloads.state.collect {
                if (it == DownloadState.Idle && overlay != null) {
                    updateWorker()
                    prepareLocalModel()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_PAUSE -> onPauseClick()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Applies changes made in the app or in the floating window at once. */
    private fun onSettingsChanged() {
        overlay?.refreshSettings()
        updateWorker()
        if (settings.onlineTranslator() == null) onlineProblem = null
        prepareLocalModel()
        showStatus()
        if (settings.speak && overlay != null) enableSpeech() else if (!settings.speak) speech?.stop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onScreenChanged()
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
            avoidCrashingAgain()
            if (overlay == null) overlay = CaptionOverlay(this, settings, transcript, this)
            ensureWorker()
            prepareLocalModel()
            input = AudioInput(projection, ::onAudio) { main.post(::onInputLost) }
        } catch (e: Exception) {
            Log.e("Cannot start captions, microphone=${consent == null}", e)
            Toast.makeText(this, R.string.start_failed, Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        inputLost = false
        paused = false
        if (startedAt.value == null) startedAt.value = SystemClock.elapsedRealtime()
        overlay?.setPaused(false)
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

    /** Without this, a phone that cannot run the more accurate speech model would close the app on every start. */
    private fun avoidCrashingAgain() {
        val guard = modelStore(this).preciseGuard
        if (worker != null || !guard.crashed) return
        guard.reset()
        settings.preciseSpeech = false
        Toast.makeText(this, R.string.precise_crashed, Toast.LENGTH_LONG).show()
    }

    private fun isPrecise() = settings.preciseModel?.let { modelStore(this).isReady(it) } == true

    private fun updateWorker() = worker?.setLanguage(settings.lang, isPrecise())

    private fun ensureWorker() {
        worker?.let {
            it.discardPending()
            updateWorker()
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
            isPrecise(),
            onState = { state ->
                main.post {
                    workerState = state
                    showStatus()
                }
            },
            onCaption = { caption -> main.post { onCaption(caption) } },
        )
    }

    /** Loads the large model ahead of the first sentence, or frees its memory. */
    private fun prepareLocalModel() {
        if (overlay == null) return
        if (!settings.largeModel) {
            local?.close()
            local = null
        } else {
            localModel()
        }
    }

    /** The large model, or null when it is switched off or not downloaded. */
    private fun localModel(): LocalModel? {
        if (!settings.largeModel) return null
        local?.let { return it }
        val store = modelStore(this)
        if (!store.isReady(AppModel.TRANSLATION)) return null
        val file = File(store.directory(AppModel.TRANSLATION), AppModel.TRANSLATION.files.single().name)
        return LocalModel(file).also { local = it }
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
        val captions = overlay?.captions ?: return
        when {
            workerState == WorkerState.FAILED -> captions.setStatus(R.string.status_failed, false)
            inputLost -> captions.setStatus(R.string.status_input_lost, false)
            paused -> captions.setStatus(R.string.status_paused, true)
            workerState == WorkerState.LOADING -> captions.setStatus(R.string.status_loading, true)
            workerState == WorkerState.SILENT ->
                captions.setStatus(if (settings.useMicrophone) R.string.status_mic_silent else R.string.status_silent, false)
            translateFailed -> captions.setStatus(R.string.status_translate_failed, false)
            onlineProblem != null -> onlineProblem?.let { captions.setStatus(it.text, false) }
            else -> captions.setStatus(null, true)
        }
    }

    private fun onCaption(caption: Caption) {
        if (paused) return
        val revision = transcript.hear(caption.segment, caption.text, caption.isFinal) ?: return
        val heard = Heard(caption, revision)
        if (caption.isFinal) {
            draft?.cancel()
            finals.trySend(heard)
        } else {
            partials.value = heard
        }
    }

    /** Translates a sentence that is still being spoken. */
    private suspend fun translatePartial(first: Heard) {
        // Drafts from the phone are quicker, and cost nothing.
        val online = if (localModel() == null) settings.onlineTranslator() else null
        if (online == null) {
            if (localModel() == null) {
                val text = translateOffline(first) ?: return
                transcript.translate(first.caption.segment, first.revision, text)
                return
            }
            if (!settings.localDrafts || isHot()) return
            // Rest at least as long as the last draft took: that halves the heat.
            delay(nextLocalDraftAt - SystemClock.elapsedRealtime())
            val heard = partials.value ?: return
            if (transcript.isFinal(heard.caption.segment) || heard.caption.text.length < MIN_DRAFT) return
            val started = SystemClock.elapsedRealtime()
            try {
                val text = translateOffline(heard) ?: return
                transcript.translate(heard.caption.segment, heard.revision, text)
            } finally {
                val now = SystemClock.elapsedRealtime()
                nextLocalDraftAt = now + (now - started).coerceIn(MIN_REST, MAX_REST)
            }
            return
        }
        if (!settings.liveDrafts) return
        // Every draft costs money, so wait until there is something new to say.
        delay(lastDraftAt + DRAFT_INTERVAL - SystemClock.elapsedRealtime())
        val heard = partials.value ?: return
        val caption = heard.caption
        if (heard === lastDraft || transcript.isFinal(caption.segment) || caption.text.length < MIN_DRAFT) return
        if (caption.lang !in OfflineTranslator.SUPPORTED) {
            transcript.translate(caption.segment, heard.revision, caption.text)
            return
        }
        lastDraft = heard
        lastDraftAt = SystemClock.elapsedRealtime()
        translateOnline(online, heard, showProgress = true, ONLINE_LIMIT)?.let { transcript.translate(caption.segment, heard.revision, it) }
    }

    /** Drafts are a luxury; without them a warm phone can recover before Android slows it down. */
    private fun isHot() = getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE

    private suspend fun translateFinal(heard: Heard) {
        val time = System.currentTimeMillis()
        val online = settings.onlineTranslator()
        if (online == null || heard.caption.lang !in OfflineTranslator.SUPPORTED || onlineRequests >= MAX_ONLINE_REQUESTS) {
            finishFinal(heard, time, translateOffline(heard))
            return
        }
        val segment = heard.caption.segment
        val large = localModel() != null
        var spoken = false
        // The phone's own translation appears first, so that a slow service never leaves a sentence blank.
        val quick = scope.async {
            // The small model is a last resort: its text would only distract from the better one.
            if (!large) delay(PATIENCE)
            translateOffline(heard)?.also {
                transcript.translate(segment, heard.revision, it)
                if (large) {
                    speak(it)
                    spoken = true
                }
            }
        }
        // Not awaited: a slow service must not hold up the next sentence either.
        onlineRequests++
        scope.launch {
            val better = try {
                translateOnline(online, heard, showProgress = !large, ONLINE_LIMIT)
            } finally {
                onlineRequests--
            }
            if (better == null) {
                finishFinal(heard, time, quick.await(), aloud = !spoken)
            } else {
                quick.cancel()
                // The next revision, because parts of the quick translation may still be on their way.
                transcript.translate(segment, heard.revision + 1, better)
                finishFinal(heard, time, better, aloud = !spoken)
            }
        }
        if (large) quick.join()
    }

    private suspend fun finishFinal(heard: Heard, time: Long, text: String?, aloud: Boolean = true) {
        translateFailed = text == null
        showStatus()
        if (text != null) {
            transcript.translate(heard.caption.segment, heard.revision, text)
            if (aloud) speak(text)
        }
        if (settings.saveHistory) save(CaptionRecord(time, heard.caption.text, text.orEmpty()))
    }

    /** Returns null when the service failed or took longer than [limit]. */
    private suspend fun translateOnline(online: OnlineTranslator, heard: Heard, showProgress: Boolean, limit: Long): String? {
        val segment = heard.caption.segment
        return try {
            val text = withTimeoutOrNull(limit) {
                online.translate(heard.caption.text, transcript.before(segment, CONTEXT_LINES)) { soFar ->
                    if (showProgress) main.post { transcript.progress(segment, heard.revision, soFar) }
                }
            }
            onlineProblem = if (text == null) OnlineProblem.SLOW else null
            text
        } catch (e: OnlineException) {
            Log.w("Online translation failed: ${e.problem}", e)
            onlineProblem = e.problem
            null
        } finally {
            showStatus()
        }
    }

    private suspend fun translateOffline(heard: Heard): String? {
        val model = localModel()
        if (model == null || heard.caption.lang !in OfflineTranslator.SUPPORTED) return translateSmall(heard.caption)
        // When the phone cannot keep up, a rough translation now beats a good one far behind the stream.
        if (heard.age > MAX_DELAY) translateSmall(heard.caption)?.let { return it }
        val segment = heard.caption.segment
        return try {
            model.translate(heard.caption.text, heard.caption.isFinal) { soFar ->
                main.post { transcript.progress(segment, heard.revision, soFar) }
            }
        } catch (e: IOException) {
            Log.w("Large on-device model failed for ${heard.caption.lang}", e)
            translateSmall(heard.caption)
        }
    }

    private suspend fun translateSmall(caption: Caption): String? = try {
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
                    speech = null
                    engine.shutdown()
                    Toast.makeText(this, R.string.speak_unavailable, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun speak(text: String) {
        // Through the microphone the app would hear and translate itself.
        if (settings.speak && speechReady && !settings.useMicrophone) {
            // Cutting off an old sentence keeps the voice in step with the stream.
            speech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
        }
    }

    override fun onLanguageClick() {
        // Skip languages whose speech model has not been downloaded.
        var next = settings.lang.next()
        while (next != settings.lang && !modelStore(this).isReady(next.speechModel)) next = next.next()
        if (next == settings.lang) return
        settings.lang = next
        if (localModel() != null) return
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
        if (settings.speak && settings.useMicrophone) {
            Toast.makeText(this, R.string.speak_needs_internal, Toast.LENGTH_LONG).show()
        }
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

    override fun onOpenAppClick() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onCloseClick() = stopSelf()

    override fun onDestroy() {
        startedAt.value = null
        settingsObserver?.close()
        closeInput()
        worker?.close()
        overlay?.remove()
        overlay = null
        speech?.shutdown()
        scope.cancel()
        offline.close()
        local?.close()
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
        private const val MAX_ONLINE_REQUESTS = 4

        /** After this a sentence is left as it is: the conversation has moved on. */
        private const val ONLINE_LIMIT = 10_000L

        /** How long to wait for the service before the small model steps in. */
        private const val PATIENCE = 2_500L
        private const val DRAFT_INTERVAL = 1_500L
        private const val MIN_DRAFT = 4
        private const val MIN_REST = 700L
        private const val MAX_REST = 3_000L
        private const val MAX_DELAY = 8_000L
        private const val ACTION_START = "start"
        private const val ACTION_PAUSE = "pause"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_CONSENT = "consent"

        private val startedAt = MutableStateFlow<Long?>(null)

        /** When captions started, in [SystemClock.elapsedRealtime], or null while stopped. */
        val runningSince: StateFlow<Long?> = startedAt.asStateFlow()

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
