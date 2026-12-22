package com.livetranslator.app

import androidx.annotation.StringRes
import java.io.BufferedReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** An earlier sentence. The translation is empty while it is still being made. */
data class Exchange(val source: String, val translation: String)

/** Why online translation failed, in words the user can act on. */
enum class OnlineProblem(@param:StringRes val text: Int) {
    KEY(R.string.online_problem_key),
    CREDIT(R.string.online_problem_credit),
    BUSY(R.string.online_problem_busy),
    MODEL(R.string.online_problem_model),
    REFUSED(R.string.online_problem_refused),
    NETWORK(R.string.online_problem_network),
    SERVICE(R.string.online_problem_service),
}

class OnlineException(val problem: OnlineProblem, message: String, cause: Throwable? = null) : IOException(message, cause)

/** Translates one sentence with a language model, showing the text while it is being written. */
abstract class OnlineTranslator(private val url: String) {
    protected abstract val headers: Map<String, String>

    protected abstract fun body(text: String, context: List<Exchange>): JSONObject

    /** Reads the whole answer, calling the function with each new piece of text. */
    protected abstract fun read(reader: BufferedReader, onText: (String) -> Unit)

    /**
     * Cancelling returns at once and stops the service from writing any further.
     * @param onProgress called on a background thread with everything translated so far
     */
    suspend fun translate(text: String, context: List<Exchange>, onProgress: (String) -> Unit = {}): String =
        suspendCancellableCoroutine { result ->
            val executor = Dispatchers.IO.asExecutor()
            val connection = URL(url).openConnection() as HttpURLConnection
            result.invokeOnCancellation { executor.execute(connection::disconnect) }
            executor.execute {
                try {
                    val translation = request(connection, text, context) { if (result.isActive) onProgress(it) }
                    result.resume(translation) { _, _, _ -> }
                } catch (e: Exception) {
                    connection.disconnect()
                    result.resumeWithException(explain(e))
                }
            }
        }

    // On success the connection is left open, so the next sentence needs no new handshake.
    private fun request(
        connection: HttpURLConnection,
        text: String,
        context: List<Exchange>,
        onProgress: (String) -> Unit,
    ): String {
        connection.requestMethod = "POST"
        connection.connectTimeout = 5_000
        connection.readTimeout = 15_000
        connection.doOutput = true
        // A redirect could hand the key to another host.
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Content-Type", "application/json")
        headers.forEach(connection::setRequestProperty)
        connection.outputStream.use { it.write(body(text, context).toString().toByteArray()) }
        val code = connection.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            val details = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            throw OnlineException(problem(code, details), "HTTP $code")
        }
        val answer = StringBuilder()
        connection.inputStream.bufferedReader().use { reader ->
            read(reader) { piece ->
                answer.append(piece)
                if (answer.isNotBlank()) onProgress(answer.trim().toString())
            }
        }
        return answer.trim().toString().ifEmpty { throw OnlineException(OnlineProblem.SERVICE, "Empty translation") }
    }

    private fun explain(error: Exception): Exception = when (error) {
        is OnlineException -> error
        is JSONException -> OnlineException(OnlineProblem.SERVICE, "Unexpected response", error)
        else -> OnlineException(OnlineProblem.NETWORK, "Cannot reach the service", error)
    }

    companion object {
        const val INSTRUCTIONS = "你是直播同声传译，把主播说的话译成简体中文字幕。\n" +
            "- 输入来自语音识别，常有同音错字、漏字和错误断句。先结合前文判断主播真正想说什么，再翻译那个意思，不要照着错字直译。\n" +
            "- 译文要像中国人平时说话，简短、通顺，适合当字幕；保留主播的语气。\n" +
            "- 人名、团名、作品名用通行的中文译名，没有就保留原文，并与前文保持一致。\n" +
            "- 句子可能还没说完：只译已经说出的部分，不要替主播补完。\n" +
            "- 只输出当前这句的译文，不要解释、注音、引号，也不要重复前文。"

        fun prompt(text: String, context: List<Exchange>): String = buildString {
            if (context.isNotEmpty()) {
                append("<前文>\n")
                context.forEach {
                    append(it.source)
                    if (it.translation.isNotEmpty()) append(" → ").append(it.translation)
                    append('\n')
                }
                append("</前文>\n")
            }
            append("<当前句>\n").append(text).append("\n</当前句>")
        }

        fun problem(code: Int, details: String): OnlineProblem = when {
            code == 402 || details.contains("credit balance", ignoreCase = true) ||
                details.contains("insufficient_quota") -> OnlineProblem.CREDIT
            code == 401 || code == 403 -> OnlineProblem.KEY
            code == 404 -> OnlineProblem.MODEL
            code == 429 || code == 503 || code == 529 -> OnlineProblem.BUSY
            else -> OnlineProblem.SERVICE
        }

        /** The payload of each server-sent event. */
        fun events(reader: BufferedReader): Sequence<String> =
            reader.lineSequence().filter { it.startsWith("data:") }.map { it.substring(5).trim() }
    }
}

