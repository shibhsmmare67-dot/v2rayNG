package com.livetranslator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionQueueTest {
    private var now = 0L
    private val queue = RecognitionQueue { now }

    private fun put(segment: Long, isFinal: Boolean) = queue.put(Utterance(segment, FloatArray(0), isFinal))

    @Test
    fun finishedSentenceReplacesItsPartial() {
        put(1, isFinal = false)
        put(1, isFinal = true)
        assertTrue(queue.take(1)!!.isFinal)
        assertNull(queue.take(1))
    }

    @Test
    fun finishedSentencesComeFirstAndInOrder() {
        put(1, isFinal = true)
        put(2, isFinal = true)
        put(3, isFinal = false)
        assertEquals(listOf(1L, 2L, 3L), List(3) { queue.take(1)!!.segment })
    }

    @Test
    fun oldestSentenceIsSkippedWhenFarBehind() {
        (1L..5L).forEach { put(it, isFinal = true) }
        assertEquals(listOf(3L, 4L, 5L), List(3) { queue.take(1)!!.segment })
    }

    @Test
    fun restsBrieflyAfterRecognition() {
        assertTrue(queue.isIdle())
        put(1, isFinal = false)
        assertFalse(queue.isIdle())
        queue.take(1)
        now = 100
        assertFalse(queue.isIdle())
        queue.done()
        now = 100 + 299_999_999
        assertFalse(queue.isIdle())
        now = 100 + 300_000_000
        assertTrue(queue.isIdle())
    }
}
