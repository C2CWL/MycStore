package com.c2cwl.mycstore

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection

internal fun validatorTemp(file: File) = File(file.parentFile, "${file.nameWithoutExtension}.tmp")

private fun checkpoint(file: File, size: Long, etag: String, modified: String) {
    val temp = validatorTemp(file)
    FileOutputStream(temp).use {
        it.write("$size\n$etag\n$modified".toByteArray())
        it.fd.sync()
    }
    if (!temp.renameTo(file)) throw IOException("checkpoint")
}

internal suspend fun transferPayload(
    partial: File,
    metadata: File,
    target: File,
    asset: Asset,
    progress: suspend (Int) -> Unit,
    bytes: suspend (Long, Long) -> Unit = { _, _ -> },
    open: suspend (offset: Long, validator: String) -> HttpURLConnection
) {
    if (asset.size !in 0..MAX_BYTES) throw Problem("size")
    if (target.isFile) {
        // The complete body was already moved into place before the worker stopped.
        // The caller still checks its hash, length, package and signing certificate.
        progress(100)
        bytes(target.length(), target.length())
        return
    }
    val folder = requireNotNull(partial.parentFile)
    folder.mkdirs()
    target.parentFile?.mkdirs()
    val saved = if (metadata.isFile) metadata.bufferedReader().use { Triple(it.readLine(), it.readLine(), it.readLine()) } else null
    val previous = saved?.second.orEmpty().takeIf(::strong).orEmpty()
    val expected = asset.size.takeIf { it > 0 } ?: saved?.first?.toLongOrNull() ?: 0L
    val modified = saved?.third.orEmpty()
    var offset = if (modified.isNotEmpty() && expected in 1..MAX_BYTES && partial.length() in 1 until expected)
        partial.length() else resumeOffset(partial.length(), expected, asset.digest, previous)
    repeat(2) {
        val conn = open(offset, if (offset > 0) previous else "")
        try {
            val status = conn.responseCode
            val etag = conn.getHeaderField("ETag").orEmpty().takeIf(::strong).orEmpty()
            val currentModified = conn.getHeaderField("Last-Modified").orEmpty()
            val encoding = conn.getHeaderField("Content-Encoding")
            val identity = encoding == null || encoding.equals("identity", ignoreCase = true)
            val length = conn.contentLengthLong
            val append = identity && modified == currentModified && previous == etag &&
                canAppend(status, offset, expected, conn.getHeaderField("Content-Range"), previous, etag) &&
                (length < 0 || length == expected - offset)
            if (!append && status != 200) {
                if (offset == 0L) throw Problem("range")
                offset = 0
                return@repeat
            }
            if (!identity) throw Problem("range")
            if (!append) offset = 0
            val size = if (append) expected else asset.size.takeIf { it > 0 } ?: length
            if (size !in 1..MAX_BYTES || (!append && length >= 0 && size != length)) throw Problem("size")
            if (folder.usableSpace < size - offset) throw Problem("space")
            progress((offset * 100 / size).toInt())
            bytes(offset, size)
            FileOutputStream(partial, append).use { output ->
                if (!append) {
                    // Persist truncation before associating these bytes with a new representation.
                    output.fd.sync()
                    checkpoint(metadata, size, etag, currentModified)
                }
                conn.inputStream.use { input -> stream(input, output, offset, size, { received -> bytes(received, size) }, progress) }
                output.fd.sync()
            }
            if (!partial.renameTo(target)) throw IOException("commit")
            metadata.delete()
            validatorTemp(metadata).delete()
            return
        } finally { conn.disconnect() }
    }
    throw Problem("range")
}
