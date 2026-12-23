package com.livetranslator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechSegmenterTest {
    private val out = mutableListOf<Utterance>()
    private var idle = true
    private var slow = false

    /** The first sample of each window is used as its speech probability. */
    private val segmenter = SpeechSegmenter({ it[0] }, { idle }, { slow }, { out += it })

    private val finals get() = out.filter { it.isFinal }
    private val Utterance.windows get() = samples.size / SpeechSegmenter.WINDOW

    private fun feed(probability: Float, count: Int) =
        repeat(count) { segmenter.accept(FloatArray(SpeechSegmenter.WINDOW) { probability }) }

    @Test
    fun silenceProducesNothing() {
        feed(0f, 500)
        assertTrue(out.isEmpty())
    }

    @Test
    fun utteranceGetsPartialsThenOneFinal() {
        feed(0f, 50)
        feed(0.9f, 60)
        feed(0f, 30)
        assertEquals(1, finals.size)
        assertTrue(out.last().isFinal)
        assertTrue(out.size >= 4)
        assertEquals(1, out.map { it.segment }.distinct().size)
    }

    @Test
    fun firstPartialArrivesWithinHalfASecond() {
        feed(0.9f, 15)
        assertFalse(out.isEmpty())
    }

    @Test
    fun noPartialsWhileRecogniserIsBusy() {
        idle = false
        feed(0.9f, 60)
        assertTrue(out.isEmpty())
        idle = true
        feed(0.9f, 1)
        assertEquals(1, out.size)
    }

    @Test
    fun shortBreathOnlyEndsLongSentences() {
        feed(0.9f, 30)
        feed(0f, 12)
        assertTrue(finals.isEmpty())
        feed(0.9f, 60)
        feed(0f, 12)
        assertEquals(1, finals.size)
    }

    @Test
    fun longSpeechIsSplitAtQuietestMomentWithoutLosingAudio() {
        feed(0.9f, 150)
        feed(0.3f, 1)
        feed(0.9f, 39)
        assertEquals(151, finals.single().windows)
        segmenter.flush()
        assertEquals(39, finals.last().windows)
        assertEquals(2, finals.map { it.segment }.distinct().size)
    }

    @Test
    fun sentencesAreShorterOnSlowDevices() {
        slow = true
        feed(0.9f, 130)
        assertEquals(1, finals.size)
    }

    @Test
    fun resetDropsUnfinishedSpeech() {
        feed(0.9f, 9)
        segmenter.reset()
        feed(0f, 30)
        assertTrue(out.isEmpty())
    }
}
