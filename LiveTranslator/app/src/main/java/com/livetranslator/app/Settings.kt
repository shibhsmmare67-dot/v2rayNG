package com.livetranslator.app

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlin.math.roundToLong

data class Usage(val input: Long, val output: Long, val dollars: Double)

/** User preferences. */
class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var lang: SourceLang
        get() = SourceLang.fromName(prefs.getString("lang", null))
        set(value) = prefs.edit { putString("lang", value.name) }
    var useMicrophone: Boolean by flag("microphone", false)
    var bilingual: Boolean by flag("bilingual", true)
    var speak: Boolean by flag("speak", false)
    var saveHistory: Boolean by flag("save_history", true)
    /** The app is either white or black. */
    var dark: Boolean by flag("dark", false)

    /** Whether to translate with the large model on this phone, which small phones have no room for. */
    var largeModel: Boolean
        get() = if (prefs.contains("large_model")) prefs.getBoolean("large_model", false) else plentyOfMemory
        set(value) = prefs.edit { putBoolean("large_model", value) }

    /** Whether the large model also translates sentences while they are still being spoken. */
    var localDrafts: Boolean by flag("local_drafts", true)
    private val plentyOfMemory by lazy {
        val info = ActivityManager.MemoryInfo()
        context.applicationContext.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        info.totalMem >= MEMORY_FOR_LARGE_MODEL
    }
    var useCloud: Boolean by flag("cloud", false)

    /** Claude, or else a service given by address. Those who set one up before keep it. */
    var useClaude: Boolean
        get() = prefs.getBoolean("use_claude", cloudUrl.isBlank())
        set(value) = prefs.edit { putBoolean("use_claude", value) }
    var claudeKey: String by text("claude_key")
    var claudeModel: ClaudeModel
        get() = ClaudeModel.fromName(prefs.getString("claude_model", null))
        set(value) = prefs.edit { putString("claude_model", value.name) }

    /** Whether sentences are also translated online while they are still being spoken. */
    var liveDrafts: Boolean by flag("live_drafts", true)
    var cloudUrl: String by text("cloud_url")
    var cloudKey: String by text("cloud_key")
    var cloudModel: String by text("cloud_model")

    /** Caption text size in sp. */
    var textSize: Int by number("text_size", 17)

    /** Size of the floating window in dp. */
    var overlayWidth: Int by number("overlay_width", DEFAULT_WIDTH)
    var overlayHeight: Int by number("overlay_height", DEFAULT_HEIGHT)

    /** Percentage of white in the floating window's glass. */
    var overlayOpacity: Int by number("overlay_opacity", DEFAULT_OPACITY)

    /** Position of the floating window in pixels. */
    var overlayX: Int by number("overlay_x", 40)
    var overlayY: Int by number("overlay_y", 300)

    val cloudConfigured: Boolean
        get() = onlineTranslator() != null

    /** The chosen online service, or null when it is switched off or not set up. */
    fun onlineTranslator(): OnlineTranslator? = when {
        !useCloud -> null
        useClaude -> if (claudeKey.isBlank()) null else claude(claudeModel)
        cloudUrl.startsWith("https://") && cloudModel.isNotBlank() -> CompatibleTranslator(cloudUrl, cloudKey, cloudModel)
        else -> null
    }

    private fun claude(model: ClaudeModel) = ClaudeTranslator(claudeKey, model) { input, output -> addUsage(model, input, output) }

    /** Tokens used by Claude and their list price in US dollars since the last reset. */
    val claudeUsage: Usage
        get() = Usage(
            prefs.getLong("usage_input", 0),
            prefs.getLong("usage_output", 0),
            prefs.getLong("usage_micro_dollars", 0) / 1e6,
        )

    // Requests finish on several threads, and several instances of this class exist.
    private fun addUsage(model: ClaudeModel, input: Long, output: Long) = synchronized(Settings::class.java) {
        val now = claudeUsage
        prefs.edit {
            putLong("usage_input", now.input + input)
            putLong("usage_output", now.output + output)
            putLong("usage_micro_dollars", ((now.dollars + model.cost(input, output)) * 1e6).roundToLong())
        }
    }

    fun resetUsage() = prefs.edit { listOf("usage_input", "usage_output", "usage_micro_dollars").forEach(::remove) }

    /** Saves everything at once, so observers never see a mix of old and new values. */
    fun saveOverlayBounds(x: Int, y: Int, width: Int, height: Int) = prefs.edit {
        putInt("overlay_x", x)
        putInt("overlay_y", y)
        putInt("overlay_width", width)
        putInt("overlay_height", height)
    }

    fun resetOverlay() = prefs.edit {
        listOf("text_size", "overlay_width", "overlay_height", "overlay_opacity", "overlay_x", "overlay_y").forEach(::remove)
    }

    /** Calls [onChange] on the main thread after every change until the result is closed. */
    fun observe(onChange: () -> Unit): AutoCloseable {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            // Counted after every sentence; nothing on screen has to react to it.
            if (key?.startsWith("usage_") != true) onChange()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return AutoCloseable { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun flag(key: String, default: Boolean) = Pref({ prefs.getBoolean(key, default) }) { v -> prefs.edit { putBoolean(key, v) } }
    private fun text(key: String) = Pref({ prefs.getString(key, "").orEmpty() }) { v -> prefs.edit { putString(key, v) } }
    private fun number(key: String, default: Int) = Pref({ prefs.getInt(key, default) }) { v -> prefs.edit { putInt(key, v) } }

    private class Pref<T>(private val read: () -> T, private val write: (T) -> Unit) {
        operator fun getValue(owner: Any?, property: Any?): T = read()
        operator fun setValue(owner: Any?, property: Any?, value: T) = write(value)
    }

    companion object {
        // Phones sold with 8 GB report a little over 7.
        private const val MEMORY_FOR_LARGE_MODEL = 6_500_000_000
        const val MIN_WIDTH = 170
        const val DEFAULT_WIDTH = 300
        const val MIN_HEIGHT = 90
        const val DEFAULT_HEIGHT = 200
        const val MAX_HEIGHT = 700
        const val MIN_TEXT = 11
        const val MAX_TEXT = 32
        const val MIN_OPACITY = 35
        const val DEFAULT_OPACITY = 70
    }
}
