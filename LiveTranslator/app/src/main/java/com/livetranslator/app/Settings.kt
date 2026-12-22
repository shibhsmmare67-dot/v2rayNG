package com.livetranslator.app

import android.content.Context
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
    var textSize: Int by number("text_size", 18)
    var overlayY: Int by number("overlay_y", 300)

    val cloudConfigured: Boolean
        get() = useCloud && cloudUrl.startsWith("https://") && cloudModel.isNotBlank()

    private fun flag(key: String, default: Boolean) = Pref({ prefs.getBoolean(key, default) }) { v -> prefs.edit { putBoolean(key, v) } }
    private fun text(key: String) = Pref({ prefs.getString(key, "").orEmpty() }) { v -> prefs.edit { putString(key, v) } }
    private fun number(key: String, default: Int) = Pref({ prefs.getInt(key, default) }) { v -> prefs.edit { putInt(key, v) } }

    private class Pref<T>(private val read: () -> T, private val write: (T) -> Unit) {
        operator fun getValue(owner: Any?, property: Any?): T = read()
        operator fun setValue(owner: Any?, property: Any?, value: T) = write(value)
    }
}
