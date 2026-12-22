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

/** Loads the on-device speech models for one language. Create, use and close on one thread. */
class SpeechEngine(
    private val lang: SourceLang,
    modelDir: File,
    vadModel: File,
    threads: Int,
) : AutoCloseable {
    private val recognizer = OfflineRecognizer(null, OfflineRecognizerConfig(modelConfig = modelConfig(modelDir, threads)))
    private val vad = Vad(
        null,
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(model = vadModel.path, windowSize = SpeechPipeline.WINDOW),
            sampleRate = SpeechPipeline.SAMPLE_RATE,
            numThreads = 1,
        ),
    )

    fun speechProbability(window: FloatArray): Float = vad.compute(window)

    fun recognize(samples: FloatArray): Recognized {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(if (lang == SourceLang.THAI) samples else withFaintNoise(samples), SpeechPipeline.SAMPLE_RATE)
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
     * SenseVoice splits Korean words apart ("생각 을") when the audio around speech is too clean,
     * which ruins the translation. Inaudible noise prevents that.
     */
    private fun withFaintNoise(samples: FloatArray): FloatArray {
        val random = Random(0)
        return FloatArray(samples.size) { samples[it] + (random.nextFloat() - 0.5f) * NOISE_WIDTH }
    }

    override fun close() {
        recognizer.release()
        vad.release()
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
        const val NOISE_WIDTH = 0.0016f
    }
}
