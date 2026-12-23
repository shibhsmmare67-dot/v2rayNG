package com.livetranslator.app

import androidx.annotation.StringRes

/** Languages that can be recognised. [AUTO] distinguishes English, Korean and Japanese only. */
enum class SourceLang(
    /** Language code for the SenseVoice recogniser, or null when another model is used. */
    val senseVoiceCode: String?,
    /** BCP-47 code used for translation, or null when it depends on the recognised speech. */
    val translateCode: String?,
    @param:StringRes val label: Int,
    @param:StringRes val shortLabel: Int,
) {
    AUTO("auto", null, R.string.lang_auto, R.string.lang_auto_short),
    KOREAN(null, "ko", R.string.lang_ko, R.string.lang_ko_short),
    JAPANESE("ja", "ja", R.string.lang_ja, R.string.lang_ja_short),
    ENGLISH("en", "en", R.string.lang_en, R.string.lang_en_short),
    THAI(null, "th", R.string.lang_th, R.string.lang_th_short),
    THAI_VIDEO(null, "th", R.string.lang_th_video, R.string.lang_th_video_short);

    val speechModel: AppModel
        get() = when (this) {
            KOREAN -> AppModel.KOREAN
            THAI -> AppModel.THAI
            THAI_VIDEO -> AppModel.THAI_VIDEO
            else -> AppModel.SENSE_VOICE
        }

    /** Slower but more accurate, for finished sentences. It has to be told the language, so [AUTO] has none. */
    val preciseModel: AppModel?
        get() = when (this) {
            AUTO -> null
            KOREAN, JAPANESE, ENGLISH -> AppModel.PRECISE
            THAI, THAI_VIDEO -> AppModel.THAI_PRECISE
        }

    /** Every language that may need translating while this option is selected. */
    val translateCodes: Set<String>
        get() = translateCode?.let(::setOf) ?: setOf("en", "ko", "ja")

    fun next(): SourceLang = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromName(name: String?): SourceLang = entries.firstOrNull { it.name == name } ?: KOREAN
    }
}
