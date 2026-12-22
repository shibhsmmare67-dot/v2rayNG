package com.livetranslator.app

import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

enum class WorkerState { LOADING, LISTENING, SILENT, FAILED }

/** Runs speech recognition on its own thread. Callbacks arrive on that thread. */
class SpeechWorker(
    private val store: ModelStore,
    private val vadModel: File,
    lang: SourceLang,
    private val onState: (WorkerState) -> Unit,
    private val onCaption: (Caption) -> Unit,
) : AutoCloseable {
    @Volatile private var running = true
    @Volatile private var wanted = lang
    @Volatile private var discard = false
    private val queue = ArrayBlockingQueue<FloatArray>(QUEUE_WINDOWS)
    private var state: WorkerState? = null

    init {
        thread(name = "speech-worker") {
            try {
                while (running) recogniseWhileLanguageIsWanted(wanted)
            } catch (e: Exception) {
                Log.e("Speech recognition stopped", e)
                report(WorkerState.FAILED)
            } catch (e: UnsatisfiedLinkError) {
                Log.e("Speech library is unavailable on this device", e)
                report(WorkerState.FAILED)
            }
        }
    }

    fun setLanguage(lang: SourceLang) {
        wanted = lang
    }

    /** Drops audio that has not been recognised yet. */
    fun discardPending() {
        discard = true
    }

    /**
     * Never blocks. When the device cannot keep up, the whole backlog is dropped at once: dropping
     * single windows would leave only fragments that cannot be recognised.
     */
    fun offer(window: FloatArray) {
        if (!queue.offer(window)) {
            queue.clear()
            queue.offer(window)
        }
    }

    override fun close() {
        running = false
    }

    private fun recogniseWhileLanguageIsWanted(lang: SourceLang) {
        report(WorkerState.LOADING)
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
        SpeechEngine(lang, store.directory(lang.speechModel), vadModel, threads).use { engine ->
            queue.clear()
            val pipeline = SpeechPipeline(engine::speechProbability, engine::recognize) {
                if (running && !discard) onCaption(it)
            }
            var silentWindows = 0
            report(WorkerState.LISTENING)
            while (running && wanted == lang) {
                if (discard) {
                    queue.clear()
                    pipeline.reset()
                    silentWindows = 0
                    discard = false
                }
                val window = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                // Apps that forbid capture deliver exact zeros rather than quiet noise.
                silentWindows = if (window.all { it == 0f }) silentWindows + 1 else 0
                report(if (silentWindows >= SILENT_WINDOWS) WorkerState.SILENT else WorkerState.LISTENING)
                pipeline.accept(window, behind = queue.size > BEHIND_WINDOWS)
            }
        }
    }

    private fun report(new: WorkerState) {
        if (new == state) return
        state = new
        if (running) onState(new)
    }

    private companion object {
        const val QUEUE_WINDOWS = 940 // ~30 s
        const val BEHIND_WINDOWS = 30 // ~1 s
        const val SILENT_WINDOWS = 125 // ~4 s
    }
}
