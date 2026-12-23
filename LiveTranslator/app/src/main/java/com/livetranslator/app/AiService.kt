package com.livetranslator.app

import androidx.annotation.StringRes

/**
 * Services that only need a key. Anything else is reached through [CUSTOM].
 * @property defaultModel suggested model, or empty when the user has to pick one
 */
enum class AiService(
    @param:StringRes val label: Int,
    @param:StringRes val hint: Int,
    private val format: ApiFormat,
    private val base: String,
    val defaultModel: String = "",
) {
    CUSTOM(R.string.ai_custom, R.string.ai_custom_hint, ApiFormat.CHAT, ""),
    CLAUDE(R.string.ai_claude, R.string.ai_claude_hint, ApiFormat.CLAUDE, "https://api.anthropic.com/v1", "claude-haiku-5-5"),
    GEMINI(R.string.ai_gemini, R.string.ai_gemini_hint, ApiFormat.GEMINI, "https://generativelanguage.googleapis.com/v1beta", "gemini-3.5-flash-lite"),
    OPENAI(R.string.ai_openai, R.string.ai_openai_hint, ApiFormat.CHAT, "https://api.openai.com/v1"),
    DEEPSEEK(R.string.ai_deepseek, R.string.ai_deepseek_hint, ApiFormat.CHAT, "https://api.deepseek.com", "deepseek-flash"),
    QWEN(R.string.ai_qwen, R.string.ai_qwen_hint, ApiFormat.CHAT, "https://dashscope.aliyuncs.com/compatible-mode/v1"),
    ZHIPU(R.string.ai_zhipu, R.string.ai_zhipu_hint, ApiFormat.CHAT, "https://open.bigmodel.cn/api/paas/v4", "glm-4.7-flash"),
    DOUBAO(R.string.ai_doubao, R.string.ai_doubao_hint, ApiFormat.CHAT, "https://ark.cn-beijing.volces.com/api/v3"),
    KIMI(R.string.ai_kimi, R.string.ai_kimi_hint, ApiFormat.CHAT, "https://api.moonshot.cn/v1"),
    SILICONFLOW(R.string.ai_siliconflow, R.string.ai_siliconflow_hint, ApiFormat.CHAT, "https://api.siliconflow.cn/v1"),
    OPENROUTER(R.string.ai_openrouter, R.string.ai_openrouter_hint, ApiFormat.CHAT, "https://openrouter.ai/api/v1"),
    GROK(R.string.ai_grok, R.string.ai_grok_hint, ApiFormat.CHAT, "https://api.x.ai/v1"),
    ;

    /** @param address only used by [CUSTOM] */
    fun endpoints(address: String, model: String): List<Endpoint> =
        if (this == CUSTOM) Endpoint.candidates(address, model) else listOf(Endpoint(format, base))

    companion object {
        /** US dollars per million input and output tokens at Anthropic itself. */
        private val CLAUDE_PRICES = mapOf(
            "claude-opus-5-6" to (4.0 to 20.0),
            "claude-sonnet-5-6" to (2.0 to 10.0),
            "claude-haiku-5-5" to (0.1 to 0.5),
        )

        fun fromName(name: String?): AiService = entries.firstOrNull { it.name == name } ?: CUSTOM

        fun dollars(service: AiService, model: String, input: Long, output: Long): Double {
            val (inputPrice, outputPrice) = CLAUDE_PRICES[model].takeIf { service == CLAUDE } ?: return 0.0
            return (input * inputPrice + output * outputPrice) / 1e6
        }

        /** Carries over what was entered in versions up to 1.4.0, which knew Claude and one other service. */
        fun migrate(old: Map<String, *>): Map<String, String> {
            fun text(name: String) = (old[name] as? String).orEmpty()
            val claudeModel = mapOf("OPUS" to "claude-opus-5-6", "SONNET" to "claude-sonnet-5-6", "HAIKU" to "claude-haiku-5-5")
            val usedClaude = old["use_claude"] as? Boolean ?: text("cloud_url").isBlank()
            return buildMap {
                put("ai_service", (if (usedClaude) CLAUDE else CUSTOM).name)
                put("ai_url", text("cloud_url"))
                put("ai_key_CUSTOM", text("cloud_key"))
                put("ai_model_CUSTOM", text("cloud_model"))
                put("ai_key_CLAUDE", text("claude_key"))
                // Without a choice, those versions used Opus; keep that only for people who had set it up.
                val chosen = text("claude_model").ifEmpty { if (text("claude_key").isEmpty()) "HAIKU" else "OPUS" }
                put("ai_model_CLAUDE", claudeModel[chosen] ?: CLAUDE.defaultModel)
            }
        }
    }
}
