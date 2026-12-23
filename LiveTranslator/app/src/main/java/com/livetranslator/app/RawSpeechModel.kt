package com.livetranslator.app

import java.io.File
import org.json.JSONObject

/**
 * A speech model that turns sound directly into tokens, such as VISAI OpenSpeech. Use on one thread.
 * @param directory contains the model and "vocab.json", which lists its tokens
 */
class RawSpeechModel(directory: File, threads: Int) : AutoCloseable {
    private val pieces: List<String>
    private val firstText: Int
    private var handle = 0L

    init {
        val vocabulary = JSONObject(File(directory, "vocab.json").readText())
        val list = vocabulary.getJSONArray("pieces")
        pieces = List(list.length()) { list.getString(it) }
        firstText = vocabulary.getInt("text0")
        handle = open(File(directory, "encoder_ctc_q4.onnx").path.toByteArray(), threads)
    }

    fun recognize(samples: FloatArray): String = text(run(handle, samples), pieces, firstText)

    override fun close() {
        if (handle != 0L) close(handle)
        handle = 0
    }

    private external fun open(path: ByteArray, threads: Int): Long
    private external fun run(handle: Long, samples: FloatArray): LongArray
    private external fun close(handle: Long)

    companion object {
        init {
            // Brings the runtime that this library looks for.
            System.loadLibrary("sherpa-onnx-jni")
            System.loadLibrary("rawspeech")
        }
    }
}

/** A token that is repeated without a gap was heard once. Tokens before [firstText] are no text. */
fun text(tokens: LongArray, pieces: List<String>, firstText: Int): String = buildString {
    var previous = -1L
    for (token in tokens) {
        if (token != previous && token >= firstText) append(pieces[token.toInt()])
        previous = token
    }
}.replace('\u2581', ' ').trim()
