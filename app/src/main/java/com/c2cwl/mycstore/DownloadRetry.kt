package com.c2cwl.mycstore

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

private const val STALL_LIMIT = 10
private const val STALL_MS = 30 * 60_000L

internal fun downloadNetworkError(e: Exception) =
    e is IOException && e !is Problem && !(e is Temporary && e.reason == "limit")

internal fun segmentStalls(previous: Int, advanced: Boolean) = if (advanced) 0 else previous + 1

internal fun segmentRetryDelay(stalls: Int): Long? =
    if (stalls >= STALL_LIMIT) null else (250L shl (stalls - 1).coerceAtLeast(0)).coerceAtMost(30_000L)

internal data class DownloadRetry(val bytes: Long, val progressAt: Long, val stalls: Int = 0) {
    fun failedAttempt(received: Long, time: Long): DownloadRetry =
        if (received > bytes) DownloadRetry(received, time)
        else DownloadRetry(received, minOf(progressAt, time), stalls + 1)

    fun shouldRetry(error: Exception, attempt: Int, time: Long): Boolean =
        if (downloadNetworkError(error)) stalls < STALL_LIMIT && time - progressAt < STALL_MS
        else retryable(error, attempt)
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
        if (bytes != null && bytes >= 0 && time != null && time > 0 && stalls != null && stalls in 0..STALL_LIMIT)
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
