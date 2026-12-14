package com.c2cwl.mycstore

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest

private class RangeUnavailable : Exception()

// Query strings on release CDNs can contain expiring credentials. Do not persist them.
private fun HttpURLConnection.resourceKey(): String {
    val u = url
    val stable = "${u.protocol}://${u.host}:${if (u.port == -1) u.defaultPort else u.port}${u.path}"
    return MessageDigest.getInstance("SHA-256").digest(stable.toByteArray()).hex()
}

private fun HttpURLConnection.matches(first: Long, last: Long, total: Long): Boolean {
    val encoding = getHeaderField("Content-Encoding")
    val length = contentLengthLong
    return responseCode == 206 && (encoding == null || encoding.equals("identity", true)) &&
        getHeaderField("Content-Range") == "bytes $first-$last/$total" &&
        (length < 0 || length == last - first + 1)
}

// Every segment has its own bounded file, so cancellation or process death preserves work
// without ever making a sparse/composite file visible to APK validation.
internal suspend fun parallelPayload(
    dir: File,
    target: File,
    total: Long,
    progress: suspend (Int) -> Unit,
    bytesProgress: (Long, Long) -> Unit = { _, _ -> },
    count: Int = segmentCount(total),
    digest: String? = null,
    report: suspend (Long, Long, List<Float>) -> Unit = { _, _, _ -> },
    open: suspend (first: Long, last: Long, validator: String) -> HttpURLConnection
): Boolean {
    if (total !in 2 * MIB..MAX_BYTES || count !in 2..8 || total / count < MIB) return false
    fun fallback(): Boolean {
        if (!dir.deleteRecursively()) throw IOException("discard segments")
        return false
    }
    val probe = open(0, 0, "")
    val (tag, modified, resource) = try {
        if (!probe.matches(0, 0, total)) return fallback()
        val raw = probe.getHeaderField("ETag").orEmpty()
        val tag = raw.takeIf(::strong).orEmpty()
        val modified = probe.getHeaderField("Last-Modified").orEmpty()
        // A weak validator alone cannot establish byte-for-byte identity.
        if (raw.isNotEmpty() && tag.isEmpty() && modified.isEmpty() && digest == null) return fallback()
        Triple(tag, modified, probe.resourceKey())
    } finally { probe.disconnect() }

    val ranges = segmentRanges(total, count)
    val manifest = File(dir, "checkpoint")
    val expected = "$total\n$tag\n$modified\n$resource\n" + ranges.joinToString("\n")
    if (!manifest.isFile || manifest.readText() != expected) {
        if (!dir.deleteRecursively()) throw IOException("old segments")
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("segments")
        val temp = File(dir, "checkpoint.tmp")
        FileOutputStream(temp).use {
            it.write(expected.toByteArray())
            it.fd.sync()
        }
        if (!temp.renameTo(manifest)) throw IOException("segment checkpoint")
    }
    val files = List(count) { File(dir, "$it.part") }
    // The file sizes are the durable offsets, including writes since the last UI sample.
    val have = LongArray(count) { files[it].length() }
    if (ranges.indices.any { have[it] > ranges[it].last - ranges[it].first + 1 }) return fallback()
    val joined = File(dir, "joined.apk")
    if (joined.exists() && !joined.delete()) throw IOException("incomplete segment assembly")
    // Joining uses additional space until the final rename; small storage falls back to streaming.
    if (dir.usableSpace < total * 2 - have.sum()) return fallback()
    val gate = Mutex()
    var percent = -1
    var lastUpdate = 0L
    suspend fun update(index: Int = -1, bytes: Long = 0L) = gate.withLock {
        if (index >= 0) have[index] += bytes
        val received = have.sum()
        val next = (received * 100 / total).toInt().coerceAtMost(99)
        val now = System.nanoTime()
        if (percent < 0 || now - lastUpdate >= 400_000_000L) {
            report(received, total, ranges.mapIndexed { i, range ->
                have[i].toFloat() / (range.last - range.first + 1)
            })
            progress(next)
            bytesProgress(received, total)
            percent = next
            lastUpdate = now
        }
    }
    update()
    try {
        coroutineScope {
            files.mapIndexed { i, part -> async(Dispatchers.IO) {
                val last = ranges[i].last
                var stalls = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val first = ranges[i].first + part.length()
                    if (first > last) return@async
                    try {
                        val conn = open(first, last, tag)
                        try {
                            if (!conn.matches(first, last, total) || conn.getHeaderField("ETag").orEmpty().takeIf(::strong).orEmpty() != tag ||
                                conn.getHeaderField("Last-Modified").orEmpty() != modified ||
                                conn.resourceKey() != resource) throw RangeUnavailable()
                            FileOutputStream(part, true).use { out ->
                                conn.inputStream.use { input ->
                                    val buffer = ByteArray(65536)
                                    var remaining = last - first + 1
                                    while (remaining > 0) {
                                        currentCoroutineContext().ensureActive()
                                        val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                                        if (count < 0) throw IOException("incomplete segment")
                                        if (count == 0) continue
                                        // A complete part on disk must already have passed the EOF check.
                                        if (remaining == count.toLong() && input.read() != -1) throw RangeUnavailable()
                                        out.write(buffer, 0, count)
                                        remaining -= count
                                        update(i, count.toLong())
                                    }
                                }
                                out.fd.sync()
                            }
                        } finally { conn.disconnect() }
                        return@async
                    } catch (e: IOException) {
                        if (!downloadNetworkError(e) || (e is Temporary && e.reason == "limit")) throw e
                        stalls = segmentStalls(stalls, ranges[i].first + part.length() > first)
                        delay(segmentRetryDelay(stalls) ?: throw e)
                    }
                }
            } }.awaitAll()
        }
    } catch (_: RangeUnavailable) {
        // Once a server returns an incompatible range do not mix segments and a full reply.
        return fallback()
    }

    target.parentFile?.mkdirs()
    try {
        FileOutputStream(joined).use { out ->
            val buffer = ByteArray(65536)
            for (part in files) part.inputStream().use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    out.write(buffer, 0, count)
                    update()
                }
            }
            out.fd.sync()
        }
        if (joined.length() != total || !joined.renameTo(target)) throw IOException("segment commit")
        dir.deleteRecursively()
        report(total, total, List(count) { 1f })
        progress(100)
        bytesProgress(total, total)
    } finally { joined.delete() }
    return true
}
