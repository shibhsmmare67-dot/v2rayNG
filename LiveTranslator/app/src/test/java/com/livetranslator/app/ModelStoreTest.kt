package com.livetranslator.app

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Serves wrong data of the right size: enough to exercise resuming and hash checks. */
class ModelStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var server: HttpServer
    private val ranges = mutableListOf<String?>()
    private val model = SpeechModel.THAI
    private val tokens = model.files.first()

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            ranges += range
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            val body = ByteArray(tokens.bytes.toInt() - from)
            exchange.sendResponseHeaders(if (range == null) 200 else 206, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private fun store() = ModelStore(folder.root, listOf("http://127.0.0.1:${server.address.port}"))

    @Test
    fun corruptedDownloadIsRejectedAndRemoved() {
        val store = store()
        assertThrows(IOException::class.java) { runBlocking { store.download(model) {} } }
        assertFalse(store.isReady(model))
        assertEquals(emptyList<String>(), store.directory(model).list()!!.toList())
    }

    @Test
    fun interruptedDownloadResumes() {
        val store = store()
        store.directory(model).mkdirs()
        File(store.directory(model), tokens.name + ".part").writeBytes(ByteArray(1000))
        assertThrows(IOException::class.java) { runBlocking { store.download(model) {} } }
        assertEquals(listOf<String?>("bytes=1000-"), ranges)
    }
}
