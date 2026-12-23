package com.livetranslator.app

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** Small additions that sherpa-onnx needs to read models as their makers publish them. */
object NemoFiles {
    /** Appended to an ONNX file, this becomes part of it: such files are lists of fields in any order. */
    fun metadata(values: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((key, value) in values) {
            val entry = ByteArrayOutputStream()
            entry.field(1, key.toByteArray())
            entry.field(2, value.toByteArray())
            out.field(METADATA_FIELD, entry.toByteArray())
        }
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.field(number: Int, content: ByteArray) {
        write(number shl 3 or LENGTH_DELIMITED)
        var size = content.size
        while (size > 0x7F) {
            write(size and 0x7F or 0x80)
            size = size ushr 7
        }
        write(size)
        write(content, 0, content.size)
    }

    /** Lists the tokens of a SentencePiece [model] in the way sherpa-onnx wants them. */
    fun writeTokens(model: File, tokens: File) {
        val pieces = pieces(model.readBytes())
        tokens.writeText(pieces.withIndex().joinToString("") { (i, piece) -> "$piece $i\n" } + "<blk> ${pieces.size}\n")
    }

    private fun pieces(bytes: ByteArray): List<String> {
        val pieces = mutableListOf<String>()
        Fields(bytes, 0, bytes.size).forEach { number, from, to ->
            if (number == 1) Fields(bytes, from, to).forEach { inner, start, end ->
                if (inner == 1) pieces += String(bytes, start, end - start)
            }
        }
        if (pieces.isEmpty()) throw IOException("Not a SentencePiece model")
        return pieces
    }

    /** Reads the length-delimited fields of a protocol buffer and skips the others. */
    private class Fields(private val bytes: ByteArray, private var at: Int, private val end: Int) {
        inline fun forEach(action: (number: Int, from: Int, to: Int) -> Unit) {
            while (at < end) {
                val tag = number()
                when (tag and 7) {
                    0 -> number()
                    1 -> at += 8
                    LENGTH_DELIMITED -> {
                        val size = number()
                        action(tag ushr 3, at, at + size)
                        at += size
                    }
                    5 -> at += 4
                    else -> throw IOException("Unknown field type")
                }
            }
        }

        private fun number(): Int {
            var value = 0
            var shift = 0
            while (true) {
                val byte = bytes[at++].toInt()
                value = value or (byte and 0x7F shl shift)
                if (byte >= 0) return value
                shift += 7
            }
        }
    }

    private const val METADATA_FIELD = 14
    private const val LENGTH_DELIMITED = 2
}
