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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Serves wrong data of the right size: enough to exercise resuming and hash checks. */
class ModelStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var server: HttpServer
    private val ranges = java.util.Collections.synchronizedList(mutableListOf<String?>())
    private val model = AppModel.THAI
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
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private val address get() = "http://127.0.0.1:${server.address.port}"

    private fun store() = ModelStore(folder.root) { _, _ -> listOf(address) }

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

    @Test
    fun aSilentSourceIsLeftForTheNextOne() {
        java.net.ServerSocket(0).use { silent ->
            val store = ModelStore(folder.root, stallMillis = 300) { _, _ -> listOf("http://127.0.0.1:${silent.localPort}", address) }
            assertThrows(IOException::class.java) { runBlocking { store.download(model) {} } }
            assertEquals("the second source was not asked", 1, ranges.size)
        }
    }

    @Test
    fun aTricklingSourceIsLeftForTheNextOne() {
        server.createContext("/slow") { exchange ->
            exchange.sendResponseHeaders(200, tokens.bytes)
            try {
                repeat(100) {
                    exchange.responseBody.write(1)
                    exchange.responseBody.flush()
                    Thread.sleep(50)
                }
            } catch (_: IOException) {
                // The store gave up, as it should.
            }
            exchange.close()
        }
        val store = ModelStore(folder.root, stallMillis = 300) { _, _ -> listOf("$address/slow", address) }
        assertThrows(IOException::class.java) { runBlocking { store.download(model) {} } }
        assertEquals("the second source continues", 1, ranges.size)
        assertFalse(ranges.single() == null)
    }

    @Test
    fun aRestDeclaredAsWholeIsAppended() {
        server.createContext("/odd") { exchange ->
            exchange.responseHeaders.add("Content-Range", "bytes 1000-${tokens.bytes - 1}/${tokens.bytes}")
            exchange.sendResponseHeaders(200, tokens.bytes - 1000)
            exchange.responseBody.use { it.write(ByteArray(tokens.bytes.toInt() - 1000)) }
        }
        val store = ModelStore(folder.root) { _, _ -> listOf("$address/odd") }
        store.directory(model).mkdirs()
        File(store.directory(model), tokens.name + ".part").writeBytes(ByteArray(1000))
        val failure = assertThrows(IOException::class.java) { runBlocking { store.download(model) {} } }
        assertTrue(failure.message, failure.message!!.startsWith("Checksum"))
    }

    /** Needs the internet: DOWNLOAD_TEST=1. */
    @Test
    fun everyModelCanBeDownloaded() {
        assumeTrue(System.getenv("DOWNLOAD_TEST") != null)
        val store = ModelStore(folder.root) { model, file -> ModelStore.publicSources(model, file).filter { "modelscope" in it } }
        // The Thai one also gets its metadata here.
        for (model in listOf(AppModel.KOREAN, AppModel.THAI_VIDEO)) {
            runBlocking { store.download(model) {} }
            assertTrue("$model", store.isReady(model))
        }
        for (model in AppModel.entries) for (file in model.files) {
            // Where ModelScope has a copy, that is the one that must work in mainland China.
            val sources = ModelStore.publicSources(model, file)
            for (source in sources.filter { "modelscope" in it }.ifEmpty { sources }) {
                fun open(url: String) = (java.net.URL(url).openConnection() as java.net.HttpURLConnection)
                    .apply { setRequestProperty("Range", "bytes=10-19") }
                var connection = open(source)
                // Android follows this redirect by itself, Java on a computer does not.
                if (connection.responseCode == 308) connection = open(connection.getHeaderField("Location"))
                assertTrue(source, connection.getHeaderField("Content-Range").endsWith("/${file.bytes}"))
                connection.disconnect()
            }
        }
    }
}
