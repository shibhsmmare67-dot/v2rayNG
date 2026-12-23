package com.livetranslator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranscriptTest {
    private val transcript = Transcript(limit = 3)

    private fun shown() = transcript.lines.map { it.translation }

    @Test
    fun keepsEarlierSentencesWithTheirTranslations() {
        for (i in 1L..2L) transcript.translate(i, transcript.hear(i, "s$i", true)!!, "t$i")
        assertEquals(listOf("t1", "t2"), shown())
        assertEquals(listOf(Exchange("s1", "t1")), transcript.before(2, 4))
    }

    @Test
    fun lateDraftNeverReplacesTheFinalTranslation() {
        val draft = transcript.hear(1, "half", false)!!
        val final = transcript.hear(1, "whole", true)!!
        transcript.translate(1, final, "final")
        transcript.translate(1, draft, "draft")
        transcript.progress(1, draft, "a very long draft")
        assertEquals(listOf("final"), shown())
    }

    @Test
    fun growingTranslationDoesNotShrinkWhatIsShown() {
        transcript.translate(1, transcript.hear(1, "a", false)!!, "你好大家")
        val next = transcript.hear(1, "a b", true)!!
        transcript.progress(1, next, "你")
        assertEquals(listOf("你好大家"), shown())
        transcript.progress(1, next, "你好大家，欢迎")
        assertEquals(listOf("你好大家，欢迎"), shown())
        transcript.translate(1, next, "欢迎")
        assertEquals(listOf("欢迎"), shown())
    }

    @Test
    fun ignoresOutdatedSpeechAndDropsTheOldestLines() {
        for (i in 1L..5L) transcript.hear(i, "s$i", true)
        assertEquals(listOf("s3", "s4", "s5"), transcript.lines.map { it.original })
        assertNull(transcript.hear(1, "old", false))
        assertNull(transcript.hear(5, "after its end", false))
        transcript.translate(1, 1, "gone")
        assertEquals(3, transcript.lines.size)
    }
}
