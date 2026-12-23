package com.livetranslator.app

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NemoFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun metadataIsAFieldOfTheOnnxFormat() {
        assertArrayEquals(
            byteArrayOf(0x72, 7, 0x0A, 1, 'k'.code.toByte(), 0x12, 2, 'v'.code.toByte(), 'w'.code.toByte()),
            NemoFiles.metadata(mapOf("k" to "vw")),
        )
        assertEquals(0, NemoFiles.metadata(emptyMap()).size)
    }

    @Test
    fun longValuesGetALongLength() {
        val bytes = NemoFiles.metadata(mapOf("k" to "x".repeat(200)))
        assertArrayEquals(byteArrayOf(0x72, 0xCE.toByte(), 1, 0x0A, 1, 'k'.code.toByte(), 0x12, 0xC8.toByte(), 1), bytes.copyOf(9))
    }

    @Test
    fun tokensAreListedInOrder() {
        // Two pieces with a score and a type, followed by a field that has to be skipped.
        fun piece(text: String): ByteArray {
            val name = text.toByteArray()
            val inner = byteArrayOf(0x0A, name.size.toByte()) + name + byteArrayOf(0x15, 0, 0, 0, 0, 0x18, 2)
            return byteArrayOf(0x0A, inner.size.toByte()) + inner
        }
        val model = folder.newFile().apply { writeBytes(piece("<unk>") + piece("ก") + byteArrayOf(0x12, 1, 9)) }
        val tokens = File(folder.root, "tokens.txt")
        NemoFiles.writeTokens(model, tokens)
        assertEquals("<unk> 0\nก 1\n<blk> 2\n", tokens.readText())
    }

    @Test
    fun otherFilesAreRefused() {
        val empty = folder.newFile()
        assertThrows(IOException::class.java) { NemoFiles.writeTokens(empty, File(folder.root, "tokens.txt")) }
    }

    @Test
    fun repeatedTokensAreJoined() {
        val pieces = listOf("<blank>", "<x>", "\u2581a", "b")
        assertEquals("abb a", text(longArrayOf(0, 1, 2, 2, 3, 3, 0, 3, 2), pieces, firstText = 2))
    }
}
