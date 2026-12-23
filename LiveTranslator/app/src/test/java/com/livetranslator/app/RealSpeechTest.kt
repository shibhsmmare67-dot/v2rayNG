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

    private fun finals(lang: SourceLang, wav: String, recordings: AppModel = lang.speechModel): String {
        assumeTrue("SPEECH_TEST_DIR is not set", root != null)
        val models = ModelStore(File(root, "models"))
        val dir = models.directory(lang.speechModel)
        assertTrue("models missing in $dir", models.isReady(lang.speechModel))
        val bytes = File(models.directory(recordings), "test_wavs/$wav").readBytes()
        val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val speech = FloatArray(pcm.remaining()) { pcm.get(it) / 32768f }
        // Silence on both sides, as between sentences in a stream.
        val audio = FloatArray(16_000) + speech + FloatArray(16_000)
        val captions = mutableListOf<Caption>()
        SpeechEngine(lang, dir, 2).use { engine ->
            VoiceDetector(File(root, "silero_vad.onnx")).use { detector ->
                val segmenter = SpeechSegmenter(detector::speechProbability, { true }, { false }) {
                    val result = engine.recognize(it.samples)
                    captions += Caption(it.segment, result.text, result.lang, it.isFinal)
                }
                for (i in 0..audio.size - SpeechSegmenter.WINDOW step SpeechSegmenter.WINDOW) {
                    segmenter.accept(audio.copyOfRange(i, i + SpeechSegmenter.WINDOW))
                }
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

    @Test
    fun preciseModelHearsBetter() {
        assumeTrue("SPEECH_TEST_DIR is not set", root != null)
        val models = ModelStore(File(root, "models"))
        assumeTrue(models.isReady(AppModel.PRECISE))
        for ((lang, expected) in mapOf(SourceLang.KOREAN to "조금만 생각을 하면서", SourceLang.JAPANESE to "弁当", SourceLang.ENGLISH to "chieftain")) {
            val bytes = File(models.directory(AppModel.SENSE_VOICE), "test_wavs/${lang.translateCode}.wav").readBytes()
            val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val speech = FloatArray(pcm.remaining()) { pcm.get(it) / 32768f }
            SpeechEngine(lang, models.directory(lang.speechModel), 2, models.directory(AppModel.PRECISE)).use { engine ->
                val first = engine.recognize(speech)
                val refined = engine.refine(speech, first)
                println("PRECISE ${first.text} → ${refined.text}")
                assertTrue(refined.text, expected in refined.text)
                assertTrue("a runaway answer must be dropped", engine.refine(speech, Recognized("", "ko")).text.length <= 20)
            }
        }
    }

    @Test fun thai() = assertTrue(finals(SourceLang.THAI, "1.wav").contains("ผลการแข่งขัน"))

    @Test fun thaiVideo() = assertTrue(finals(SourceLang.THAI_VIDEO, "1.wav", AppModel.THAI).contains("ผลการแข่งขัน"))

    @Test
    fun preciseThaiModelUnderstandsTheSame() {
        assumeTrue("SPEECH_TEST_DIR is not set", root != null)
        val models = ModelStore(File(root, "models"))
        assumeTrue(models.isReady(AppModel.THAI_PRECISE))
        val bytes = File(models.directory(AppModel.THAI), "test_wavs/1.wav").readBytes()
        val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val speech = FloatArray(pcm.remaining()) { pcm.get(it) / 32768f }
        for (lang in listOf(SourceLang.THAI, SourceLang.THAI_VIDEO)) {
            SpeechEngine(lang, models.directory(lang.speechModel), 2, models.directory(AppModel.THAI_PRECISE)).use { engine ->
                val first = engine.recognize(speech)
                repeat(3) {
                    val started = System.nanoTime()
                    val refined = engine.refine(speech, first)
                    println("PRECISE $lang ${first.text} → ${refined.text} in ${(System.nanoTime() - started) / 1_000_000} ms")
                    assertTrue(refined.text, "ผลการแข่งขัน" in refined.text)
                }
            }
        }
    }

    /** Plays a recording at real speed through both worker threads, as on a phone. */
    @Test
    fun captionsFollowLiveSpeech() {
        assumeTrue("SPEECH_TEST_DIR is not set", root != null)
        val store = ModelStore(File(root, "models"))
        val bytes = File(root, "models/sense_voice/test_wavs/ko.wav").readBytes()
        val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val speech = FloatArray(pcm.remaining()) { pcm.get(it) / 32768f }
        val audio = speech + FloatArray(16_000)
        val captions = java.util.Collections.synchronizedList(mutableListOf<Pair<Double, Caption>>())
        val ready = java.util.concurrent.CountDownLatch(1)
        var start = 0L
        val worker = SpeechWorker(
            store, File(root, "silero_vad.onnx"), SourceLang.KOREAN, precise = store.isReady(AppModel.PRECISE),
            onState = { if (it == WorkerState.LISTENING) ready.countDown() },
            onCaption = { captions += (System.nanoTime() - start) / 1e9 to it },
        )
        worker.use {
            assertTrue(ready.await(60, java.util.concurrent.TimeUnit.SECONDS))
            start = System.nanoTime()
            for (i in 0 until audio.size / SpeechSegmenter.WINDOW) {
                val due = start + (i + 1) * 32_000_000L
                while (System.nanoTime() < due) Thread.sleep(1)
                it.offer(audio.copyOfRange(i * SpeechSegmenter.WINDOW, (i + 1) * SpeechSegmenter.WINDOW))
            }
            Thread.sleep(1500)
        }
        captions.forEach { (at, c) -> println("LIVE %.2fs final=%s %s".format(at, c.isFinal, c.text)) }
        assertTrue("captions too slow", captions.first().first < 2.0)
        assertTrue("too few live updates", captions.count { !it.second.isFinal } >= 4)
        assertTrue(captions.last().second.isFinal)
        assertTrue("words split apart", captions.none { "생각 을" in it.second.text })
    }
}
