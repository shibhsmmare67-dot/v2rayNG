package com.livetranslator.app

import java.io.BufferedReader
import java.net.URI
import java.net.URISyntaxException
import org.json.JSONArray
import org.json.JSONObject

/** Collects an answer while it arrives. */
class Totals(val onText: (String) -> Unit) {
    var input = 0L
    var output = 0L
    var thought = false
}

/** The ways of talking to a language model that services have settled on. */
enum class ApiFormat(val title: String) {
    /** OpenAI's chat completions, which nearly every other service copied. */
    CHAT("OpenAI") {
        override fun path(model: String) = "/chat/completions"

        override fun body(model: String, instructions: String, prompt: String): JSONObject = JSONObject()
            .put("model", model)
            .put("stream", true)
            .put("messages", JSONArray().put(message("system", instructions)).put(message("user", prompt)))

        override fun variants(endpoint: Endpoint, model: String): List<JSONObject> {
            val usage = JSONObject().put("stream_options", JSONObject().put("include_usage", true))
            return quiet(endpoint.host, model.lowercase()).map { it.put("stream_options", usage.get("stream_options")) } +
                usage + JSONObject()
        }

        /** How to switch off deliberation differs by maker; the most effective way comes first. */
        private fun quiet(host: String, model: String): List<JSONObject> {
            fun effort(level: String) = JSONObject().put("reasoning_effort", level)
            val off = JSONObject().put("thinking", JSONObject().put("type", "disabled"))
            val disabled = JSONObject().put("enable_thinking", false)
            return when {
                "openrouter" in host -> listOf(
                    JSONObject().put("reasoning", JSONObject().put("enabled", false)),
                    JSONObject().put("reasoning", JSONObject().put("effort", "low")),
                )
                "aliyuncs" in host || "siliconflow" in host -> listOf(disabled, effort("low"))
                "x.ai" in host || OPENAI_MODEL.containsMatchIn(model) || "gemini" in model || "grok" in model ->
                    listOf(effort("none"), effort("minimal"), effort("low"))
                "qwen" in model || "qwq" in model -> listOf(disabled, off)
                THINKING_FIELD.any { it in host || it in model } -> listOf(off, effort("low"))
                else -> emptyList()
            }
        }

        override fun read(reader: BufferedReader, totals: Totals) = read(reader) { json, whole ->
            json.optJSONObject("usage")?.let {
                totals.input = it.optLong("prompt_tokens", totals.input)
                totals.output = it.optLong("completion_tokens", totals.output)
            }
            val choice = json.optJSONArray("choices")?.optJSONObject(0)
            val message = choice?.optJSONObject(if (whole) "message" else "delta")
            if (whole && message == null) throw OnlineException(OnlineProblem.SERVICE, "Unexpected response")
            if (message != null) {
                if (message.text("reasoning_content").isNotEmpty() || message.text("reasoning").isNotEmpty()) totals.thought = true
                totals.onText(message.text("content"))
            }
            if (choice?.text("finish_reason") == "content_filter") throw OnlineException(OnlineProblem.REFUSED, "The service declined")
            false
        }
    },

    /** OpenAI's newer interface; some relays offer nothing else. */
    RESPONSES("OpenAI Responses") {
        override fun path(model: String) = "/responses"

        override fun body(model: String, instructions: String, prompt: String): JSONObject = JSONObject()
            .put("model", model)
            .put("stream", true)
            .put("store", false)
            .put("instructions", instructions)
            .put("input", JSONArray().put(message("user", prompt)))

        override fun variants(endpoint: Endpoint, model: String): List<JSONObject> =
            listOf("none", "minimal", "low").map { JSONObject().put("reasoning", JSONObject().put("effort", it)) } + JSONObject()

        override fun read(reader: BufferedReader, totals: Totals) = read(reader, mustEnd = true) { json, whole ->
            val type = json.text("type")
            val response = if (whole) json else json.optJSONObject("response")
            response?.optJSONObject("usage")?.let {
                totals.input = it.optLong("input_tokens", totals.input)
                totals.output = it.optLong("output_tokens", totals.output)
                if ((it.optJSONObject("output_tokens_details")?.optLong("reasoning_tokens") ?: 0) > 0) totals.thought = true
            }
            if (whole) {
                val output = json.getJSONArray("output")
                for (item in output.objects()) {
                    item.optJSONArray("content")?.objects()?.filter { it.text("type") == "output_text" }?.forEach { totals.onText(it.text("text")) }
                }
            }
            if (type == "response.output_text.delta") totals.onText(json.text("delta"))
            if (type == "response.failed") throw failure(response?.optJSONObject("error"))
            type == "response.completed" || type == "response.incomplete"
        }
    },

