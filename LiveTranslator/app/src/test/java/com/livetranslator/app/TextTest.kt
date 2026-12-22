package com.livetranslator.app

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TextTest {
    @Test
    fun endpointAcceptsBaseOrFullAddress() {
        val full = "https://api.example.com/v1/chat/completions"
        assertEquals(full, CloudTranslator.endpoint("https://api.example.com/v1/"))
        assertEquals(full, CloudTranslator.endpoint(full))
    }

    @Test
    fun parsesReplyAndRejectsAnythingElse() {
        assertEquals("你好", CloudTranslator.parse("""{"choices":[{"message":{"content":" 你好\n"}}]}"""))
        assertThrows(IOException::class.java) { CloudTranslator.parse("""{"error":"quota"}""") }
        assertThrows(IOException::class.java) { CloudTranslator.parse("<html>") }
    }

    @Test
    fun exportContainsBothLanguages() {
        val text = Exporter.toText(listOf(CaptionRecord(0, "안녕", "你好"), CaptionRecord(1000, "네", "是")))
        assertTrue(text.contains("안녕\n你好\n\n["))
        assertTrue(text.endsWith("네\n是\n"))
    }

    @Test
    fun languageButtonVisitsEveryLanguage() {
        val visited = generateSequence(SourceLang.AUTO, SourceLang::next).take(SourceLang.entries.size).toSet()
        assertEquals(SourceLang.entries.toSet(), visited)
    }
}
