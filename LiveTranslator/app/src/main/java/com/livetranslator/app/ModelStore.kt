package com.livetranslator.app

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Stores models under [root] and downloads missing ones, resuming partial files.
 * @param sources where to find a file, best first
 * @param stallMillis how long a source may deliver next to nothing before the next one is tried
 */
class ModelStore(
    private val root: File,
    private val stallMillis: Int = 20_000,
    private val sources: (AppModel, ModelFile) -> List<String> = Companion::publicSources,
) {
    /** Around the first use of the more accurate speech models, which are the most demanding ones. */
    val preciseGuard = CrashGuard(File(root, "precise.trying"))

    fun directory(model: AppModel) = File(root, model.name.lowercase())

    /** Files only get their final name after their hash was checked, so the size is enough here. */
    fun isReady(model: AppModel): Boolean =
        model.files.all { File(directory(model), it.name).length() == it.finalBytes }

    /** Also removes a download that was not finished. */
    fun delete(model: AppModel): Boolean = directory(model).deleteRecursively()

    fun takesSpace(model: AppModel): Boolean = directory(model).list()?.isNotEmpty() == true

    suspend fun download(model: AppModel, onProgress: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val dir = directory(model)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create $dir")
        var finished = 0L
        for (file in model.files) {
            if (File(dir, file.name).length() != file.finalBytes) {
                downloadFromAnySource(model, file, dir) { onProgress(finished + it) }
            }
            finished += file.bytes
            onProgress(finished)
        }
    }

    private suspend fun downloadFromAnySource(
        model: AppModel,
        file: ModelFile,
        dir: File,
        onProgress: (Long) -> Unit,
    ) {
        var failure: IOException? = null
        val part = File(dir, file.name + ".part")
        val sources = sources(model, file)
        for ((index, source) in sources.withIndex()) {
            try {
                // Slow is better than nothing, so the last source may take its time.
                fetchPersistently(URL(source), part, file.bytes, patient = index == sources.lastIndex, onProgress)
                if (sha256(part) != file.sha256) {
                    part.delete()
                    throw IOException("Checksum mismatch for ${file.name} from $source")
                }
                part.appendBytes(file.addition)
                if (!part.renameTo(File(dir, file.name))) throw IOException("Cannot save ${file.name}")
                return
            } catch (e: IOException) {
                failure?.let(e::addSuppressed)
                failure = e
            }
        }
        throw failure ?: IOException("No download source")
    }

    /** Continues after interruptions for as long as each attempt gets noticeably further. */
    private suspend fun fetchPersistently(url: URL, part: File, expected: Long, patient: Boolean, onProgress: (Long) -> Unit) {
        while (true) {
            val before = part.length()
            try {
                return fetch(url, part, expected, patient, onProgress)
            } catch (e: TooSlow) {
                throw e
            } catch (e: IOException) {
                if (part.length() - before < WORTHWHILE_BYTES) throw e
            }
        }
    }

    private class TooSlow(message: String) : IOException(message)

    private suspend fun fetch(url: URL, part: File, expected: Long, patient: Boolean, onProgress: (Long) -> Unit) {
        if (part.length() > expected) part.delete()
        val existing = part.length()
        if (existing == expected) return
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = stallMillis
            if (existing > 0) connection.setRequestProperty("Range", "bytes=$existing-")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("HTTP $code from ${url.host}")
            }
            // ModelScope answers with the rest of small files, but calls it the whole.
            val append = code == HttpURLConnection.HTTP_PARTIAL ||
                connection.getHeaderField("Content-Range")?.startsWith("bytes $existing-") == true
            var done = if (append) existing else 0L
            connection.inputStream.use { input ->
                java.io.FileOutputStream(part, append).use { output ->
                    val buffer = ByteArray(1 shl 16)
                    var checked = System.nanoTime()
                    var doneThen = done
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        if (done > expected) throw IOException("Unexpected size from ${url.host}")
                        onProgress(done)
                        val now = System.nanoTime()
                        if (!patient && now - checked > stallMillis * 1_000_000L) {
                            if (done - doneThen < WORTHWHILE_BYTES && done < expected) throw TooSlow("${url.host} is too slow")
                            checked = now
                            doneThen = done
                        }
                    }
                }
            }
            if (done != expected) throw IOException("Download interrupted at $done of $expected bytes")
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val WORTHWHILE_BYTES = 1_000_000L

        /** ModelScope comes first because the others hang rather than fail in mainland China. */
        fun publicSources(model: AppModel, file: ModelFile): List<String> =
            model.modelScope.map { "https://www.modelscope.cn/models/$it/resolve/master/${file.modelScopeName}" } +
                listOf("https://huggingface.co", "https://hf-mirror.com").map {
                    "$it/${model.repository}/resolve/${model.revision}/${file.remoteFolder}${file.name}"
                }
    }
}
