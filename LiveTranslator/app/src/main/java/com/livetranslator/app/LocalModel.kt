package com.livetranslator.app

import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Tencent's Hy-MT3 translation model, running on this phone. It handles one sentence at a time, on
 * a thread of its own, and starts loading at once.
 * @param processorLibraries variants of the calculation library; the fastest usable one is taken
 */
class LocalModel(
    private val file: File,
    private val processorLibraries: List<String> = PROCESSOR_LIBRARIES,
    private val loadLibraries: () -> Unit = { System.loadLibrary("localtranslator") },
) : AutoCloseable {
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "local-model") }
    private val lock = Any()
    private var handle = 0L
    private var closed = false
    private var listener: (String) -> Unit = {}

    /** The request the engine is busy with; only that one may be interrupted. */
    private var current: Any? = null

    /** How long the last complete translation took, or null before the first one. */
    @Volatile
    var lastMillis: Long? = null
        private set

    init {
        thread.execute {
            try {
                loadLibraries()
                handle = open(file.path.toByteArray(), processorLibraries.toTypedArray(), threads())
                if (handle == 0L) Log.e("Cannot open translation model", IOException("Model or processor not supported"))
            } catch (e: LinkageError) {
                Log.e("Cannot load translation engine", e)
            }
        }
    }

    /**
     * Cancelling stops the calculation, so the next sentence can start.
     * @param onProgress called on the model's thread with everything translated so far
     */
    suspend fun translate(text: String, context: List<Exchange>, onProgress: (String) -> Unit = {}): String =
        suspendCancellableCoroutine { result ->
            val request = Any()
            result.invokeOnCancellation {
                synchronized(lock) { if (current === request) setCancelled(handle, true) }
            }
            val task = Runnable {
                if (!result.isActive) return@Runnable
                if (handle == 0L) {
                    result.resumeWithException(IOException("Translation model is not loaded"))
                    return@Runnable
                }
                synchronized(lock) {
                    setCancelled(handle, false)
                    current = request
                }
                // Cancelled between the first check and the lines above.
                if (!result.isActive) return@Runnable
                listener = onProgress
                val started = System.nanoTime()
                val translation = run(handle, LocalPrompt.of(text, context).toByteArray())?.toString(Charsets.UTF_8)?.trim()
                synchronized(lock) { current = null }
                if (translation.isNullOrEmpty()) {
                    if (result.isActive) result.resumeWithException(IOException("No translation"))
                } else {
                    lastMillis = (System.nanoTime() - started) / 1_000_000
                    result.resume(translation) { _, _, _ -> }
                }
            }
            synchronized(lock) {
                if (closed) result.resumeWithException(IOException("Translation model is closed")) else thread.execute(task)
            }
        }

    /** Returns at once; memory is freed as soon as the current sentence has been stopped. */
    override fun close() = synchronized(lock) {
        if (closed) return
        closed = true
        if (current != null) setCancelled(handle, true)
        thread.execute { if (handle != 0L) close(handle) }
        thread.shutdown()
    }

    /** Called by the engine. */
    @Suppress("unused")
    private fun onText(soFar: ByteArray) = listener(soFar.toString(Charsets.UTF_8).trimStart())

    /** Returns 0 when the file or the processor cannot be used. */
    private external fun open(path: ByteArray, libraries: Array<String>, threads: Int): Long

    /** Returns null when it was cancelled or failed. */
    private external fun run(handle: Long, prompt: ByteArray): ByteArray?
    private external fun setCancelled(handle: Long, cancelled: Boolean)
    private external fun close(handle: Long)

    companion object {
        // Phones pair a few fast cores with slow ones; waiting for the slow ones costs more than they add.
        private fun threads() = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

        val PROCESSOR_LIBRARIES = listOf("armv8.0_1", "armv8.2_1", "armv8.2_2", "armv8.6_1", "armv9.0_1", "armv9.2_1", "armv9.2_2")
            .map { "libggml-cpu-android_$it.so" }
    }
}

/** Instructions in the form the model was trained on. */
object LocalPrompt {
    private const val CONTEXT_LINES = 2
    private const val MAX_CONTEXT = 160
    private const val MAX_TEXT = 400

    /** Livestream words that the model otherwise takes literally. */
    private val terms = listOf(
        "スパチャ" to "打赏",
        "メンバーシップ" to "会员",
        "슈퍼챗" to "打赏",
        "슈챗" to "打赏",
        "별풍선" to "打赏",
        "컴백" to "回归",
        "chat" to "大家",
        "the sub" to "订阅",
        "subs" to "订阅",
        "superchat" to "打赏",
        "the boss" to "首领",
    )

    fun of(text: String, context: List<Exchange>): String {
        val sentence = text.take(MAX_TEXT)
        val before = context.takeLast(CONTEXT_LINES).joinToString("\n") { it.source }.takeLast(MAX_CONTEXT)
        val known = terms.filter { (word, _) -> contains(sentence, word) }
        return buildString {
            if (known.isNotEmpty()) {
                append("参考下面的翻译：\n")
                known.forEach { (word, meaning) -> append("$word 翻译成 $meaning\n") }
                append('\n')
            }
            if (before.isEmpty()) {
                append("将以下文本翻译为简体中文，注意只需要输出翻译后的结果，不要额外解释：\n\n")
            } else {
                append("【背景信息】\n$before\n\n请结合背景信息将以下文本翻译为简体中文。\n\n【待翻译文本】\n")
            }
            append(sentence)
        }
    }

    // English words must match as a whole: "chat" is not in "chateau".
    private fun contains(text: String, word: String): Boolean =
        if (word[0] < '\u0080') Regex("\\b${Regex.escape(word)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) else word in text
}
