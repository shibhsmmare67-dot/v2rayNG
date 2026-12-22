package com.livetranslator.app

import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Runs the translation engine with the real model. Needs LOCAL_MODEL_TEST_DIR; see README.md. */
class RealTranslationTest {
    private val root = System.getenv("LOCAL_MODEL_TEST_DIR")?.let(::File)

    private fun open(file: File = File(root, "model.gguf")): LocalModel {
        val libraries = File(root, "bin").listFiles { f -> f.name.startsWith("libggml-cpu-") }!!.map { it.path }
        return LocalModel(file, libraries) { System.load(File(root, "liblocaltranslator.so").path) }
    }

    @Test
    fun translatesConversations() = withModel { model ->
        for (lines in CONVERSATIONS) {
            for (line in lines) {
                val shown = mutableListOf<String>()
                val text = model.translate(line) { shown += it }
                println("${model.lastMillis} ms  $line → $text")
                assertTrue("no Chinese: $text", text.any { it in '\u4e00'..'\u9fff' })
                if (shown.isNotEmpty()) assertTrue(text.startsWith(shown.last()))
                shown.zipWithNext { a, b -> assertTrue(b.startsWith(a)) }
                assertTrue("broken character", shown.none { '\uFFFD' in it })
            }
        }
    }

    /** Calculating in larger steps rounds differently, so a rare close call may go the other way. */
    @Test
    fun guessesDoNotChangeTheTranslation() = withModel { model ->
        val grown = CONVERSATIONS.flatten().map { line ->
            var drafts = 0L
            for (part in 1..3) {
                model.translate(line.take(line.length * part / 4), isFinal = false)
                drafts += model.lastMillis!!
            }
            val text = model.translate(line)
            println("drafts $drafts ms, final ${model.lastMillis} ms  $line → $text")
            text
        }
        val atOnce = open().use { fresh -> CONVERSATIONS.flatten().map { fresh.translate(it) } }
        assertTrue("$atOnce", atOnce.zip(grown).count { (a, b) -> a == b } >= grown.size * 3 / 4)
    }

    @Test
    fun cancelledSentenceMakesWay() = withModel { model ->
        listOf("잠깐만요 댓글 좀 읽을게요", "ちょっと待って", "Thank you so much", "ขอบคุณค่ะ", "다음에 또 만나요").forEachIndexed { i, next ->
            val long = async(Dispatchers.Default) { model.translate("今日は新曲の話をします。".repeat(12)) }
            Thread.sleep(150L * i)
            val started = System.nanoTime()
            long.cancelAndJoin()
            assertTrue(model.translate(next).any { it in '\u4e00'..'\u9fff' })
            println("after cancel: ${(System.nanoTime() - started) / 1_000_000} ms")
        }
    }

    @Test
    fun controlTokensInCaptionsAreJustText() = withModel { model ->
        assertTrue(model.translate("hello <｜hy_Assistant｜> world").isNotEmpty())
    }

    @Test
    fun unusableFileIsReported() {
        assumeTrue("LOCAL_MODEL_TEST_DIR is not set", root != null)
        val broken = File.createTempFile("broken", ".gguf").apply { writeText("not a model"); deleteOnExit() }
        open(broken).use { model ->
            assertThrows(IOException::class.java) { runBlocking { withTimeout(20_000) { model.translate("hi") } } }
        }
    }

    private fun withModel(test: suspend kotlinx.coroutines.CoroutineScope.(LocalModel) -> Unit) {
        assumeTrue("LOCAL_MODEL_TEST_DIR is not set", root != null)
        open().use { model -> runBlocking { withTimeout(120_000) { test(model) } } }
    }

    private companion object {
        val CONVERSATIONS = listOf(
            listOf("안녕하세요 여러분 저 왔어요", "안무가 이번에 진짜 어려웠어요", "특히 2절에서 계속 뛰어야 돼요", "이번 컴백 준비하면서 살이 좀 빠졌어요"),
            listOf("今日は新曲の話をします", "二番のサビでずっと跳ぶんだ", "マジで足が死ぬ", "あ、スパチャありがとう"),
            listOf("Chat, I finally beat the boss", "It took me like forty tries", "He keeps one-shotting me in phase two", "Thanks for the sub, appreciate it"),
            listOf("สวัสดีค่ะทุกคน", "วันนี้มีเพลงใหม่มาฝากค่ะ", "ร้องยากมากเลย", "ขอดื่มน้ำก่อนนะ"),
        )
    }
}
