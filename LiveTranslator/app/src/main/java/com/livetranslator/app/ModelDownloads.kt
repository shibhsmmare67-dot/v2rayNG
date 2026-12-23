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
    /** The large translation model. */
    data class Large(val percent: Int) : DownloadState

    /** The more accurate speech model. */
    data class Precise(val percent: Int) : DownloadState

    /** The small translation models, which do not report progress. */
    data object Translation : DownloadState
    data object SpeechFailed : DownloadState
    data object LargeFailed : DownloadState
    data object TranslationFailed : DownloadState
    data object PreciseFailed : DownloadState
}

/** Downloads models. Lives as long as the process, so leaving the screen does not cancel it. */
object ModelDownloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mutableState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = mutableState.asStateFlow()
    private var job: Job? = null

    fun start(context: Context, settings: Settings) {
        if (job?.isActive == true) return
        val store = CaptionService.modelStore(context.applicationContext)
        val lang = settings.lang
        val large = settings.largeModel
        val precise = settings.preciseModel
        job = scope.launch { mutableState.value = download(store, lang, large, precise) }
    }

    /** Returns the state to end in. The most accurate model comes last, because everything works without it. */
    private suspend fun download(store: ModelStore, lang: SourceLang, large: Boolean, precise: AppModel?): DownloadState {
        if (!files(store, lang.speechModel, DownloadState::Speech)) return DownloadState.SpeechFailed
        if (large) {
            if (!files(store, AppModel.TRANSLATION, DownloadState::Large)) return DownloadState.LargeFailed
        } else {
            mutableState.value = DownloadState.Translation
            if (!attempt("translation models") { OfflineTranslator.download(lang.translateCodes) }) return DownloadState.TranslationFailed
        }
        if (precise != null && !files(store, precise, DownloadState::Precise)) return DownloadState.PreciseFailed
        return DownloadState.Idle
    }

    private suspend fun files(store: ModelStore, model: AppModel, state: (Int) -> DownloadState): Boolean {
        mutableState.value = state(0)
        return attempt("model $model") {
            store.download(model) { done -> mutableState.value = state((done * 100 / model.totalBytes).toInt()) }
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
