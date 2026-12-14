package com.c2cwl.mycstore

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

private const val SEGMENT_STALL_LIMIT = 10
private const val MAX_STALLS = 30

internal fun networkRetryDelaySeconds(stalls: Int) = 10L * stalls.coerceIn(1, MAX_STALLS)

internal fun canExpediteDownload(state: String, error: String) =
    state == "retry" && (error == "network" || error.isEmpty())

internal fun downloadNetworkError(e: Exception) =
    e is IOException && e !is Problem

internal fun limitDelaySeconds(stalls: Int, waitMillis: Long): Long {
    val bounded = waitMillis.coerceIn(0L, 6 * 3600_000L)
    return maxOf(networkRetryDelaySeconds(stalls), (bounded + 999) / 1000)
}

internal fun segmentStalls(previous: Int, advanced: Boolean) = if (advanced) 0 else previous + 1

internal fun segmentRetryDelay(stalls: Int): Long? =
    if (stalls >= SEGMENT_STALL_LIMIT) null else (250L shl (stalls - 1).coerceAtLeast(0)).coerceAtMost(30_000L)

internal data class DownloadRetry(val bytes: Long, val progressAt: Long, val stalls: Int = 0) {
    fun failedAttempt(received: Long, time: Long): DownloadRetry =
        if (received > bytes) DownloadRetry(received, time)
        else DownloadRetry(received, minOf(progressAt, time), stalls.coerceAtMost(MAX_STALLS - 1) + 1)

    fun shouldRetry(error: Exception, attempt: Int): Boolean =
        downloadNetworkError(error) || retryable(error, attempt)
}

internal class RetryFile(private val file: File) {
    private val temp = File(file.parentFile, "${file.nameWithoutExtension}.retrytmp")

    fun begin(files: List<File>, time: Long): DownloadRetry {
        val saved = read()
        val bytes = files.sumOf { it.length() }
        if (saved == null) return DownloadRetry(bytes, time).also(::save)
        if (saved.bytes == bytes) return saved
        // A stopped worker can leave newer bytes than its last retry record.
        val updated = if (bytes > saved.bytes) {
            val written = files.maxOf { it.lastModified() }
            DownloadRetry(bytes, written.takeIf { it in 1..time } ?: time)
        } else saved.copy(bytes = bytes)
        save(updated)
        return updated
    }

    fun read(): DownloadRetry? = try {
        val fields = file.readText().split(' ')
        val bytes = fields.getOrNull(0)?.toLongOrNull()
        val time = fields.getOrNull(1)?.toLongOrNull()
        val stalls = fields.getOrNull(2)?.toIntOrNull()
        if (bytes != null && bytes >= 0 && time != null && time > 0 && stalls != null && stalls in 0..MAX_STALLS)
            DownloadRetry(bytes, time, stalls) else null
    } catch (_: IOException) { null }

    fun save(state: DownloadRetry) {
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(temp).use {
                it.write("${state.bytes} ${state.progressAt} ${state.stalls}".toByteArray())
                it.fd.sync()
            }
            if (!temp.renameTo(file)) temp.delete()
        } catch (_: IOException) {
            // A full disk must not mask the original download error.
            temp.delete()
        }
    }

    fun clear() {
        file.delete()
        temp.delete()
    }
}
