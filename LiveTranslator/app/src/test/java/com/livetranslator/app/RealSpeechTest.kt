package com.livetranslator.app

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Runs the app's own recognition code on real recordings. Needs SPEECH_TEST_DIR; see README.md. */
class RealSpeechTest {
    private val root = System.getenv("SPEECH_TEST_DIR")?.let(::File)

    private fun finals(lang: SourceLang, wav: String): String {
        assumeTrue("SPEECH_TEST_DIR is not set", root != null)
        val models = ModelStore(File(root, "models"))
        val dir = models.directory(lang.speechModel)
        assertTrue("models missing in $dir", models.isReady(lang.speechModel))
        val bytes = File(dir, "test_wavs/$wav").readBytes()
        val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val speech = FloatArray(pcm.remaining()) { pcm.get(it) / 32768f }
        // Silence on both sides, as between sentences in a stream.
        val audio = FloatArray(16_000) + speech + FloatArray(16_000)
        val captions = mutableListOf<Caption>()
        SpeechEngine(lang, dir, File(root, "silero_vad.onnx"), 2).use { engine ->
            val pipeline = SpeechPipeline(engine::speechProbability, engine::recognize) { captions += it }
            for (i in 0..audio.size - SpeechPipeline.WINDOW step SpeechPipeline.WINDOW) {
                pipeline.accept(audio.copyOfRange(i, i + SpeechPipeline.WINDOW))
            }
        }
        captions.forEach { println("$lang seg=${it.segment} final=${it.isFinal} ${it.lang}: ${it.text}") }
        assertTrue("no live captions", captions.any { !it.isFinal })
        return captions.filter { it.isFinal }.joinToString(" ") { it.text }
    }

    @Test fun korean() = assertTrue(finals(SourceLang.KOREAN, "ko.wav").contains("조금만 생각을 하면서"))

    @Test fun japanese() = assertTrue(finals(SourceLang.JAPANESE, "ja.wav").contains("弁当"))

    @Test fun english() = assertTrue(finals(SourceLang.ENGLISH, "en.wav").contains("chieftain"))

    @Test fun automatic() = assertTrue(finals(SourceLang.AUTO, "ko.wav").contains("조금만 생각을 하면서"))

    @Test fun thai() = assertTrue(finals(SourceLang.THAI, "1.wav").contains("ผลการแข่งขัน"))
}
