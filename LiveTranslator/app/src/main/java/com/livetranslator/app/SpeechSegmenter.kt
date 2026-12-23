package com.livetranslator.app

/** Text recognised for one utterance. [lang] is a language code such as "ko". */
data class Recognized(val text: String, val lang: String)

/** A caption update. Updates with the same [segment] replace each other until [isFinal]. */
data class Caption(val segment: Long, val text: String, val lang: String, val isFinal: Boolean)

/** Audio to recognise: a sentence so far, or a whole one when [isFinal]. */
class Utterance(val segment: Long, val samples: FloatArray, val isFinal: Boolean)

/**
 * Cuts a continuous 16 kHz stream into short utterances. Cheap enough to always keep up with
 * live audio; recognition happens elsewhere. Not thread safe.
 *
 * @param wantsPartial asked before copying a sentence that is still being spoken.
 * @param slowDevice asked while someone speaks; shorter sentences keep slow phones closer to live.
 */
class SpeechSegmenter(
    private val speechProbability: (FloatArray) -> Float,
    private val wantsPartial: () -> Boolean,
    private val slowDevice: () -> Boolean,
    private val onUtterance: (Utterance) -> Unit,
) {
    private val windows = ArrayList<FloatArray>()
    private val probabilities = ArrayList<Float>()
    private var speaking = false
    private var voicedRun = 0
    private var silentRun = 0
    private var windowsSincePartial = 0
    private var segment = 0L

    fun accept(window: FloatArray) {
        require(window.size == WINDOW) { "Expected $WINDOW samples, got ${window.size}" }
        val p = speechProbability(window)
        windows += window
        probabilities += p

        if (!speaking) {
            voicedRun = if (p >= START_THRESHOLD) voicedRun + 1 else 0
            if (voicedRun < START_WINDOWS) {
                if (windows.size > PRE_ROLL_WINDOWS) {
                    windows.removeAt(0)
                    probabilities.removeAt(0)
                }
                return
            }
            speaking = true
            silentRun = 0
            windowsSincePartial = 0
            segment++
        }

        silentRun = if (p < END_THRESHOLD) silentRun + 1 else 0
        windowsSincePartial++
        // Once there is enough text to translate, even a short breath ends the sentence.
        val pause = if (windows.size >= LONG_ENOUGH_WINDOWS) SHORT_PAUSE_WINDOWS else PAUSE_WINDOWS
        when {
            silentRun >= pause -> finish()
            windows.size >= (if (slowDevice()) SLOW_MAX_WINDOWS else MAX_WINDOWS) -> splitLongUtterance()
            windowsSincePartial >= PARTIAL_WINDOWS && wantsPartial() -> {
                windowsSincePartial = 0
                emit(windows.size, isFinal = false)
            }
        }
    }

    /** Finishes the utterance in progress, if any. */
    fun flush() {
        if (speaking) finish() else reset()
    }

    /** Discards buffered audio. */
    fun reset() {
        windows.clear()
        probabilities.clear()
        speaking = false
        voicedRun = 0
        silentRun = 0
        windowsSincePartial = 0
    }

    private fun finish() {
        emit(windows.size, isFinal = true)
        reset()
    }

    /** Cuts at the quietest recent moment and keeps the rest as the start of the next utterance. */
    private fun splitLongUtterance() {
        val from = windows.size - SPLIT_SEARCH_WINDOWS
        val cut = (from until windows.size).minBy { probabilities[it] } + 1
        emit(cut, isFinal = true)
        windows.subList(0, cut).clear()
        probabilities.subList(0, cut).clear()
        segment++
        windowsSincePartial = 0
    }

    private fun emit(count: Int, isFinal: Boolean) {
        val samples = FloatArray(count * WINDOW)
        for (i in 0 until count) windows[i].copyInto(samples, i * WINDOW)
        onUtterance(Utterance(segment, samples, isFinal))
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW = 512 // 32 ms, the size the voice detector expects

        // Low thresholds keep singing and speech over background music.
        private const val START_THRESHOLD = 0.4f
        private const val END_THRESHOLD = 0.25f
        private const val START_WINDOWS = 3
        private const val PRE_ROLL_WINDOWS = 12
        private const val PARTIAL_WINDOWS = 10 // ~0.3 s
        private const val PAUSE_WINDOWS = 14 // ~0.45 s
        private const val SHORT_PAUSE_WINDOWS = 11 // ~0.35 s
        private const val LONG_ENOUGH_WINDOWS = 80 // ~2.5 s
        private const val MAX_WINDOWS = 190 // ~6 s
        private const val SLOW_MAX_WINDOWS = 125 // ~4 s
        private const val SPLIT_SEARCH_WINDOWS = 45
    }
}
