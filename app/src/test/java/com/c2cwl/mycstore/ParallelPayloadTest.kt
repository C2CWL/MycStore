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
    private val total = 2 * MIB + 1

    private fun response(first: Long, last: Long, etag: String = "\"V1\"", status: Int = 206,
                         range: String = "bytes $first-$last/$total", limit: Long = last - first + 1,
                         modified: String? = null, interrupt: Boolean = false, offline: Boolean = false) =
        object : HttpURLConnection(URI("https://example.org/apk?temporary=1").toURL()) {
            override fun getResponseCode() = status
            override fun getContentLengthLong() = last - first + 1
            override fun getHeaderField(name: String) = when (name) {
                "ETag" -> etag
                "Last-Modified" -> modified
                "Content-Range" -> range
                else -> null
            }
            override fun getInputStream() = object : InputStream() {
                var cursor = first
                override fun read(): Int = if (cursor >= first + limit) -1 else (cursor++ % 251).toInt()
                override fun read(bytes: ByteArray, off: Int, len: Int): Int {
                    val count = minOf(len.toLong(), first + limit - cursor).toInt()
                    if (count <= 0 && offline) throw IOException("offline")
                    if (count <= 0 && interrupt) throw IllegalStateException("interrupted")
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
        val latch = CountDownLatch(2)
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
        assertEquals(listOf(0L, total / 2), starts.sorted())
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
        val firstOfMiddle = total / 2
        try {
            parallelPayload(dir, target, total, {}) { first, last, _ ->
                response(first, last, limit = if (first == firstOfMiddle) 12345 else last - first + 1, interrupt = first == firstOfMiddle)
            }
            fail("Expected interruption")
        } catch (_: IllegalStateException) { }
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
    @Test fun automaticThresholdsLimitsAndExactCoverage() {
        for ((size, expected) in listOf(0L to 1, 2*MIB-1 to 1, 2*MIB to 2, 8*MIB-1 to 2,
            8*MIB to 4, 64*MIB-1 to 4, 64*MIB to 8, MAX_BYTES to 8)) {
            assertEquals(expected, segmentCount(size))
            for (limit in listOf(1, 2, 4, 8)) assertEquals(minOf(limit, expected), segmentCount(size, limit))
        }
        for (count in 1..8) {
            val size = 64*MIB + 7
            val ranges = segmentRanges(size, count)
            assertEquals(0L, ranges.first().first)
            assertEquals(size - 1, ranges.last().last)
            assertTrue(ranges.all { it.last - it.first + 1 >= MIB })
            assertTrue(ranges.zipWithNext().all { (a, b) -> a.last + 1 == b.first })
        }
    }

    @Test fun connectionBudgetAndSlidingSpeed() {
        val used = Capacity(1, 8)
        assertEquals(4, used.available(2, 8, false))
        assertEquals(0, used.available(2, 8, true))
        assertEquals(0, used.available(1, 2, false))
        assertEquals(0, Capacity(2, 12).available(4, 4, false))
        val speed = DownloadSpeed()
        assertEquals(0L, speed.sample(0, 5000))
        assertEquals(1000L, speed.sample(1000, 6000))
        assertEquals(500L, speed.sample(3000, 6500))
        assertEquals(250L, speed.sample(4000, 6750))
        assertEquals(0L, speed.sample(4100, 0))
    }


    @Test fun ignoredSegmentOpensFreshUnboundedRequest() = runBlocking {
        val asset = Asset(1, "file.apk", total, null)
        var fullRequests = 0
        var finalFractions = emptyList<Float>()
        downloadPayload(target, File(temp.root, "file.part"), dir, File(temp.root, "file.etag"),
            asset, 2, { _, _, fractions -> finalFractions = fractions }) { first, last, tag ->
            when (last) {
                null -> {
                    fullRequests++
                    assertFalse(dir.exists())
                    assertEquals(0L, first)
                    assertEquals("", tag)
                    response(0, total - 1, status = 200)
                }
                0L -> response(0, 0)
                else -> response(first, last, status = 200)
            }
        }
        assertEquals(1, fullRequests)
        assertEquals(total, target.length())
        assertEquals(listOf(1f), finalFractions)
    }

    @Test fun earlyEofResumesWithoutDiscardingSegments() = runBlocking {
        val starts = Collections.synchronizedList(mutableListOf<Long>())
        assertTrue(parallelPayload(dir, target, total, {}) { first, last, _ ->
            if (last > 0) starts += first
            if (first == 0L && last > 0) response(first, last, limit = 123)
            else response(first, last)
        })
        assertEquals(listOf(0L, 123L, total / 2), starts.sorted())
        assertEquals(total, target.length())
    }

    @Test fun incompatibleRepliesDiscardEveryPart() = runBlocking {
        for (fault in listOf("ignored", "416", "start", "end", "total", "long", "weak", "modified")) {
            assertFalse(fault, parallelPayload(dir, target, total, {}) { first, last, _ ->
                when {
                    fault == "weak" -> response(first, last, "W/\"v1\"")
                    fault == "modified" -> response(first, last, "", modified = if (last == 0L) "a" else "b")
                    last == 0L -> response(first, last)
                    fault == "ignored" -> response(first, last, status = 200)
                    fault == "416" -> response(first, last, status = 416)
                    fault == "start" -> response(first, last, range = "bytes ${first + 1}-$last/$total")
                    fault == "end" -> response(first, last, range = "bytes $first-${last - 1}/$total")
                    fault == "total" -> response(first, last, range = "bytes $first-$last/${total + 1}")
                    else -> response(first, last, limit = last - first + 2L)
                }
            })
            assertFalse(dir.exists())
            assertFalse(target.exists())
        }
    }

    @Test fun changedResourceStartsFreshAfterInterruption() = runBlocking {
        try {
            parallelPayload(dir, target, total, {}) { first, last, _ ->
                if (last == 0L) response(first, last)
                else response(first, last, limit = 123, interrupt = true)
            }
            fail("Expected interruption")
        } catch (_: IllegalStateException) { }
        assertTrue(dir.listFiles().orEmpty().any { it.extension == "part" && it.length() > 0 })
        val starts = Collections.synchronizedList(mutableListOf<Long>())
        assertTrue(parallelPayload(dir, target, total, {}) { first, last, tag ->
            if (last > 0) {
                assertEquals("", tag)
                starts += first
            }
            response(first, last, "", modified = "Mon, 01 Jan 2024 00:00:00 GMT")
        })
        assertEquals(listOf(0L, total / 2), starts.sorted())
    }

    @Test fun repeatedDisconnectsKeepNewBytesBeyondFiveRetries() = runBlocking {
        val starts = Collections.synchronizedList(mutableListOf<Long>())
        val middle = total / 2
        assertTrue(parallelPayload(dir, target, total, {}) { first, last, _ ->
            if (first >= middle) starts += first
            if (first in middle until middle + 600) response(first, last, limit = 100, offline = true)
            else response(first, last)
        })
        assertEquals((0..6).map { middle + it * 100 }, starts)
        assertEquals(total, target.length())
    }

    @Test fun networkErrorRetriesOnlyAffectedSegmentWithoutStrongTag() = runBlocking {
        val starts = Collections.synchronizedList(mutableListOf<Long>())
        val snapshots = mutableListOf<List<Float>>()
        assertTrue(parallelPayload(dir, target, total, {}, report = { _, _, fractions -> snapshots += fractions }) { first, last, _ ->
            if (last > 0) {
                starts += first
                if (first == 0L && synchronized(starts) { starts.count { it == 0L } == 1 }) throw IOException("offline")
            }
            response(first, last, "")
        })
        assertEquals(listOf(0L, 0L, total / 2), starts.sorted())
        assertEquals(listOf(0f, 0f), snapshots.first())
        assertEquals(listOf(1f, 1f), snapshots.last())
    }
}
