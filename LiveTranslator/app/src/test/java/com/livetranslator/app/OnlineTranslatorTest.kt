package com.livetranslator.app

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineTranslatorTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val release = CountDownLatch(1)
    private var code = 200
    private var reply = ""
    private var hang = false
    private lateinit var sent: JSONObject
    private lateinit var headers: Map<String, List<String>>
    private var usage = 0L to 0L

    init {
        server.createContext("/") { exchange ->
            sent = JSONObject(exchange.requestBody.bufferedReader().readText())
            headers = exchange.requestHeaders
            if (hang) release.await(10, TimeUnit.SECONDS)
            val bytes = reply.toByteArray()
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After
    fun stop() {
        release.countDown()
        server.stop(0)
    }

    private val address get() = "http://127.0.0.1:${server.address.port}"

    private fun claude(model: ClaudeModel = ClaudeModel.OPUS) =
        ClaudeTranslator("secret", model, address) { input, output -> usage = input to output }

    private fun events(vararg data: String) = data.joinToString("") { "event: x\ndata: $it\n\n" }

    private fun delta(text: String) =
        """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"$text"}}"""

    private fun failure(translator: OnlineTranslator = claude()) =
        assertThrows(OnlineException::class.java) { runBlocking { translator.translate("안녕", emptyList()) } }.problem

    @Test
    fun claudeStreamsTheTranslationAndCountsTokens() = runBlocking {
        reply = events(
            """{"type":"message_start","message":{"usage":{"input_tokens":600,"output_tokens":1}}}""",
            """{"type":"ping"}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"hm"}}""",
            delta("大家"), delta("好"),
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":42}}""",
            """{"type":"message_stop"}""",
        )
        val progress = Collections.synchronizedList(mutableListOf<String>())
        val text = claude().translate("안녕하세요", listOf(Exchange("네", "是"))) { progress += it }
        assertEquals("大家好", text)
        assertEquals(listOf("大家", "大家好"), progress)
        assertEquals(600L to 42L, usage)
        assertEquals("secret", headers["X-api-key"]?.single())
        assertEquals("claude-opus-5-6", sent.getString("model"))
        assertEquals("default", sent.getString("fallbacks"))
        assertFalse(sent.has("thinking"))
        val prompt = sent.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(prompt.contains("네 → 是") && prompt.contains("안녕하세요"))
    }

    @Test
    fun haikuDoesNotThinkOrFallBack() = runBlocking {
        reply = events(delta("好"), """{"type":"message_stop"}""")
        claude(ClaudeModel.HAIKU).translate("네", emptyList())
        assertEquals("disabled", sent.getJSONObject("thinking").getString("type"))
        assertFalse(sent.has("fallbacks"))
        assertFalse(headers.containsKey("Anthropic-beta"))
    }

    @Test
    fun namesTheProblem() {
        reply = """{"error":{"message":"Your credit balance is too low"}}"""
        code = 400
        assertEquals(OnlineProblem.CREDIT, failure())
        reply = "{}"
        for ((status, problem) in mapOf(401 to OnlineProblem.KEY, 404 to OnlineProblem.MODEL, 529 to OnlineProblem.BUSY, 500 to OnlineProblem.SERVICE)) {
            code = status
            assertEquals(problem, failure())
        }
        code = 200
        reply = events(delta("半"))
        assertEquals(OnlineProblem.NETWORK, failure())
        reply = events(delta("半"), """{"type":"message_delta","delta":{"stop_reason":"refusal"}}""")
        assertEquals(OnlineProblem.REFUSED, failure())
        reply = events("""{"type":"error","error":{"type":"overloaded_error"}}""")
        assertEquals(OnlineProblem.BUSY, failure())
        server.stop(0)
        assertEquals(OnlineProblem.NETWORK, failure())
    }

    @Test
    fun otherServicesMayStreamOrNot() = runBlocking {
        val translator = CompatibleTranslator(address, "k", "m")
        reply = events(
            """{"choices":[{"delta":{"content":null}}]}""", """{"choices":[{"delta":{"content":"你"}}]}""",
            """{"choices":[{"delta":{"content":"好"}}]}""", """{"choices":[]}""", "[DONE]",
        )
        assertEquals("你好", translator.translate("hi", emptyList()))
        reply = """{"choices":[{"message":{"content":" 你好\n"}}]}"""
        assertEquals("你好", translator.translate("hi", emptyList()))
        reply = "<html>"
        assertEquals(OnlineProblem.SERVICE, failure(translator))
    }

    @Test
    fun cancellingDoesNotWaitForTheService() = runBlocking {
        hang = true
        val job = launch { claude().translate("안녕", emptyList()) }
        delay(300)
        val started = System.nanoTime()
        job.cancel()
        job.join()
        assertTrue((System.nanoTime() - started) / 1e9 < 1)
    }
}
