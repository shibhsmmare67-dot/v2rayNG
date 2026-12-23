package com.livetranslator.app

import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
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
    preciseDir: File? = null,
) : AutoCloseable {
    private val recognizer = OfflineRecognizer(null, OfflineRecognizerConfig(modelConfig = modelConfig(modelDir, threads)))
    private val cohere = preciseDir?.takeIf { lang.preciseModel == AppModel.PRECISE }?.let {
        OfflineRecognizer(null, OfflineRecognizerConfig(modelConfig = preciseConfig(it, threads)))
    }

    private val visai = preciseDir?.takeIf { lang.preciseModel == AppModel.THAI_PRECISE }?.let { RawSpeechModel(it, threads) }

    fun recognize(samples: FloatArray): Recognized {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(if (lang.senseVoiceCode == null) samples else withFaintNoise(samples), SpeechSegmenter.SAMPLE_RATE)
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

    /** Listens again with the more accurate model, if there is one. [first] is what [recognize] understood. */
    fun refine(samples: FloatArray, first: Recognized): Recognized {
        val text = visai?.recognize(samples) ?: cohere?.let { listen(it, samples) } ?: return first
        // Such models can get caught in a loop, which the first one never does.
        val plausible = text.any(Char::isLetterOrDigit) && text.length <= 2 * first.text.length + MAX_EXTRA
        return if (plausible) first.copy(text = text) else first
    }

    private fun listen(recognizer: OfflineRecognizer, samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, SpeechSegmenter.SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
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
        cohere?.release()
        visai?.close()
    }

    private fun preciseConfig(dir: File, threads: Int) = OfflineModelConfig(
        cohereTranscribe = OfflineCohereTranscribeModelConfig(
            encoder = File(dir, "encoder.onnx").path,
            decoder = File(dir, "decoder.onnx").path,
            language = lang.translateCode.orEmpty(),
            usePunct = true,
            // Also leaves out "um" and repeated words, which only confuse the translation.
            useItn = true,
        ),
        tokens = File(dir, "tokens.txt").path,
        numThreads = threads,
    )

    private fun modelConfig(dir: File, threads: Int): OfflineModelConfig {
        fun path(name: String) = File(dir, name).path
        if (lang.speechModel == AppModel.THAI_VIDEO) {
            NemoFiles.writeTokens(File(dir, "tokenizer.model"), File(dir, "tokens.txt"))
            return OfflineModelConfig(
                nemo = OfflineNemoEncDecCtcModelConfig(model = path("ctc.onnx")),
                tokens = path("tokens.txt"),
                numThreads = threads,
            )
        }
        return if (lang.senseVoiceCode == null) {
            fun part(name: String) = path(lang.speechModel.files.single { it.name.startsWith(name) }.name)
            OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(encoder = part("encoder"), decoder = part("decoder"), joiner = part("joiner")),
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
        const val MAX_EXTRA = 20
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
