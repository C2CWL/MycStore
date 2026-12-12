package com.c2cwl.mycstore

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ParallelPayloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir get() = File(temp.root, "apk.parts")
    private val target get() = File(temp.root, "verified.apk")
    private val total = MIN_PARALLEL_BYTES

    private fun response(first: Long, last: Long, etag: String = "\"V1\"", status: Int = 206,
                         range: String = "bytes $first-$last/$total", limit: Long = last - first + 1) =
        object : HttpURLConnection(URI("https://example.org/apk?temporary=1").toURL()) {
            override fun getResponseCode() = status
            override fun getContentLengthLong() = last - first + 1
            override fun getHeaderField(name: String) = when (name) {
                "ETag" -> etag
                "Content-Range" -> range
                else -> null
            }
            override fun getInputStream() = object : InputStream() {
                var cursor = first
                override fun read(): Int = if (cursor >= first + limit) -1 else (cursor++ % 251).toInt()
                override fun read(bytes: ByteArray, off: Int, len: Int): Int {
                    val count = minOf(len.toLong(), first + limit - cursor).toInt()
                    if (count <= 0) return -1
                    repeat(count) { bytes[off + it] = (cursor++ % 251).toByte() }
                    return count
                }
            }
            override fun connect() = Unit
            override fun usingProxy() = false
            override fun disconnect() = Unit
        }

    @Test fun boundedRequestsRunConcurrentlyAndAssembleInByteOrder() = runBlocking {
        val latch = CountDownLatch(3)
        val starts = Collections.synchronizedList(mutableListOf<Long>())
        val percent = mutableListOf<Int>()
        val raw = mutableListOf<Long>()
        assertTrue(parallelPayload(dir, target, total, { percent.add(it) }, { n, full ->
            assertEquals(total, full)
            raw += n
        }) { first, last, tag ->
            if (last > 0) {
                assertEquals("\"V1\"", tag)
                starts += first
                latch.countDown()
                assertTrue(latch.await(5, TimeUnit.SECONDS))
            }
            response(first, last)
        })
        assertEquals(listOf(0L, total / 3, total * 2 / 3), starts.sorted())
        assertEquals(total, target.length())
        val bytes = target.readBytes()
        assertTrue(bytes.indices.all { i -> bytes[i] == (i % 251).toByte() })
        assertTrue(percent.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(100, percent.last())
        assertTrue(raw.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(total, raw.last())
        assertFalse(dir.exists())
    }

    @Test fun interruptedSegmentResumesFromItsOwnSavedOffset() = runBlocking {
        val firstOfMiddle = total / 3
        try {
            parallelPayload(dir, target, total, {}) { first, last, _ ->
                response(first, last, limit = if (first == firstOfMiddle) 12345 else last - first + 1)
            }
            fail("Short body should be retried")
        } catch (_: IOException) { }
        assertFalse(target.exists())
        assertEquals(12345L, File(dir, "1.part").length())
        val resumed = Collections.synchronizedList(mutableListOf<Long>())
        assertTrue(parallelPayload(dir, target, total, {}) { first, last, _ ->
            if (last > 0) resumed += first
            response(first, last)
        })
        assertTrue(firstOfMiddle + 12345 in resumed)
        assertEquals(total, target.length())
    }

    @Test fun ignoredProbeAndInconsistentSegmentNeverCommitAnApk() = runBlocking {
        assertFalse(parallelPayload(dir, target, total, {}) { first, last, _ ->
            response(first, last, status = 200)
        })
        assertFalse(parallelPayload(dir, target, total, {}) { first, last, _ ->
            response(first, last, etag = if (last > 0) "\"changed\"" else "\"V1\"")
        })
        assertFalse(target.exists())
    }
}
