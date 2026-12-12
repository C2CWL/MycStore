package com.c2cwl.mycstore

import java.io.IOException
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest

const val MAX_BYTES = 1024L * 1024 * 1024

data class Asset(val id: Long, val name: String, val size: Long, val digest: String?, val url: String = "", val signers: List<String> = emptyList())

internal fun allowedRedirect(url: URI): Boolean = url.scheme == "https" &&
    url.rawUserInfo == null && url.port in listOf(-1, 443) &&
    url.host in setOf("github.com", "release-assets.githubusercontent.com",
        "objects.githubusercontent.com", "github-releases.githubusercontent.com")

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

internal fun verify(asset: Asset, input: InputStream): String {
    if (asset.size !in 1..MAX_BYTES) throw Problem("size")
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count == -1) break
        total += count
        if (total > asset.size) throw Problem("size")
        hash.update(buffer, 0, count)
    }
    if (total != asset.size) throw Problem("size")
    val hex = hash.digest().hex()
    if (asset.digest != null && !asset.digest.equals("sha256:$hex", ignoreCase = true)) throw Problem("hash")
    return hex
}

fun resumeOffset(length: Long, expected: Long, digest: String?, etag: String): Long =
    if (expected in 1..MAX_BYTES && length in 1 until expected && (digest != null || strong(etag))) length else 0L

fun strong(etag: String) = etag.length in 2..1024 && etag.first() == '"' && etag.last() == '"' &&
    etag.substring(1, etag.lastIndex).all { it == '!' || it in '#'..'~' || it in '\u0080'..'\u00ff' }

fun canAppend(status: Int, offset: Long, size: Long, range: String?, previous: String, current: String): Boolean =
    status == 206 && offset > 0L && range == "bytes $offset-${size - 1}/$size" &&
        (!strong(previous) || previous == current)

suspend fun stream(input: InputStream, output: OutputStream, offset: Long, size: Long,
                   bytes: (Long) -> Unit = {}, progress: suspend (Int) -> Unit) {
    if (size !in 1..MAX_BYTES || offset !in 0 until size) throw Problem("size")
    val buffer = ByteArray(65536)
    var total = offset
    var last = (offset * 100 / size).toInt()
    var lastUpdate = System.nanoTime()
    while (true) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val n = input.read(buffer)
        if (n == -1) break
        total += n
        if (total > size) throw Problem("size")
        output.write(buffer, 0, n)
        val percent = (total * 100 / size).toInt()
        val time = System.nanoTime()
        if (percent != last || time - lastUpdate >= 1_000_000_000L) {
            progress(percent)
            bytes(total)
            last = percent
            lastUpdate = time
        }
    }
    if (total != size) throw IOException("incomplete")
}