/** Models offered for Claude. */
enum class ClaudeModel(
    val id: String,
    @param:StringRes val label: Int,
    /** US dollars per million tokens. */
    private val inputPrice: Double,
    private val outputPrice: Double,
) {
    OPUS("claude-opus-5-6", R.string.claude_opus, 4.0, 20.0),
    SONNET("claude-sonnet-5-6", R.string.claude_sonnet, 2.0, 10.0),
    HAIKU("claude-haiku-5-5", R.string.claude_haiku, 0.1, 0.5),
    ;

    fun cost(input: Long, output: Long): Double = (input * inputPrice + output * outputPrice) / 1e6

    companion object {
        fun fromName(name: String?): ClaudeModel = entries.firstOrNull { it.name == name } ?: OPUS
    }
}

/** Anthropic's Messages API. */
class ClaudeTranslator(
    private val key: String,
    private val model: ClaudeModel,
    url: String = "https://api.anthropic.com/v1/messages",
    /** Receives the input and output tokens of each request on a background thread. */
    private val onUsage: (Long, Long) -> Unit = { _, _ -> },
) : OnlineTranslator(url) {

    override val headers: Map<String, String>
        get() = buildMap {
            put("x-api-key", key)
            put("anthropic-version", "2026-10-21")
            if (model != ClaudeModel.HAIKU) put("anthropic-beta", "server-side-fallback-2026-07-01")
        }

    override fun body(text: String, context: List<Exchange>): JSONObject = JSONObject()
        .put("model", model.id)
        .put("max_tokens", 4000)
        .put("stream", true)
        .put("system", INSTRUCTIONS)
        // Captions must appear quickly, so the model should hardly deliberate.
        .put("output_config", JSONObject().put("effort", "low"))
        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt(text, context))))
        .apply {
            if (model == ClaudeModel.HAIKU) {
                put("thinking", JSONObject().put("type", "disabled"))
            } else {
                // If this model declines a sentence, another one translates it. Haiku has no such option.
                put("fallbacks", "default")
            }
        }

    override fun read(reader: BufferedReader, onText: (String) -> Unit) {
        var input = 0L
        var output = 0L
        try {
            read(reader, onText) { usage ->
                // The numbers are running totals; the last one counts.
                input = usage.optLong("input_tokens", input)
                output = usage.optLong("output_tokens", output)
            }
        } finally {
            if (input + output > 0) onUsage(input, output)
        }
    }

    private fun read(reader: BufferedReader, onText: (String) -> Unit, onTotals: (JSONObject) -> Unit) {
        var complete = false
        for (data in events(reader)) {
            val event = JSONObject(data)
            (event.optJSONObject("usage") ?: event.optJSONObject("message")?.optJSONObject("usage"))?.let(onTotals)
            when (event.getString("type")) {
                "content_block_delta" -> {
                    val delta = event.getJSONObject("delta")
                    if (delta.getString("type") == "text_delta") onText(delta.getString("text"))
                }
                "message_delta" -> if (event.getJSONObject("delta").optString("stop_reason") == "refusal") {
                    throw OnlineException(OnlineProblem.REFUSED, "The model declined")
                }
                "message_stop" -> complete = true
                "error" -> {
                    val type = event.optJSONObject("error")?.optString("type")
                    val busy = type == "overloaded_error" || type == "rate_limit_error"
                    throw OnlineException(if (busy) OnlineProblem.BUSY else OnlineProblem.SERVICE, "Stream failed: $type")
                }
            }
        }
        if (!complete) throw OnlineException(OnlineProblem.NETWORK, "The answer was cut off")
    }
}

/** Any other service offering an OpenAI-compatible chat API. */
class CompatibleTranslator(baseUrl: String, private val key: String, private val model: String) :
    OnlineTranslator(endpoint(baseUrl)) {

    override val headers: Map<String, String>
        get() = if (key.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer $key")

    override fun body(text: String, context: List<Exchange>): JSONObject = JSONObject()
        .put("model", model)
        .put("stream", true)
        .put(
            "messages",
            JSONArray()
                .put(JSONObject().put("role", "system").put("content", INSTRUCTIONS))
                .put(JSONObject().put("role", "user").put("content", prompt(text, context))),
        )

    override fun read(reader: BufferedReader, onText: (String) -> Unit) {
        val rest = StringBuilder()
        var streamed = false
        for (line in reader.lineSequence()) {
            if (!line.startsWith("data:")) {
                rest.append(line)
                continue
            }
            streamed = true
            val data = line.substring(5).trim()
            if (data == "[DONE]") continue
            val delta = JSONObject(data).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
            if (!delta.isNull("content")) onText(delta.getString("content"))
        }
        // Some services ignore the wish for a stream and answer in one piece.
        if (!streamed) {
            onText(
                JSONObject(rest.toString()).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content"),
            )
        }
    }

    companion object {
        fun endpoint(baseUrl: String): String {
            val base = baseUrl.trim().trimEnd('/')
            return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        }
    }
}
