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
    private val conversation = Conversation()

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
                val cores = Cores.fast()
                handle = open(file.path.toByteArray(), processorLibraries.toTypedArray(), cores.toIntArray(), Cores.threads(cores.size))
                if (handle == 0L) Log.e("Cannot open translation model", IOException("Model or processor not supported"))
            } catch (e: LinkageError) {
                Log.e("Cannot load translation engine", e)
            }
        }
    }

    /**
     * Cancelling stops the calculation, so the next sentence can start.
     * @param isFinal whether the sentence is complete and later ones may refer to it
     * @param onProgress called on the model's thread with everything translated so far
     */
    suspend fun translate(text: String, isFinal: Boolean = true, onProgress: (String) -> Unit = {}): String =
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
                val translation = conversation.translate(text, isFinal) { turns, guess ->
                    if (!result.isActive) return@translate null
                    run(handle, turns.map(String::toByteArray).toTypedArray(), guess.toByteArray())?.toString(Charsets.UTF_8)?.trim()
                }
                synchronized(lock) { current = null }
                if (translation == null) {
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
    private external fun open(path: ByteArray, libraries: Array<String>, cores: IntArray, threads: Int): Long

    /**
     * Returns null when it was cancelled or failed.
     * @param turns questions and answers in turn, ending with the question to answer
     * @param guess what the answer probably starts with; only affects speed
     */
    private external fun run(handle: Long, turns: Array<ByteArray>, guess: ByteArray): ByteArray?
    private external fun setCancelled(handle: Long, cancelled: Boolean)
    private external fun close(handle: Long)

    companion object {
        val PROCESSOR_LIBRARIES = listOf("armv8.0_1", "armv8.2_1", "armv8.2_2", "armv8.6_1", "armv9.0_1", "armv9.2_1", "armv9.2_2")
            .map { "libggml-cpu-android_$it.so" }
    }
}

/** Which processor cores to use. Phones pair a few fast ones with slow, frugal ones. */
object Cores {
    /** Numbers of the cores that are not in the slowest group; empty when that is unknown. */
    fun fast(root: File = File("/sys/devices/system/cpu")): List<Int> {
        val speeds = (0 until Runtime.getRuntime().availableProcessors()).associateWith {
            try {
                File(root, "cpu$it/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            } catch (_: IOException) {
                return emptyList()
            } catch (_: NumberFormatException) {
                return emptyList()
            }
        }
        val slowest = speeds.values.min()
        return speeds.filterValues { it > slowest }.keys.toList()
    }

    /** Leaves two fast cores to speech recognition and the livestream itself. */
    fun threads(fast: Int): Int = if (fast == 0) 3 else (fast - 2).coerceIn(2, 4)
}

/**
 * Keeps the last sentences, so that the model understands what is being talked about. It works on
 * one growing conversation, of which the engine only has to compute what is new. Not thread safe.
 */
class Conversation {
    private val turns = ArrayDeque<String>()
    private var lastText = ""
    private var lastTranslation = ""

    /** @param ask answers turns, given a guess, or returns null when interrupted or impossible */
    fun translate(text: String, isFinal: Boolean, ask: (turns: List<String>, guess: String) -> String?): String? {
        val sentence = text.take(MAX_TEXT)
        // The end of a sentence often brings no new words.
        var answer = lastTranslation.takeIf { lastText == sentence }
        if (answer == null) {
            val guess = if (sameSentence(lastText, sentence)) lastTranslation else ""
            answer = ask(turns + question(sentence, turns.isEmpty()), guess)?.takeIf { isTranslation(it) }
            if (answer == null) {
                // Earlier sentences can also lead astray; try once more without them.
                if (turns.isEmpty()) return null
                turns.clear()
                answer = ask(listOf(question(sentence, true)), "")?.takeIf { isTranslation(it) } ?: return null
            }
        }
        lastText = sentence
        lastTranslation = answer
        if (isFinal) {
            // Dropping several at once keeps the beginning unchanged most of the time.
            if (turns.size >= 2 * MAX_SENTENCES) repeat(2 * (MAX_SENTENCES - KEPT_SENTENCES)) { turns.removeFirst() }
            if (turns.isNotEmpty() && INSTRUCTION !in turns.first()) turns[0] = INSTRUCTION + turns[0]
            turns += question(sentence, turns.isEmpty())
            turns += answer
        }
        return answer
    }

    private fun sameSentence(old: String, new: String) = old.isNotEmpty() && old.commonPrefixWith(new).length * 2 >= old.length

    /** The model sometimes just repeats what it cannot translate. */
    private fun isTranslation(answer: String) =
        answer.isNotEmpty() && answer.none { it in '가'..'힣' || it in 'ぁ'..'ヺ' || it in 'ก'..'๛' }

    private fun question(sentence: String, first: Boolean) = buildString {
        val known = TERMS.filter { (word, _) -> contains(sentence, word) }
        if (known.isNotEmpty()) {
            append("参考下面的翻译：\n")
            known.forEach { (word, meaning) -> append("$word 翻译成 $meaning\n") }
            append('\n')
        }
        if (first || known.isNotEmpty()) append(INSTRUCTION)
        append(sentence)
    }

    // English words must match as a whole: "chat" is not in "chateau".
    private fun contains(text: String, word: String): Boolean =
        if (word[0] < '\u0080') Regex("\\b${Regex.escape(word)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) else word in text

    private companion object {
        const val INSTRUCTION = "将以下文本翻译为简体中文，注意只需要输出翻译后的结果，不要额外解释：\n\n"
        const val MAX_SENTENCES = 8
        const val KEPT_SENTENCES = 3
        const val MAX_TEXT = 400

        /** Livestream words that the model otherwise takes literally. */
        val TERMS = listOf(
            "スパチャ" to "打赏",
            "メンバーシップ" to "会员",
            "슈퍼챗" to "打赏",
            "슈챗" to "打赏",
            "별풍선" to "打赏",
            "컴백" to "回归",
            "안무" to "编舞",
            "chat" to "大家",
            "the sub" to "订阅",
            "subs" to "订阅",
            "superchat" to "打赏",
            "the boss" to "首领",
        )
    }
}
