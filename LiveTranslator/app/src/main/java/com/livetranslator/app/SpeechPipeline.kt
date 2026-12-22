package com.livetranslator.app

/** Text recognised for one utterance. [lang] is a language code such as "ko". */
data class Recognized(val text: String, val lang: String)

/** A caption update. Updates with the same [segment] replace each other until [isFinal]. */
data class Caption(val segment: Long, val text: String, val lang: String, val isFinal: Boolean)

/**
 * Cuts a continuous 16 kHz stream into utterances and recognises them.
 *
 * While someone is speaking the utterance so far is re-recognised regularly, so captions appear
 * before the sentence ends. Not thread safe: call it from a single thread.
 */
class SpeechPipeline(
    private val speechProbability: (FloatArray) -> Float,
    private val recognize: (FloatArray) -> Recognized,
    private val onCaption: (Caption) -> Unit,
) {
    private val windows = ArrayList<FloatArray>()
    private val probabilities = ArrayList<Float>()
    private var speaking = false
    private var voicedRun = 0
    private var silentRun = 0
    private var windowsSincePartial = 0
    private var segment = 0L

    /** @param behind true when audio is arriving faster than it is processed; skips partials. */
    fun accept(window: FloatArray, behind: Boolean = false) {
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
        when {
            silentRun >= END_WINDOWS -> finish(windows.size)
            windows.size >= MAX_WINDOWS -> splitLongUtterance()
            windowsSincePartial >= PARTIAL_WINDOWS && !behind -> {
                windowsSincePartial = 0
                emit(windows.size, isFinal = false)
            }
        }
    }

    /** Finishes the utterance in progress, if any. */
    fun flush() {
        if (speaking) finish(windows.size)
        reset()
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

    private fun finish(count: Int) {
        emit(count, isFinal = true)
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
        val result = recognize(samples)
        val text = result.text.trim()
        if (text.any(Char::isLetterOrDigit)) onCaption(Caption(segment, text, result.lang, isFinal))
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW = 512 // 32 ms, the size the voice detector expects

        // Low thresholds keep singing and speech over background music.
        private const val START_THRESHOLD = 0.4f
        private const val END_THRESHOLD = 0.25f
        private const val START_WINDOWS = 3
        private const val END_WINDOWS = 16 // ~0.5 s of silence ends a sentence
        private const val PRE_ROLL_WINDOWS = 12
        private const val PARTIAL_WINDOWS = 25 // ~0.8 s
        private const val MAX_WINDOWS = 280 // ~9 s
        private const val SPLIT_SEARCH_WINDOWS = 80
    }
}
