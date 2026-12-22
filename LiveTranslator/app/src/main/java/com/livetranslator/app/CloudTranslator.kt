package com.livetranslator.app

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Optional translation through any service offering an OpenAI-compatible chat API. */
class CloudTranslator(private val baseUrl: String, private val key: String, private val model: String) {

    suspend fun translate(text: String, context: List<String>): String = withContext(Dispatchers.IO) {
        val connection = URL(endpoint(baseUrl)).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 4_000
            connection.readTimeout = 8_000
            connection.doOutput = true
            // A redirect could hand the key to another host.
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Content-Type", "application/json")
            if (key.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer $key")
            connection.outputStream.use { it.write(request(text, context).toByteArray()) }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            parse(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    private fun request(text: String, context: List<String>): String {
        val prompt = buildString {
            append("你是直播同声传译。把用户发来的语音识别文本译成自然、口语化的简体中文，")
            append("识别文本可能有错字，请按语境理解。只输出译文，不要解释。")
            if (context.isNotEmpty()) append("\n前文（仅供参考，不要翻译）：\n").append(context.joinToString("\n"))
        }
        return JSONObject()
            .put("model", model)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", prompt))
                    .put(JSONObject().put("role", "user").put("content", text)),
            )
            .toString()
    }

    companion object {
        fun endpoint(baseUrl: String): String {
            val base = baseUrl.trim().trimEnd('/')
            return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        }

        fun parse(body: String): String = try {
            JSONObject(body).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").getString("content").trim()
                .ifEmpty { throw IOException("Empty translation") }
        } catch (e: JSONException) {
            throw IOException("Unexpected response", e)
        }
    }
}
