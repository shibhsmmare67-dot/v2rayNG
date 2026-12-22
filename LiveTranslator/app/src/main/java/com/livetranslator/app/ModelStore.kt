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

/** Stores models under [root] and downloads missing ones, resuming partial files. */
class ModelStore(
    private val root: File,
    private val hosts: List<String> = listOf("https://huggingface.co", "https://hf-mirror.com"),
) {
    fun directory(model: AppModel) = File(root, model.name.lowercase())

    /** Files only get their final name after their hash was checked, so the size is enough here. */
    fun isReady(model: AppModel): Boolean =
        model.files.all { File(directory(model), it.name).length() == it.bytes }

    /** Also removes a download that was not finished. */
    fun delete(model: AppModel): Boolean = directory(model).deleteRecursively()

    fun takesSpace(model: AppModel): Boolean = directory(model).list()?.isNotEmpty() == true

    suspend fun download(model: AppModel, onProgress: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val dir = directory(model)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create $dir")
        var finished = 0L
        for (file in model.files) {
            if (File(dir, file.name).length() != file.bytes) {
                downloadFromAnyHost(model, file, dir) { onProgress(finished + it) }
            }
            finished += file.bytes
            onProgress(finished)
        }
    }

    private suspend fun downloadFromAnyHost(
        model: AppModel,
        file: ModelFile,
        dir: File,
        onProgress: (Long) -> Unit,
    ) {
        var failure: IOException? = null
        for (host in hosts) {
            try {
                val part = File(dir, file.name + ".part")
                fetch(URL("$host/${model.repository}/resolve/main/${file.remoteFolder}${file.name}"), part, file.bytes, onProgress)
                if (sha256(part) != file.sha256) {
                    part.delete()
                    throw IOException("Checksum mismatch for ${file.name} from $host")
                }
                if (!part.renameTo(File(dir, file.name))) throw IOException("Cannot save ${file.name}")
                return
            } catch (e: IOException) {
                failure?.let(e::addSuppressed)
                failure = e
            }
        }
        throw failure ?: IOException("No download host configured")
    }

    private suspend fun fetch(url: URL, part: File, expected: Long, onProgress: (Long) -> Unit) {
        if (part.length() > expected) part.delete()
        val existing = part.length()
        if (existing == expected) return
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 30_000
            if (existing > 0) connection.setRequestProperty("Range", "bytes=$existing-")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("HTTP $code from ${url.host}")
            }
            val append = code == HttpURLConnection.HTTP_PARTIAL
            var done = if (append) existing else 0L
            connection.inputStream.use { input ->
                java.io.FileOutputStream(part, append).use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        if (done > expected) throw IOException("Unexpected size from ${url.host}")
                        onProgress(done)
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
}