    /** Anthropic's messages. */
    CLAUDE("Claude") {
        override fun path(model: String) = "/messages"

        override fun headers(endpoint: Endpoint, key: String): Map<String, String> = buildMap {
            if (key.isNotBlank()) put("x-api-key", key)
            if (endpoint.isAnthropic) {
                put("anthropic-version", "2026-10-21")
            } else {
                put("anthropic-version", "2023-06-01")
                if (key.isNotBlank()) put("Authorization", "Bearer $key")
            }
        }

        override fun body(model: String, instructions: String, prompt: String): JSONObject = JSONObject()
            .put("model", model)
            .put("max_tokens", 4000)
            .put("stream", true)
            .put("system", instructions)
            .put("messages", JSONArray().put(message("user", prompt)))

        override fun variants(endpoint: Endpoint, model: String): List<JSONObject> {
            fun off() = JSONObject().put("thinking", JSONObject().put("type", "disabled"))
            fun JSONObject.brief() = put("output_config", JSONObject().put("effort", "low"))
            return buildList {
                if ("haiku" in model || "claude" !in model) {
                    add(off().brief())
                    add(off())
                } else {
                    // If this model declines a sentence, another one translates it.
                    if (endpoint.isAnthropic) add(JSONObject().brief().put("fallbacks", "default"))
                    add(JSONObject().brief())
                }
                add(JSONObject())
            }
        }

        override fun read(reader: BufferedReader, totals: Totals) = read(reader, mustEnd = true) { json, whole ->
            (json.optJSONObject("usage") ?: json.optJSONObject("message")?.optJSONObject("usage"))?.let {
                // The numbers are running totals; the last one counts.
                totals.input = it.optLong("input_tokens", totals.input)
                totals.output = it.optLong("output_tokens", totals.output)
            }
            if (whole) {
                json.getJSONArray("content").objects().filter { it.text("type") == "text" }.forEach { totals.onText(it.text("text")) }
            }
            val delta = json.optJSONObject("delta")
            when (delta?.text("type")) {
                "text_delta" -> totals.onText(delta.text("text"))
                "thinking_delta" -> totals.thought = true
            }
            if ((delta ?: json).text("stop_reason") == "refusal") throw OnlineException(OnlineProblem.REFUSED, "The model declined")
            json.text("type") == "message_stop"
        }
    },

    /** Google's own interface. */
    GEMINI("Gemini") {
        override fun path(model: String) = "/models/${model.removePrefix("models/")}:streamGenerateContent?alt=sse"

        override fun headers(endpoint: Endpoint, key: String): Map<String, String> = buildMap {
            put("x-goog-api-key", key)
            if (!endpoint.isGoogle) put("Authorization", "Bearer $key")
        }

        override fun body(model: String, instructions: String, prompt: String): JSONObject {
            fun parts(text: String) = JSONArray().put(JSONObject().put("text", text))
            return JSONObject()
                .put("systemInstruction", JSONObject().put("parts", parts(instructions)))
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts(prompt))))
        }

        override fun variants(endpoint: Endpoint, model: String): List<JSONObject> {
            fun thinking(name: String, value: Any) =
                JSONObject().put("generationConfig", JSONObject().put("thinkingConfig", JSONObject().put(name, value)))
            val levels = listOf(thinking("thinkingLevel", "MINIMAL"), thinking("thinkingLevel", "LOW"))
            val budget = thinking("thinkingBudget", 0)
            return (if ("gemini-2" in model) listOf(budget) else levels) + JSONObject()
        }

        override fun read(reader: BufferedReader, totals: Totals) = read(reader) { json, _ ->
            json.optJSONObject("usageMetadata")?.let {
                val thoughts = it.optLong("thoughtsTokenCount")
                totals.input = it.optLong("promptTokenCount", totals.input)
                totals.output = it.optLong("candidatesTokenCount") + thoughts
                if (thoughts > 0) totals.thought = true
            }
            if (json.optJSONObject("promptFeedback")?.has("blockReason") == true) {
                throw OnlineException(OnlineProblem.REFUSED, "The service declined")
            }
            val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
            candidate?.optJSONObject("content")?.optJSONArray("parts")?.objects()?.forEach {
                if (!it.optBoolean("thought")) totals.onText(it.text("text"))
            }
            if (candidate?.text("finishReason") in setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST")) {
                throw OnlineException(OnlineProblem.REFUSED, "The service declined")
            }
            false
        }
    };

    abstract fun path(model: String): String
    abstract fun body(model: String, instructions: String, prompt: String): JSONObject

    /** Extra options, best first. The last is always empty, for services that accept none. */
    abstract fun variants(endpoint: Endpoint, model: String): List<JSONObject>

    /** Reads the whole answer into [totals]. */
    abstract fun read(reader: BufferedReader, totals: Totals)

    open fun headers(endpoint: Endpoint, key: String): Map<String, String> = when {
        key.isBlank() -> emptyMap()
        endpoint.host.endsWith(".azure.com") -> mapOf("api-key" to key)
        else -> mapOf("Authorization" to "Bearer $key")
    }

    /**
     * Passes on each event of a stream, or the complete answer of services that ignore the wish for one.
     * @param mustEnd whether a stream without a final event was cut off
     * @param onEvent returns whether this was the final event
     */
    protected fun read(reader: BufferedReader, mustEnd: Boolean = false, onEvent: (json: JSONObject, whole: Boolean) -> Boolean) {
        val rest = StringBuilder()
        var streamed = false
        var ended = false
        for (line in reader.lineSequence()) {
            if (!line.startsWith("data:")) {
                rest.append(line).append('\n')
                continue
            }
            streamed = true
            val data = line.substring(5).trim()
            if (data.isEmpty() || data == "[DONE]") continue
            val json = JSONObject(data)
            rejectError(json)
            if (onEvent(json, false)) ended = true
        }
        if (!streamed) {
            val json = JSONObject(rest.toString())
            rejectError(json)
            onEvent(json, true)
        } else if (mustEnd && !ended) {
            throw OnlineException(OnlineProblem.NETWORK, "The answer was cut off")
        }
    }

    protected fun failure(error: JSONObject?): OnlineException {
        val details = error?.toString().orEmpty()
        val busy = "overloaded" in details || "rate_limit" in details
        val problem = if (busy) OnlineProblem.BUSY else OnlineTranslator.problem(200, details)
        return OnlineException(problem, "Stream failed", reply = error?.text("message").orEmpty().take(200))
    }

    private fun rejectError(json: JSONObject) {
        json.optJSONObject("error")?.let { throw failure(it) }
        if (json.text("type") == "error") throw failure(json)
    }

    private companion object {
        val OPENAI_MODEL = Regex("(^|/)(gpt|chatgpt|o\\d)")

        /** Makers whose models take a "thinking" field, by host or model name. */
        val THINKING_FIELD = listOf("deepseek", "bigmodel", "glm", "volces", "doubao", "seed", "moonshot", "kimi", "claude", "mimo")

        fun message(role: String, text: String): JSONObject = JSONObject().put("role", role).put("content", text)

        /** Like optString, but without turning null into "null". */
        fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name)

        fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull(::optJSONObject)
    }
}

