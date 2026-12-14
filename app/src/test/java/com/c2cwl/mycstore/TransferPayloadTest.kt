package com.c2cwl.mycstore

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI

class TransferPayloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val partial get() = File(folder.root, "task.part")
    private val metadata get() = File(folder.root, "task.etag")
    private val target get() = File(folder.root, "target.apk")
    private val asset = Asset(1, "target.apk", 6L, null)

    private class Response(
        private val status: Int,
        private val length: Long,
        private val tag: String? = null,
        private val range: String? = null,
        private val modified: String? = null,
        private val body: () -> InputStream = { ByteArrayInputStream(byteArrayOf()) }
    ) : HttpURLConnection(URI("https://example.org/file").toURL()) {
        var closed = false
        override fun getResponseCode() = status
        override fun getContentLengthLong() = length
        override fun getHeaderField(name: String) = when (name) {
            "ETag" -> tag
            "Last-Modified" -> modified
            "Content-Range" -> range
            else -> null
        }
        override fun getInputStream() = body()
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun disconnect() { closed = true }
    }

    @Test fun reconnectAppendsExactlyOnceAfterAnInterruptedBody() = runBlocking {
        val original = Response(200, 6, "\"v1\"") { "abc".byteInputStream() }
        try {
            transferPayload(partial, metadata, target, asset, {}) { _, _ -> original }
            fail("Expected incomplete transfer")
        } catch (_: IOException) { }
        assertTrue(original.closed)
        assertEquals("abc", partial.readText())
        assertFalse(target.exists())

        val progress = mutableListOf<Int>()
        val bytes = mutableListOf<Pair<Long, Long>>()
        val resumed = Response(206, 3, "\"v1\"", "bytes 3-5/6") { "def".byteInputStream() }
        transferPayload(partial, metadata, target, asset, { progress.add(it) }, { n, total -> bytes += n to total }) { offset, tag ->
            assertEquals(3L, offset)
            assertEquals("\"v1\"", tag)
            resumed
        }
        assertTrue(resumed.closed)
        assertEquals(listOf(50, 100), progress)
        assertEquals(listOf(3L to 6L, 6L to 6L), bytes)
        assertEquals("abcdef", target.readText())
        assertFalse(partial.exists())
        assertFalse(metadata.exists())
    }

    @Test fun invalidRangeOrChangedValidatorRequestsFreshBody() = runBlocking {
        for (response in listOf(
            Response(416, 0),
            Response(206, 3, "\"v1\"", "bytes 2-4/6"),
            Response(206, 3, "\"v2\"", "bytes 3-5/6"),
            Response(206, 4, "\"v1\"", "bytes 3-5/6")
        )) {
            target.delete()
            partial.writeText("old")
            metadata.writeText("6\n\"v1\"")
            val requests = mutableListOf<Pair<Long, String>>()
            transferPayload(partial, metadata, target, asset, {}) { offset, tag ->
                requests += offset to tag
                if (offset > 0) response else Response(200, 6, "\"v2\"") { "fresh!".byteInputStream() }
            }
            assertEquals(listOf(3L to "\"v1\"", 0L to ""), requests)
            assertTrue(response.closed)
            assertEquals("fresh!", target.readText())
        }
    }

    @Test fun rangeIgnoredOrWeakCheckpointNeverAppendsStaleBytes() = runBlocking {
        for ((tag, expectedOffset) in listOf("\"v1\"" to 3L, "W/\"v1\"" to 0L)) {
            target.delete()
            partial.writeText("old")
            metadata.writeText("6\n$tag")
            val progress = mutableListOf<Int>()
            transferPayload(partial, metadata, target, asset, { progress.add(it) }) { offset, sent ->
                assertEquals(expectedOffset, offset)
                assertEquals(if (offset > 0) tag else "", sent)
                Response(200, 6, "\"v2\"") { "fresh!".byteInputStream() }
            }
            assertEquals(listOf(0, 100), progress)
            assertEquals("fresh!", target.readText())
        }
    }

    @Test fun lastModifiedMustMatchBeforeAppending() = runBlocking {
        for (current in listOf("old", "new")) {
            target.delete()
            partial.writeText("abc")
            metadata.writeText("6\n\nold")
            val offsets = mutableListOf<Long>()
            transferPayload(partial, metadata, target, asset, {}) { offset, validator ->
                offsets += offset
                assertEquals("", validator)
                if (offset > 0) Response(206, 3, range = "bytes 3-5/6", modified = current) { "def".byteInputStream() }
                else Response(200, 6) { "fresh!".byteInputStream() }
            }
            assertEquals(if (current == "old") listOf(3L) else listOf(3L, 0L), offsets)
            assertEquals(if (current == "old") "abcdef" else "fresh!", target.readText())
        }
    }

    @Test fun completedButNotYetVerifiedFileDoesNotDownloadAgain() = runBlocking {
        target.writeText("abcdef")
        transferPayload(partial, metadata, target, asset, { assertEquals(100, it) }) { _, _ ->
            error("Already downloaded")
        }
    }
}
