package com.livetranslator.app

import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

enum class WorkerState { LOADING, LISTENING, SILENT, FAILED }

/**
 * Finds sentences on one thread and recognises them on another, so a slow phone never delays
 * listening. Callbacks arrive on those threads.
 */
class SpeechWorker(
    private val store: ModelStore,
    private val vadModel: File,
    lang: SourceLang,
    precise: Boolean,
    private val onState: (WorkerState) -> Unit,
    private val onCaption: (Caption) -> Unit,
) : AutoCloseable {
    @Volatile private var running = true
    /** @property precise whether finished sentences are heard again by [SourceLang.preciseModel] */
    private data class Choice(val lang: SourceLang, val precise: Boolean)

    @Volatile private var wanted = Choice(lang, precise)
    @Volatile private var generation = 0
    @Volatile private var loaded = false
    @Volatile private var silent = false
    @Volatile private var failed = false

    /** Seconds needed to recognise one second of speech, smoothed. */
    @Volatile private var recognitionLoad = 0.0
    private val audio = ArrayBlockingQueue<FloatArray>(AUDIO_WINDOWS)
    private val utterances = RecognitionQueue()
    private var reported: WorkerState? = null

    init {
        report()
        guardedThread("speech-listener", ::listen)
        guardedThread("speech-recogniser") { while (running) recogniseIn(wanted) }
    }

    fun setLanguage(lang: SourceLang, precise: Boolean) {
        wanted = Choice(lang, precise)
    }

    /** Drops audio that has not been recognised yet. */
    fun discardPending() {
        generation++
    }

    /**
     * Never blocks. When the device cannot keep up, the whole backlog is dropped at once: dropping
     * single windows would leave only fragments that cannot be recognised.
     */
    fun offer(window: FloatArray) {
        if (!audio.offer(window)) {
            audio.clear()
            audio.offer(window)
        }
    }

    override fun close() {
        running = false
    }

    private fun listen() = VoiceDetector(vadModel).use { detector ->
        val segmenter = SpeechSegmenter(
            detector::speechProbability,
            wantsPartial = { loaded && utterances.isIdle() },
            slowDevice = { recognitionLoad > SLOW_LOAD },
            onUtterance = utterances::put,
        )
        var seen = generation
        var silentWindows = 0
        while (running) {
            if (seen != generation) {
                seen = generation
                audio.clear()
                utterances.clear()
                segmenter.reset()
                silentWindows = 0
            }
            val window = audio.poll(200, TimeUnit.MILLISECONDS) ?: continue
            // Apps that forbid capture deliver exact zeros rather than quiet noise.
            silentWindows = if (window.all { it == 0f }) silentWindows + 1 else 0
            silent = silentWindows >= SILENT_WINDOWS
            report()
            segmenter.accept(window)
        }
    }

    private fun recogniseIn(choice: Choice) {
        val lang = choice.lang
        loaded = false
        report()
        // More threads only compete with the translation model and the livestream.
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 2)
        val preciseDir = lang.preciseModel?.takeIf { choice.precise }?.let(store::directory)
        val load = { SpeechEngine(lang, store.directory(lang.speechModel), threads, preciseDir) }
        (if (preciseDir == null) load() else store.preciseGuard.run(load)).use { engine ->
            var proven = preciseDir == null
            // Sentences heard while loading are old by now.
            utterances.clear()
            loaded = true
            report()
            while (running && wanted == choice) {
                val before = generation
                val utterance = utterances.take(200) ?: continue
                val started = System.nanoTime()
                val first = engine.recognize(utterance.samples)
                val worked = System.nanoTime() - started
                val worthRefining = utterance.isFinal && first.text.any(Char::isLetterOrDigit)
                val result = when {
                    !worthRefining || utterances.hasFinals() -> first
                    proven -> engine.refine(utterance.samples, first)
                    else -> store.preciseGuard.run { engine.refine(utterance.samples, first) }.also { proven = true }
                }
                utterances.done(worked)
                val spokenSeconds = utterance.samples.size.toDouble() / SpeechSegmenter.SAMPLE_RATE
                val load = worked / 1e9 / spokenSeconds
                recognitionLoad += (load - recognitionLoad) * 0.3
                val text = result.text.trim()
                if (running && before == generation && text.any(Char::isLetterOrDigit)) {
                    onCaption(Caption(utterance.segment, text, result.lang, utterance.isFinal))
                }
            }
        }
    }

    private fun guardedThread(name: String, body: () -> Unit) = thread(name = name) {
        try {
            body()
        } catch (e: Exception) {
            fail(name, e)
        } catch (e: LinkageError) {
            fail(name, e)
        }
    }

    private fun fail(thread: String, error: Throwable) {
        Log.e("$thread stopped", error)
        failed = true
        report()
        running = false
    }

    @Synchronized
    private fun report() {
        val new = when {
            failed -> WorkerState.FAILED
            !loaded -> WorkerState.LOADING
            silent -> WorkerState.SILENT
            else -> WorkerState.LISTENING
        }
        if (new == reported) return
        reported = new
        if (running) onState(new)
    }

    private companion object {
        const val AUDIO_WINDOWS = 310 // ~10 s
        const val SILENT_WINDOWS = 125 // ~4 s
        const val SLOW_LOAD = 0.1
    }
}
