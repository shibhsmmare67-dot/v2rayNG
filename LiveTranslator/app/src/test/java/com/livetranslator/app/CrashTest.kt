package com.livetranslator.app

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun onlyTheRoutineOfTheLayersChanges() {
        fun layer(level: Int) = "..accuracy_level".toByteArray() + byteArrayOf(0x18, level.toByte()) + "bits".toByteArray()
        val model = layer(4) + layer(0) + layer(4)
        assertEquals(2, CohereFiles.slowDown(model))
        assertArrayEquals(layer(1) + layer(0) + layer(1), model)
    }

    /** On a computer the original works too, so this only shows that every layer is found. */
    @Test
    fun everyLayerOfTheRealDecoderIsChanged() {
        val root = System.getenv("SPEECH_TEST_DIR")?.let(::File)
        assumeTrue("SPEECH_TEST_DIR is not set", root != null)
        val dir = ModelStore(File(root, "models")).directory(AppModel.PRECISE)
        assumeTrue(File(dir, "decoder.onnx").exists())
        val bytes = File(dir, "decoder.onnx").readBytes()
        assertEquals(16, CohereFiles.slowDown(bytes))
        assertArrayEquals(bytes, CohereFiles.decoder(dir).readBytes())
    }

    @Test
    fun crashesAreRememberedButErrorsAreNot() {
        val file = File(folder.root, "trying")
        val guard = CrashGuard(file)
        assertEquals(5, guard.run { assertTrue(guard.crashed); 5 })
        assertFalse(guard.crashed)
        assertThrows(IOException::class.java) { guard.run { throw IOException() } }
        assertFalse(guard.crashed)
        file.createNewFile() // As left behind by an app that was closed in the middle.
        assertTrue(CrashGuard(file).crashed)
        guard.reset()
        assertFalse(guard.crashed)
    }
}
