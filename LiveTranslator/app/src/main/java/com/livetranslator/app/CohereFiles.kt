package com.livetranslator.app

import java.io.File
import java.io.IOException

/**
 * Works around a defect of ONNX Runtime 1.28.2 on ARM. The decoder keeps the scales of its compressed layers outside
 * the branch that uses them. The fast integer routines then get no scales: on newer processors they crash the app,
 * on older ones they produce nonsense. Asking for the plain routines avoids both.
 *
 * Remove this once a newer sherpa-onnx reads the original decoder on an ARM phone.
 */
object CohereFiles {
    /** Name of the attribute, followed by the field number of its value and the value 4, "use integers". */
    private val FAST = "accuracy_level".toByteArray() + byteArrayOf(0x18, 4)

    /** "Use floating point numbers". */
    private const val PLAIN: Byte = 1

    /** Returns a usable copy of the decoder in [dir]. It must stay there, next to its weights. */
    fun decoder(dir: File): File {
        val bytes = File(dir, "decoder.onnx").readBytes()
        slowDown(bytes)
        val usable = File(dir, "decoder.arm.onnx")
        val temp = File(dir, "decoder.arm.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(usable)) throw IOException("Cannot save decoder")
        return usable
    }

    /** Changes every layer in [model] and returns how many there were. */
    fun slowDown(model: ByteArray): Int {
        var count = 0
        for (start in 0..model.size - FAST.size) {
            if (FAST.indices.all { model[start + it] == FAST[it] }) {
                model[start + FAST.lastIndex] = PLAIN
                count++
            }
        }
        return count
    }
}
