package com.livetranslator.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversationTest {
    @get:Rule val folder = TemporaryFolder()
    private val conversation = Conversation()
    private val asked = mutableListOf<Pair<List<String>, String>>()
    private var answers: (String) -> String? = { "译文" }

    private fun say(text: String, isFinal: Boolean = true) = conversation.translate(text, isFinal) { turns, guess ->
        asked += turns to guess
        answers(turns.last())
    }

    @Test
    fun onlyFinishedSentencesAreRemembered() {
        say("one", isFinal = false)
        say("one two")
        say("three")
        assertEquals(1, asked[1].first.size)
        assertEquals("译文", asked[1].second)
        assertEquals(3, asked[2].first.size)
        assertEquals("three", asked[2].first.last())
        assertEquals("a new sentence has nothing to do with the last one", "", asked[2].second)
    }

    @Test
    fun unchangedSentenceIsNotTranslatedAgain() {
        say("one two", isFinal = false)
        assertEquals("译文", say("one two"))
        assertEquals(1, asked.size)
    }

    @Test
    fun conversationStaysShortAndKeepsItsInstruction() {
        repeat(40) { say("sentence $it") }
        assertTrue(asked.maxOf { it.first.size } <= 17)
        assertTrue(asked.all { "翻译为简体中文" in it.first.first() })
    }

    @Test
    fun untranslatedAnswerIsRetriedWithoutEarlierSentences() {
        say("안녕하세요")
        answers = { if ("翻译为简体中文" in it) "好" else "네" }
        assertEquals("好", say("네"))
        answers = { "네" }
        assertNull(say("그래요"))
    }

    @Test
    fun livestreamWordsAreExplainedOnlyWhenUsed() {
        say("Chat, look at this")
        assertTrue("chat 翻译成 大家" in asked.last().first.last())
        say("We visited a chateau")
        assertFalse("翻译成" in asked.last().first.last())
    }

    @Test
    fun endlessSentencesAreCut() {
        say("あ".repeat(5000))
        assertEquals(400, asked.last().first.last().count { it == 'あ' })
    }

    @Test
    fun slowCoresAreLeftOut() {
        val count = Runtime.getRuntime().availableProcessors()
        repeat(count) {
            File(folder.root, "cpu$it/cpufreq").mkdirs()
            File(folder.root, "cpu$it/cpufreq/cpuinfo_max_freq").writeText(if (it == 0) "2016000\n" else "2803200\n")
        }
        assertEquals((1 until count).toList(), Cores.fast(folder.root))
        assertEquals(emptyList<Int>(), Cores.fast(File(folder.root, "missing")))
        assertEquals(3, Cores.threads(5))
    }
}
