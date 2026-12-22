package com.livetranslator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechPipelineTest {
    private val captions = mutableListOf<Caption>()
    private val lengths = mutableListOf<Int>()

    /** The first sample of each window is used as its speech probability. */
    private val pipeline = SpeechPipeline(
        speechProbability = { it[0] },
        recognize = {
            lengths += it.size / SpeechPipeline.WINDOW
            Recognized("text", "ko")
        },
        onCaption = { captions += it },
    )

    private fun feed(probability: Float, count: Int, behind: Boolean = false) =
        repeat(count) { pipeline.accept(FloatArray(SpeechPipeline.WINDOW) { probability }, behind) }

    @Test
    fun silenceProducesNothing() {
        feed(0f, 500)
        assertTrue(captions.isEmpty())
        assertTrue(lengths.isEmpty())
    }

    @Test
    fun utteranceGetsPartialsThenOneFinal() {
        feed(0f, 50)
        feed(0.9f, 60)
        feed(0f, 30)
        assertEquals(1, captions.count { it.isFinal })
        assertTrue(captions.last().isFinal)
        assertTrue(captions.count { !it.isFinal } >= 2)
        assertEquals(1, captions.map { it.segment }.distinct().size)
    }

    @Test
    fun separateSentencesGetSeparateSegments() {
        repeat(2) {
            feed(0.9f, 40)
            feed(0f, 30)
        }
        assertEquals(2, captions.filter { it.isFinal }.map { it.segment }.distinct().size)
    }

    @Test
    fun partialsAreSkippedWhenBehind() {
        feed(0.9f, 60, behind = true)
        feed(0f, 30, behind = true)
        assertEquals(1, captions.size)
        assertTrue(captions.single().isFinal)
    }

    @Test
    fun longSpeechIsSplitAtQuietestMomentWithoutLosingAudio() {
        feed(0.9f, 230)
        feed(0.3f, 1)
        feed(0.9f, 49)
        assertEquals(231, lengths.last())
        assertTrue(captions.last().isFinal)
        pipeline.flush()
        assertEquals(49, lengths.last())
        assertEquals(2, captions.filter { it.isFinal }.map { it.segment }.distinct().size)
    }

    @Test
    fun textWithoutLettersIsIgnored() {
        val seen = mutableListOf<Caption>()
        val noisy = SpeechPipeline({ it[0] }, { Recognized(" 。", "ja") }, { seen += it })
        repeat(40) { noisy.accept(FloatArray(SpeechPipeline.WINDOW) { 0.9f }) }
        noisy.flush()
        assertTrue(seen.isEmpty())
    }

    @Test
    fun resetDropsUnfinishedSpeech() {
        feed(0.9f, 10)
        pipeline.reset()
        feed(0f, 30)
        assertFalse(captions.any { it.isFinal })
    }
}
