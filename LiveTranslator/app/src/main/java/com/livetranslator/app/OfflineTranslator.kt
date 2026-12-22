package com.livetranslator.app

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await

/** On-device translation into Simplified Chinese. Use from the main thread. */
class OfflineTranslator : AutoCloseable {
    private val translators = HashMap<String, Translator>()

    suspend fun translate(text: String, lang: String): String {
        if (lang !in SUPPORTED) return text // Chinese speech needs no translation.
        return translators.getOrPut(lang) {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(lang)
                    .setTargetLanguage(TranslateLanguage.CHINESE)
                    .build(),
            )
        }.translate(text).await()
    }

    override fun close() {
        translators.values.forEach(Translator::close)
        translators.clear()
    }

    companion object {
        val SUPPORTED = setOf("en", "ko", "ja", "th")

        // English is built into ML Kit and never needs a download.
        private fun models(langs: Set<String>) =
            (langs + TranslateLanguage.CHINESE - TranslateLanguage.ENGLISH)
                .map { TranslateRemoteModel.Builder(it).build() }

        suspend fun isReady(langs: Set<String>): Boolean {
            val manager = RemoteModelManager.getInstance()
            return models(langs).all { manager.isModelDownloaded(it).await() }
        }

        suspend fun download(langs: Set<String>) {
            val manager = RemoteModelManager.getInstance()
            models(langs).forEach { manager.download(it, DownloadConditions.Builder().build()).await() }
        }
    }
}
