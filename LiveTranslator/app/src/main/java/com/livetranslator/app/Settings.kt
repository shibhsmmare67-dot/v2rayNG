package com.livetranslator.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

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
    var useCloud: Boolean by flag("cloud", false)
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
        get() = useCloud && cloudUrl.startsWith("https://") && cloudModel.isNotBlank()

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
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange() }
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
        const val MIN_WIDTH = 170
        const val DEFAULT_WIDTH = 300
        const val MIN_HEIGHT = 90
        const val DEFAULT_HEIGHT = 150
        const val MAX_HEIGHT = 480
        const val MIN_TEXT = 11
        const val MAX_TEXT = 32
        const val MIN_OPACITY = 35
        const val DEFAULT_OPACITY = 70
    }
}
