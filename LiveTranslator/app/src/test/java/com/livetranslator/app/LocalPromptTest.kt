package com.livetranslator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPromptTest {
    @Test
    fun onlyTheLastTwoSentencesAreContext() {
        val prompt = LocalPrompt.of("four", listOf("one", "two", "three").map { Exchange(it, "") })
        assertTrue(prompt.startsWith("【背景信息】\ntwo\nthree\n\n"))
        assertTrue(prompt.endsWith("【待翻译文本】\nfour"))
        assertFalse("one" in prompt)
    }

    @Test
    fun livestreamWordsAreExplainedOnlyWhenUsed() {
        assertTrue("chat 翻译成 大家" in LocalPrompt.of("Chat, look at this", emptyList()))
        assertFalse("翻译成" in LocalPrompt.of("We visited a chateau", emptyList()))
        assertTrue("スパチャ 翻译成 打赏" in LocalPrompt.of("あ、スパチャありがとう", emptyList()))
    }

    @Test
    fun endlessSentencesAreCut() = assertEquals(400, LocalPrompt.of("あ".repeat(5000), emptyList()).count { it == 'あ' })
}
