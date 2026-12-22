package com.livetranslator.app

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Speech(val percent: Int) : DownloadState
    data object Translation : DownloadState
    data object SpeechFailed : DownloadState
    data object TranslationFailed : DownloadState
}

/** Downloads models. Lives as long as the process, so leaving the screen does not cancel it. */
object ModelDownloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mutableState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = mutableState.asStateFlow()
    private var job: Job? = null

    fun start(context: Context, lang: SourceLang) {
        if (job?.isActive == true) return
        val store = CaptionService.modelStore(context.applicationContext)
        job = scope.launch {
            mutableState.value = DownloadState.Speech(0)
            val speech = attempt("speech model ${lang.speechModel}") {
                store.download(lang.speechModel) { done ->
                    mutableState.value = DownloadState.Speech((done * 100 / lang.speechModel.totalBytes).toInt())
                }
            }
            if (!speech) {
                mutableState.value = DownloadState.SpeechFailed
                return@launch
            }
            mutableState.value = DownloadState.Translation
            val translation = attempt("translation models") { OfflineTranslator.download(lang.translateCodes) }
            mutableState.value = if (translation) DownloadState.Idle else DownloadState.TranslationFailed
        }
    }

    private suspend fun attempt(what: String, block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("Cannot download $what", e)
        false
    }
}
