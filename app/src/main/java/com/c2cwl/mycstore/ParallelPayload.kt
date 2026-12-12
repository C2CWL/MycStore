package com.c2cwl.mycstore

import kotlinx.coroutines.Dispatchers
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

internal const val MIN_PARALLEL_BYTES = 16L * 1024 * 1024
private const val PARTS = 3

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
    open: suspend (first: Long, last: Long, validator: String) -> HttpURLConnection
): Boolean {
    if (total !in MIN_PARALLEL_BYTES..MAX_BYTES) return false
    val probe = open(0, 0, "")
    val (tag, resource) = try {
        val tag = probe.getHeaderField("ETag").orEmpty()
        if (!strong(tag) || !probe.matches(0, 0, total)) return false
        tag to probe.resourceKey()
    } finally { probe.disconnect() }

    val manifest = File(dir, "checkpoint")
    val expected = "$total\n$tag\n$resource\n"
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
    val starts = LongArray(PARTS + 1) { total * it / PARTS }
    val files = List(PARTS) { File(dir, "$it.part") }
    val have = LongArray(PARTS) { i ->
        val length = files[i].length()
        if (length <= starts[i + 1] - starts[i]) length
        else {
            if (!files[i].delete()) throw IOException("invalid segment")
            0L
        }
    }
    val joined = File(dir, "joined.apk")
    if (joined.exists() && !joined.delete()) throw IOException("incomplete segment assembly")
    val offsets = have.copyOf()
    // Joining uses additional space until the final rename; small storage falls back to streaming.
    if (dir.usableSpace < total * 2 - have.sum()) return false
    val gate = Mutex()
    var percent = -1
    var lastUpdate = 0L
    suspend fun update(index: Int = -1, bytes: Long = 0L) = gate.withLock {
        if (index >= 0) have[index] += bytes
        val received = have.sum()
        val next = (received * 100 / total).toInt().coerceAtMost(99)
        val now = System.nanoTime()
        if (next != percent || now - lastUpdate >= 1_000_000_000L) {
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
                val last = starts[i + 1] - 1
                val first = starts[i] + offsets[i]
                if (first > last) return@async
                val conn = open(first, last, tag)
                try {
                    if (!conn.matches(first, last, total) || conn.getHeaderField("ETag") != tag ||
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
                                out.write(buffer, 0, count)
                                remaining -= count
                                update(i, count.toLong())
                            }
                            if (input.read() != -1) throw RangeUnavailable()
                        }
                        out.fd.sync()
                    }
                } finally { conn.disconnect() }
            } }.awaitAll()
        }
    } catch (_: RangeUnavailable) {
        // Once a server returns an incompatible range do not mix segments and a full reply.
        return false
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
        progress(100)
        bytesProgress(total, total)
    } finally { joined.delete() }
    return true
}
