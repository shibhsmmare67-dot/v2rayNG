package com.livetranslator.app

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineTranslatorTest {
    private class Request(val path: String, val headers: Map<String, List<String>>, val body: JSONObject)

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val release = CountDownLatch(1)
    private var hang = false
    private val requests = Collections.synchronizedList(mutableListOf<Request>())
    private val answers = Collections.synchronizedList(mutableListOf<Answered>())
    private var found: Endpoint? = null
    private var respond: (Request) -> Pair<Int, String> = { 200 to "" }

    init {
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { exchange ->
            val text = exchange.requestBody.bufferedReader().readText()
            val request = Request(exchange.requestURI.toString(), exchange.requestHeaders, JSONObject(text.ifEmpty { "{}" }))
            requests += request
            if (hang) release.await(10, TimeUnit.SECONDS)
            val (code, reply) = respond(request)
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

    private val address = "http://127.0.0.1:${server.address.port}"

    private fun translator(endpoints: List<Endpoint>, model: String = "m") =
        OnlineTranslator(endpoints, "secret", model, { found = it }) { answers += it }

    private fun translator(format: ApiFormat, model: String = "m") = translator(listOf(Endpoint(format, "$address/v1")), model)

    private fun OnlineTranslator.say(text: String = "안녕") = runBlocking { translate(text, listOf(Exchange("네", "是"))) }

    private fun events(vararg data: String) = data.joinToString("") { "event: x\ndata: $it\n\n" }

    private fun failure(translator: OnlineTranslator) = assertThrows(OnlineException::class.java) { translator.say() }

    private val chatReply = events("""{"choices":[{"delta":{"content":"你好"}}]}""", "[DONE]")
    private val claudeReply = events(
        """{"type":"message_start","message":{"usage":{"input_tokens":600,"output_tokens":1}}}""",
        """{"type":"ping"}""",
        """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"大家"}}""",
        """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"好"}}""",
        """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":42}}""",
        """{"type":"message_stop"}""",
    )
    private val responsesReply = events(
        """{"type":"response.created","response":{"error":null}}""",
        """{"type":"response.output_text.delta","delta":"你好"}""",
        """{"type":"response.completed","response":{"usage":{"input_tokens":5,"output_tokens":9,"output_tokens_details":{"reasoning_tokens":7}}}}""",
    )
    private val geminiReply = events(
        """{"candidates":[{"content":{"parts":[{"text":"想","thought":true}]}}]}""",
        """{"candidates":[{"content":{"parts":[{"text":"你好"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":2}}""",
    )

    @Test
    fun claudeStreamsAndCountsTokens() {
        respond = { 200 to claudeReply }
        val progress = Collections.synchronizedList(mutableListOf<String>())
        val text = runBlocking {
            translator(ApiFormat.CLAUDE, "claude-haiku-5-5").translate("안녕하세요", listOf(Exchange("네", "是"))) { progress += it }
        }
        assertEquals("大家好", text)
        assertEquals(listOf("大家", "大家好"), progress)
        assertEquals(Answered(600, 42, false), answers.single())
        val request = requests.single()
        assertEquals("/v1/messages", request.path)
        assertEquals("secret", request.headers["X-api-key"]?.single())
        assertEquals("disabled", request.body.getJSONObject("thinking").getString("type"))
        val prompt = request.body.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(prompt.contains("네 → 是") && prompt.contains("안녕하세요"))
    }

    @Test
    fun anthropicItselfGetsAFallbackModel() {
        val official = AiService.CLAUDE.endpoints("", "").single()
        assertTrue(official.isAnthropic)
        assertEquals("default", ApiFormat.CLAUDE.variants(official, "claude-opus-5-6").first().getString("fallbacks"))
        assertFalse(ApiFormat.CLAUDE.variants(official, "claude-haiku-5-5").any { it.has("fallbacks") })
        assertFalse("Authorization" in ApiFormat.CLAUDE.headers(official, "k"))
    }

    @Test
    fun everyFormatWorksStreamedOrWhole() {
        val whole = mapOf(
            ApiFormat.CHAT to """{"choices":[{"message":{"content":" 你好\n"}}]}""",
            ApiFormat.CLAUDE to """{"type":"message","content":[{"type":"thinking","thinking":"x"},{"type":"text","text":"你好"}]}""",
            ApiFormat.RESPONSES to """{"error":null,"output":[{"type":"reasoning"},{"type":"message","content":[{"type":"output_text","text":"你好"}]}]}""",
            ApiFormat.GEMINI to """{"candidates":[{"content":{"parts":[{"text":"你好"}]}}]}""",
        )
        val streamed = mapOf(ApiFormat.CHAT to chatReply, ApiFormat.CLAUDE to claudeReply, ApiFormat.RESPONSES to responsesReply, ApiFormat.GEMINI to geminiReply)
        for (format in ApiFormat.entries) {
            for (reply in listOf(whole.getValue(format), streamed.getValue(format))) {
                respond = { 200 to reply }
                assertTrue("$format", translator(format).say().endsWith("好"))
            }
        }
        assertTrue("reasoning was not noticed", answers.first { it.input == 5L && it.output == 9L }.thought)
        assertTrue(requests.any { it.path == "/v1/models/m:streamGenerateContent?alt=sse" })
    }

    @Test
    fun anAddressWithoutPathIsEnough() {
        val replies = mapOf("/v1/chat/completions" to chatReply, "/v1/messages" to claudeReply, "/v1/responses" to responsesReply)
        for ((path, reply) in replies) {
            // Relays answer unknown paths with their web page.
            respond = { if (it.path == path) 200 to reply else 200 to "<html>" }
            translator(Endpoint.candidates(address, "gpt-x"), "gpt-x").say()
            assertEquals(path, found!!.url("gpt-x").removePrefix(address))
        }
        respond = { if (it.path == "/chat/completions") 200 to chatReply else 404 to "" }
        translator(Endpoint.candidates(address, "claude-haiku-5-5")).say()
        assertEquals(Endpoint(ApiFormat.CHAT, address), found)
    }

    @Test
    fun rejectedOptionsAreDroppedAndNotTriedAgain() {
        respond = { if (it.body.has("enable_thinking") || it.body.has("thinking")) 400 to """{"error":{"message":"unknown field"}}""" else 200 to chatReply }
        val translator = translator(ApiFormat.CHAT, "qwen-plus")
        translator.say()
        val tries = requests.size
        assertTrue(tries > 1)
        translator.say()
        assertEquals(tries + 1, requests.size)
    }

    @Test
    fun writtenDeliberationIsHidden() {
        respond = {
            200 to events(
                """{"choices":[{"delta":{"content":"<think>嗯"}}]}""",
                """{"choices":[{"delta":{"content":"</think>\n你好"}}],"usage":{"prompt_tokens":1,"completion_tokens":2}}""",
            )
        }
        assertEquals("你好", translator(ApiFormat.CHAT).say())
        assertTrue(answers.single().thought)
    }

    @Test
    fun namesTheProblem() {
        fun problem(code: Int, reply: String, format: ApiFormat = ApiFormat.CHAT): OnlineProblem {
            respond = { code to reply }
            return failure(translator(format)).problem
        }
        assertEquals(OnlineProblem.CREDIT, problem(400, """{"error":{"message":"Your credit balance is too low"}}"""))
        assertEquals(OnlineProblem.CREDIT, problem(403, """{"error":{"message":"用户额度不足"}}"""))
        assertEquals(OnlineProblem.MODEL, problem(503, """{"error":{"message":"当前分组下无可用渠道","code":"model_not_found"}}"""))
        assertEquals(OnlineProblem.KEY, problem(401, "{}"))
        assertEquals(OnlineProblem.MODEL, problem(404, "{}"))
        assertEquals(OnlineProblem.BUSY, problem(529, "{}"))
        assertEquals(OnlineProblem.SERVICE, problem(500, "{}"))
        assertEquals(OnlineProblem.SERVICE, problem(200, "<html>"))
        assertEquals(OnlineProblem.SERVICE, problem(200, """{"error":{"message":"oops"}}"""))
        assertEquals(OnlineProblem.NETWORK, problem(200, events("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"半"}}"""), ApiFormat.CLAUDE))
        assertEquals(OnlineProblem.REFUSED, problem(200, events("""{"type":"message_delta","delta":{"stop_reason":"refusal"}}"""), ApiFormat.CLAUDE))
        assertEquals(OnlineProblem.BUSY, problem(200, events("""{"type":"error","error":{"type":"overloaded_error"}}"""), ApiFormat.CLAUDE))
        assertEquals(OnlineProblem.REFUSED, problem(200, """{"promptFeedback":{"blockReason":"SAFETY"}}""", ApiFormat.GEMINI))
        // A wrong key is reported as such, although some of the addresses do not exist.
        respond = { if (it.path == "/v1/chat/completions") 401 to """{"error":{"message":"bad key"}}""" else 404 to "" }
        val failure = failure(translator(Endpoint.candidates(address, "m")))
        assertEquals(OnlineProblem.KEY, failure.problem)
        assertEquals("bad key", failure.reply)
        assertFalse("bad key" in failure.message!!)
        server.stop(0)
        assertEquals(OnlineProblem.NETWORK, failure(translator(ApiFormat.CHAT)).problem)
    }

    @Test
    fun cancellingDoesNotWaitForTheService() = runBlocking {
        hang = true
        val job = launch { translator(ApiFormat.CHAT).translate("안녕", emptyList()) }
        delay(300)
        val started = System.nanoTime()
        job.cancel()
        job.join()
        assertTrue((System.nanoTime() - started) / 1e9 < 1)
    }

    @Test
    fun listsModels() {
        respond = { if (it.path == "/v1/models") 200 to """{"data":[{"id":"b"},{"id":"a"},{"id":"a"}]}""" else 404 to "" }
        assertEquals(listOf("a", "b"), OnlineTranslator.models(Endpoint.candidates(address, ""), "k"))
        assertEquals(listOf("gemini-x"), OnlineTranslator.modelNames("""{"models":[{"name":"models/gemini-x"}]}"""))
        respond = { 401 to "{}" }
        val failure = assertThrows(OnlineException::class.java) { OnlineTranslator.models(Endpoint.candidates(address, ""), "k") }
        assertEquals(OnlineProblem.KEY, failure.problem)
    }

    @Test
    fun addressesAreCompleted() {
        fun first(address: String, model: String = "m") = Endpoint.candidates(address, model).firstOrNull()?.url(model)
        assertEquals("https://api.site/v1/chat/completions", first("https://api.site"))
        assertEquals("https://api.site/v1/chat/completions", first(" api.site/ "))
        assertEquals("https://api.site/v1/messages", first("https://api.site/v1/", "claude-haiku-5-5"))
        assertEquals("https://api.site/x/v4/chat/completions", first("https://api.site/x/v4/chat/completions"))
        assertEquals("https://ark.cn-beijing.volces.com/api/v3/chat/completions", first("https://ark.cn-beijing.volces.com/api/v3"))
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", first("https://generativelanguage.googleapis.com/v1beta/openai"))
        assertEquals("http://192.168.1.5:11434/v1/chat/completions", first("http://192.168.1.5:11434"))
    }

    @Test
    fun keysNeverLeaveHomeUnencrypted() {
        for (bad in listOf("http://api.site", "http://8.8.8.8", "http://192.168.1.5.evil.com", "http://192.168.1.5@evil.com", "ftp://api.site", "https://", "a b", "")) {
            assertNull(bad, Endpoint.clean(bad))
        }
    }

    @Test
    fun earlierSettingsAreKept() {
        val relay = AiService.migrate(mapOf("cloud" to true, "cloud_url" to "https://a.b/v1", "cloud_key" to "k", "cloud_model" to "m", "use_claude" to false))
        assertEquals(listOf("CUSTOM", "https://a.b/v1", "k", "m"), listOf("ai_service", "ai_url", "ai_key_CUSTOM", "ai_model_CUSTOM").map(relay::get))
        val claude = AiService.migrate(mapOf("claude_key" to "c", "claude_model" to "SONNET"))
        assertEquals(listOf("CLAUDE", "c", "claude-sonnet-5-6"), listOf("ai_service", "ai_key_CLAUDE", "ai_model_CLAUDE").map(claude::get))
        assertEquals("CUSTOM", AiService.migrate(mapOf("cloud_url" to "https://a.b"))["ai_service"])
        assertEquals("claude-opus-5-6", AiService.migrate(mapOf("claude_key" to "c"))["ai_model_CLAUDE"])
        assertEquals("claude-haiku-5-5", AiService.migrate(emptyMap<String, Any>())["ai_model_CLAUDE"])
    }
}