/** @property base address up to the version, such as https://api.example.com/v1 */
data class Endpoint(val format: ApiFormat, val base: String) {
    val host: String = hostOf(base)
    val isAnthropic get() = host == "api.anthropic.com"
    val isGoogle get() = host.endsWith(".googleapis.com")
    val modelsUrl get() = base + if (isAnthropic || isGoogle) (if (isGoogle) "/models?pageSize=1000" else "/models?limit=1000") else "/models"

    fun url(model: String): String = base + format.path(model)

    companion object {
        private val SUFFIXES = mapOf(
            "/chat/completions" to ApiFormat.CHAT,
            "/responses" to ApiFormat.RESPONSES,
            "/messages" to ApiFormat.CLAUDE,
        )
        private val VERSION = Regex("/v\\d+[a-z0-9]*(/|$)")

        private fun hostOf(url: String): String = try {
            URI(url).host.orEmpty().lowercase()
        } catch (_: URISyntaxException) {
            ""
        }

        /**
         * Completes an address as people paste it, with or without https, version and path.
         * Returns null when it cannot be used: a key must not travel unencrypted outside the home network.
         */
        fun clean(address: String): String? {
            var url = address.trim().substringBefore('?').substringBefore('#').trimEnd('/')
            if (url.isEmpty()) return null
            if ("://" !in url) url = "https://$url"
            val host = hostOf(url)
            return url.takeIf { ('.' in host || host == "localhost") && (it.startsWith("https://") || it.startsWith("http://") && isPrivate(host)) }
        }

        private fun isPrivate(host: String): Boolean {
            if (host == "localhost" || host.endsWith(".local")) return true
            val parts = host.split('.').map { it.toIntOrNull() ?: return false }
            if (parts.size != 4 || parts.any { it !in 0..255 }) return false
            return parts[0] == 10 || parts[0] == 127 || parts[0] == 192 && parts[1] == 168 || parts[0] == 172 && parts[1] in 16..31
        }

        /** Everywhere the service may answer, most likely first. Empty when the address is unusable. */
        fun candidates(address: String, model: String): List<Endpoint> {
            val url = clean(address) ?: return emptyList()
            for ((suffix, format) in SUFFIXES) {
                if (url.endsWith(suffix)) return listOf(Endpoint(format, url.removeSuffix(suffix)))
            }
            if (Regex("/models/[^/]+:\\w+$").containsMatchIn(url)) return listOf(Endpoint(ApiFormat.GEMINI, url.substringBeforeLast("/models/")))
            val name = model.lowercase()
            val versioned = VERSION.containsMatchIn(url.substringAfter("://"))
            if (hostOf(url).endsWith(".googleapis.com") && !url.endsWith("/openai")) {
                return listOf(Endpoint(ApiFormat.GEMINI, if (versioned) url else "$url/v1beta"))
            }
            val formats = if ("claude" in name) {
                listOf(ApiFormat.CLAUDE, ApiFormat.CHAT, ApiFormat.RESPONSES)
            } else {
                listOf(ApiFormat.CHAT, ApiFormat.RESPONSES, ApiFormat.CLAUDE)
            }
            val bases = if (versioned) listOf(url) else listOf("$url/v1", url)
            val usual = bases.flatMap { base -> formats.map { Endpoint(it, base) } }
            return if ("gemini" in name && !versioned) usual + Endpoint(ApiFormat.GEMINI, "$url/v1beta") else usual
        }
    }
}
