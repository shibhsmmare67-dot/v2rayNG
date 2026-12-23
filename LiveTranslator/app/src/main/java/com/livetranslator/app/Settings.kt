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

    init {
        if (!prefs.contains("ai_service")) {
            val values = AiService.migrate(prefs.all)
            prefs.edit { values.forEach { (key, value) -> putString(key, value) } }
        }
    }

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

    /** Whether finished sentences are heard again by a more accurate model. */
    var preciseSpeech: Boolean
        get() = if (prefs.contains("precise_speech")) prefs.getBoolean("precise_speech", false) else plentyOfMemory
        set(value) = prefs.edit { putBoolean("precise_speech", value) }
    val preciseModel: AppModel? get() = lang.preciseModel.takeIf { preciseSpeech }

    /** Whether the large model also translates sentences while they are still being spoken. */
    var localDrafts: Boolean by flag("local_drafts", true)
    private val plentyOfMemory by lazy {
        val info = ActivityManager.MemoryInfo()
        context.applicationContext.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        info.totalMem >= MEMORY_FOR_LARGE_MODEL
    }
    var useCloud: Boolean by flag("cloud", false)

    var service: AiService
        get() = AiService.fromName(prefs.getString("ai_service", null))
        set(value) = prefs.edit { putString("ai_service", value.name) }

    /** Address of the custom service, as the user entered it. */
    var serviceUrl: String by text("ai_url")

    /** Key and model are kept for each service, so switching back and forth loses nothing. */
    var serviceKey: String
        get() = prefs.getString("ai_key_${service.name}", "").orEmpty()
        set(value) = prefs.edit { putString("ai_key_${service.name}", value) }
    var serviceModel: String
        get() = prefs.getString("ai_model_${service.name}", service.defaultModel).orEmpty()
        set(value) = prefs.edit { putString("ai_model_${service.name}", value) }

    /** Whether sentences are also translated online while they are still being spoken. */
    var liveDrafts: Boolean by flag("live_drafts", true)

    /** Caption text size in sp. */
    var textSize: Int by number("text_size", 17)

    /** Version of the notice about mainland China that the user has seen. */
    var noticeSeen: Int by number("notice_seen", 0)

    /** Colour of the captions, which also decides the colour of the glass. */
    var captionColor: CaptionColor
        get() = CaptionColor.fromName(prefs.getString("caption_color", null))
        set(value) = prefs.edit { putString("caption_color", value.name) }

    /** Size of the floating window in dp. */
    var overlayWidth: Int by number("overlay_width", DEFAULT_WIDTH)
    var overlayHeight: Int by number("overlay_height", DEFAULT_HEIGHT)

    /** How solid the floating window's glass is, in percent. */
    var overlayOpacity: Int by number("overlay_opacity", DEFAULT_OPACITY)

    /** Position of the floating window in pixels. */
    var overlayX: Int by number("overlay_x", 40)
    var overlayY: Int by number("overlay_y", 300)

    val cloudConfigured: Boolean
        get() = onlineTranslator() != null

    /**
     * The chosen online service, or null when it is switched off or not set up.
     * @param onAnswered called on a background thread after each answer
     */
    fun onlineTranslator(onAnswered: (Answered) -> Unit = {}): OnlineTranslator? {
        if (!useCloud) return null
        val service = service
        val model = serviceModel
        val endpoints = endpoints()
        // Only services at home work without a key.
        if (model.isBlank() || endpoints.isEmpty() || serviceKey.isBlank() && service != AiService.CUSTOM) return null
        return OnlineTranslator(endpoints, serviceKey, model, { rememberEndpoint(model, it) }) {
            addUsage(service, model, it)
            onAnswered(it)
        }
    }

    /** Where to look for the service: one place once it has been found. */
    fun endpoints(): List<Endpoint> {
        val all = service.endpoints(serviceUrl, serviceModel)
        if (all.size < 2) return all
        val found = prefs.getString(FOUND, null)
        return all.filter { found == signature(serviceModel, it) }.ifEmpty { all }
    }

    private fun rememberEndpoint(model: String, endpoint: Endpoint) =
        prefs.edit { putString(FOUND, signature(model, endpoint)) }

    /** Another model of the same relay may need another format. */
    private fun signature(model: String, endpoint: Endpoint) = "$model ${endpoint.format} ${endpoint.base}"

    fun forgetEndpoint() = prefs.edit { remove(FOUND) }

    /** Tokens used online since the last reset, and their list price as far as it is known. */
    val usage: Usage
        get() = Usage(
            prefs.getLong("usage_input", 0),
            prefs.getLong("usage_output", 0),
            prefs.getLong("usage_micro_dollars", 0) / 1e6,
        )

    // Requests finish on several threads, and several instances of this class exist.
    private fun addUsage(service: AiService, model: String, answered: Answered) = synchronized(Settings::class.java) {
        val now = usage
        prefs.edit {
            putLong("usage_input", now.input + answered.input)
            putLong("usage_output", now.output + answered.output)
            putLong("usage_micro_dollars", ((now.dollars + AiService.dollars(service, model, answered.input, answered.output)) * 1e6).roundToLong())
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
        listOf("text_size", "caption_color", "overlay_width", "overlay_height", "overlay_opacity", "overlay_x", "overlay_y").forEach(::remove)
    }

    /** Calls [onChange] on the main thread after every change until the result is closed. */
    fun observe(onChange: () -> Unit): AutoCloseable {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            // Counted after every sentence; nothing on screen has to react to it.
            if (key?.startsWith("usage_") != true && key != FOUND) onChange()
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
        /** Which of several possible endpoints answered. */
        private const val FOUND = "ai_found"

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
