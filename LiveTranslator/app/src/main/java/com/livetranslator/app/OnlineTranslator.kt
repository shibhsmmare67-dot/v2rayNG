package com.livetranslator.app

import androidx.annotation.StringRes
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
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
    SLOW(R.string.online_problem_slow),
    SERVICE(R.string.online_problem_service),
}

/** @property reply what the service said about it; only for showing to the user, never for logs */
class OnlineException(
    val problem: OnlineProblem,
    message: String,
    cause: Throwable? = null,
    val reply: String = "",
    val status: Int = 0,
) : IOException(message, cause)

/** Tokens used by one request, and whether the model deliberated before it answered. */
data class Answered(val input: Long, val output: Long, val thought: Boolean)

/**
 * Translates single sentences with a language model, showing the text while it is being written.
 * @param endpoints where the service may be found, most likely first; the first that works is kept
 * @param onFound receives the endpoint that worked, when there was a choice
 * @param onAnswered called on a background thread after each answer
 */
class OnlineTranslator(
    endpoints: List<Endpoint>,
    private val key: String,
    private val model: String,
    private val onFound: (Endpoint) -> Unit = {},
    private val onAnswered: (Answered) -> Unit = {},
) {
    @Volatile
    private var endpoints = endpoints

    /**
     * Cancelling returns at once and stops the service from writing any further.
     * @param onProgress called on a background thread with everything translated so far
     */
    suspend fun translate(text: String, context: List<Exchange>, onProgress: (String) -> Unit = {}): String {
        val prompt = prompt(text, context)
        endpoints.singleOrNull()?.let { return translateAt(it, prompt, onProgress) }
        var failure: OnlineException? = null
        for (endpoint in endpoints) {
            try {
                return translateAt(endpoint, prompt, onProgress).also {
                    endpoints = listOf(endpoint)
                    onFound(endpoint)
                }
            } catch (e: OnlineException) {
                if (e.problem in FINAL_PROBLEMS) throw e
                // An address that exists but refuses the key says more than one that does not exist.
                if (failure == null || rank(e.problem) > rank(failure.problem)) failure = e
            }
        }
        throw failure ?: OnlineException(OnlineProblem.MODEL, "No address")
    }

    /** Asks for as little deliberation as the model allows, because captions must appear quickly. */
    private suspend fun translateAt(endpoint: Endpoint, prompt: String, onProgress: (String) -> Unit): String {
        val id = "${endpoint.url(model)} $model"
        val variants = endpoint.format.variants(endpoint, model)
        var index = accepted[id] ?: 0
        while (true) {
            try {
                return request(endpoint, prompt, variants[index], onProgress).also { accepted[id] = index }
            } catch (e: OnlineException) {
                // Services reject options they do not know, each in its own way.
                val rejected = (e.status == 400 || e.status == 422) && e.problem == OnlineProblem.SERVICE
                if (!rejected || index == variants.lastIndex) throw e
                index++
            }
        }
    }

    private suspend fun request(endpoint: Endpoint, prompt: String, options: JSONObject, onProgress: (String) -> Unit): String =
        suspendCancellableCoroutine { result ->
            val executor = Dispatchers.IO.asExecutor()
            val connection = try {
                URL(endpoint.url(model)).openConnection() as HttpURLConnection
            } catch (e: IOException) {
                result.resumeWithException(OnlineException(OnlineProblem.MODEL, "Unusable address", e))
                return@suspendCancellableCoroutine
            }
            result.invokeOnCancellation { executor.execute(connection::disconnect) }
            executor.execute {
                try {
                    val body = endpoint.format.body(model, INSTRUCTIONS, prompt)
                    options.keys().forEach { body.put(it, options.get(it)) }
                    val text = exchange(connection, endpoint, body) { if (result.isActive) onProgress(it) }
                    result.resume(text) { _, _, _ -> }
                } catch (e: Exception) {
                    connection.disconnect()
                    result.resumeWithException(explain(e))
                }
            }
        }

    // On success the connection is left open, so the next sentence needs no new handshake.
    private fun exchange(connection: HttpURLConnection, endpoint: Endpoint, body: JSONObject, onProgress: (String) -> Unit): String {
        connection.requestMethod = "POST"
        connection.connectTimeout = 5_000
        connection.readTimeout = 20_000
        connection.doOutput = true
        // A redirect could hand the key to another host.
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Content-Type", "application/json")
        endpoint.format.headers(endpoint, key).forEach(connection::setRequestProperty)
        if (body.has("fallbacks")) connection.setRequestProperty("anthropic-beta", "server-side-fallback-2026-07-01")
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
        checkStatus(connection)
        val answer = StringBuilder()
        val totals = Totals { piece ->
            answer.append(piece)
            visible(answer).let { if (it.isNotEmpty()) onProgress(it) }
        }
        try {
            connection.inputStream.bufferedReader().use { endpoint.format.read(it, totals) }
        } finally {
            if (totals.input + totals.output > 0) onAnswered(Answered(totals.input, totals.output, totals.thought || THINK_START in answer))
        }
        return visible(answer).ifEmpty { throw OnlineException(OnlineProblem.SERVICE, "Empty translation") }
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

        private const val THINK_START = "<think>"

        /** Trying other addresses cannot solve these. */
        private val FINAL_PROBLEMS = setOf(OnlineProblem.CREDIT, OnlineProblem.BUSY, OnlineProblem.REFUSED, OnlineProblem.NETWORK)

        /** Which options each service accepted, so that they are not tried again for every sentence. */
        private val accepted = ConcurrentHashMap<String, Int>()

        private fun rank(problem: OnlineProblem) = when (problem) {
            OnlineProblem.KEY -> 2
            OnlineProblem.MODEL -> 1
            else -> 0
        }

        /** Some open models write their deliberation into the answer. */
        private fun visible(answer: CharSequence): String {
            val text = answer.trim().toString()
            return if (text.startsWith(THINK_START)) text.substringAfter("</think>", "").trim() else text
        }

        private fun checkStatus(connection: HttpURLConnection) {
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_OK) return
            val details = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            throw OnlineException(problem(code, details), "HTTP $code", reply = message(details), status = code)
        }

        /** The readable part of an error reply. */
        private fun message(details: String): String = try {
            val json = JSONObject(details)
            val error = json.optJSONObject("error")
            (error?.optString("message") ?: json.optString("message").ifEmpty { json.optString("error") }).take(200)
        } catch (_: JSONException) {
            ""
        }

        private fun explain(error: Exception): Exception = when (error) {
            is OnlineException -> error
            is JSONException -> OnlineException(OnlineProblem.SERVICE, "Unexpected response", error)
            else -> OnlineException(OnlineProblem.NETWORK, "Cannot reach the service", error)
        }

        fun problem(code: Int, details: String): OnlineProblem {
            fun says(vararg words: String) = words.any { details.contains(it, ignoreCase = true) }
            return when {
                code == 402 || says("credit balance", "insufficient_quota", "insufficient balance", "insufficient_user_quota", "余额不足", "额度不足") ->
                    OnlineProblem.CREDIT
                code == 401 || says("invalid_api_key", "api key not valid", "api_key_invalid") -> OnlineProblem.KEY
                // Relays report an unknown model in many ways, even as an overloaded service.
                code == 404 || code == 405 ||
                    says("model_not_found", "model not found", "model does not exist", "unknown model", "invalid model", "not a valid model", "no available channel", "无可用渠道", "模型不存在") ->
                    OnlineProblem.MODEL
                code == 403 -> OnlineProblem.KEY
                code == 429 || code == 503 || code == 529 -> OnlineProblem.BUSY
                else -> OnlineProblem.SERVICE
            }
        }

        /** Asks the service which models it offers. Blocks; not for the main thread. */
        fun models(endpoints: List<Endpoint>, key: String): List<String> {
            var failure: Exception? = null
            for (endpoint in endpoints.distinctBy { it.base to it.format.headers(it, key).keys }) {
                try {
                    val connection = URL(endpoint.modelsUrl).openConnection() as HttpURLConnection
                    try {
                        connection.connectTimeout = 5_000
                        connection.readTimeout = 20_000
                        connection.instanceFollowRedirects = false
                        endpoint.format.headers(endpoint, key).forEach(connection::setRequestProperty)
                        checkStatus(connection)
                        val names = modelNames(connection.inputStream.bufferedReader().use { it.readText() })
                        if (names.isNotEmpty()) return names
                    } finally {
                        connection.disconnect()
                    }
                } catch (e: IOException) {
                    failure = keepBest(failure, explain(e))
                } catch (e: JSONException) {
                    failure = keepBest(failure, explain(e))
                }
            }
            throw failure ?: OnlineException(OnlineProblem.SERVICE, "No models")
        }

        private fun keepBest(old: Exception?, new: Exception): Exception =
            if (old is OnlineException && (new !is OnlineException || rank(old.problem) >= rank(new.problem))) old else new

        fun modelNames(reply: String): List<String> {
            val list = if (reply.trimStart().startsWith("[")) {
                JSONArray(reply)
            } else {
                JSONObject(reply).let { it.optJSONArray("data") ?: it.optJSONArray("models") } ?: return emptyList()
            }
            return (0 until list.length()).mapNotNull { i ->
                val item = list.optJSONObject(i) ?: return@mapNotNull list.optString(i)
                item.optString("id").ifEmpty { item.optString("name") }.removePrefix("models/")
            }.filter(String::isNotBlank).distinct().sorted()
        }
    }
}
