package com.livetranslator.app

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import kotlin.random.Random

/** The on-device speech recogniser for one language. Create, use and close on one thread. */
class SpeechEngine(
    private val lang: SourceLang,
    modelDir: File,
    threads: Int,
) : AutoCloseable {
    private val recognizer = OfflineRecognizer(null, OfflineRecognizerConfig(modelConfig = modelConfig(modelDir, threads)))
    fun recognize(samples: FloatArray): Recognized {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(if (lang == SourceLang.THAI) samples else withFaintNoise(samples), SpeechSegmenter.SAMPLE_RATE)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            // SenseVoice reports the language as "<|ko|>".
            val detected = result.lang.filter(Char::isLetter)
            val code = lang.translateCode ?: detected
            // The recogniser sometimes separates Japanese words with spaces.
            val text = if (code == "ja") result.text.filterNot(Char::isWhitespace) else result.text
            return Recognized(text, code)
        } finally {
            stream.release()
        }
    }

    /**
     * SenseVoice splits Korean words apart ("생각 을") when the audio around speech is too clean or
     * stops abruptly, which ruins the translation. Inaudible noise, also after the end, prevents that.
     */
    private fun withFaintNoise(samples: FloatArray): FloatArray {
        val random = Random(0)
        return FloatArray(samples.size + TAIL_SAMPLES) {
            samples.getOrElse(it) { 0f } + (random.nextFloat() - 0.5f) * NOISE_WIDTH
        }
    }

    override fun close() {
        recognizer.release()
    }

    private fun modelConfig(dir: File, threads: Int): OfflineModelConfig {
        fun path(name: String) = File(dir, name).path
        return if (lang.speechModel == SpeechModel.THAI) {
            OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = path("encoder-epoch-12-avg-5.int8.onnx"),
                    decoder = path("decoder-epoch-12-avg-5.int8.onnx"),
                    joiner = path("joiner-epoch-12-avg-5.int8.onnx"),
                ),
                tokens = path("tokens.txt"),
                modelType = "transducer",
                numThreads = threads,
            )
        } else {
            OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = path("model.int8.onnx"),
                    language = lang.senseVoiceCode.orEmpty(),
                    useInverseTextNormalization = true,
                ),
                tokens = path("tokens.txt"),
                numThreads = threads,
            )
        }
    }

    private companion object {
        const val NOISE_WIDTH = 0.01f
        const val TAIL_SAMPLES = SpeechSegmenter.SAMPLE_RATE / 5
    }
}

/** Tells speech from silence and music. Create, use and close on one thread. */
class VoiceDetector(model: File) : AutoCloseable {
    private val vad = Vad(
        null,
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(model = model.path, windowSize = SpeechSegmenter.WINDOW),
            sampleRate = SpeechSegmenter.SAMPLE_RATE,
            numThreads = 1,
        ),
    )

    fun speechProbability(window: FloatArray): Float = vad.compute(window)

    override fun close() = vad.release()
}
