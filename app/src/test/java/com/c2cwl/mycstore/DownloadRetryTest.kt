package com.c2cwl.mycstore

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class DownloadRetryTest {
    @get:Rule val temp = TemporaryFolder()
    private val offline = IOException("offline")

    @Test fun progressResetsStallsEvenAfterManyAttempts() {
        var state = DownloadRetry(100, 1, 9)
        repeat(40) { attempt ->
            val time = (attempt + 1) * 2_000_000L
            state = state.failedAttempt(state.bytes + 1, time)
            assertEquals(0, state.stalls)
            assertEquals(time, state.progressAt)
            assertTrue(state.shouldRetry(offline, attempt, time))
            state = state.failedAttempt(state.bytes, time + 1)
            assertTrue(state.shouldRetry(Temporary("network"), attempt, time + 1))
        }
    }

    @Test fun tenthStalledAttemptStopsAcrossRestarts() {
        val file = temp.newFile("task.retry")
        RetryFile(file).save(DownloadRetry(123, 1))
        for (attempt in 1..10) {
            val state = requireNotNull(RetryFile(file).read()).failedAttempt(123, 100L * attempt)
            assertEquals(attempt, state.stalls)
            assertEquals(attempt < 10, state.shouldRetry(offline, attempt, 100L * attempt))
            RetryFile(file).save(state)
        }
        RetryFile(file).clear()
        assertNull(RetryFile(file).read())
        file.writeText("truncated")
        assertNull(RetryFile(file).read())
    }

    @Test fun interruptedWorkerRecoversProgressFromPartFiles() {
        val history = RetryFile(temp.newFile("task.retry"))
        history.save(DownloadRetry(1, 1, 9))
        val parts = List(2) { temp.newFile("$it.part").apply { writeText("ab") } }
        val written = parts.maxOf { it.lastModified() }
        assertEquals(DownloadRetry(4, written), history.begin(parts, written + 1000))
        assertEquals(DownloadRetry(4, written), history.read())
    }

    @Test fun thirtyMinutesWithoutProgressStopsEvenBeforeTenFailures() {
        val state = DownloadRetry(10, 200).failedAttempt(10, 300)
        assertTrue(state.shouldRetry(offline, 1, 1_800_199))
        assertFalse(state.shouldRetry(offline, 1, 1_800_200))
    }

    @Test fun segmentBackoffIsBoundedAndResetsOnNewBytes() {
        var stalls = 0
        for (delay in listOf(250L, 500L, 1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L)) {
            stalls = segmentStalls(stalls, false)
            assertEquals(delay, requireNotNull(segmentRetryDelay(stalls)))
        }
        assertNull(segmentRetryDelay(segmentStalls(stalls, false)))
        repeat(12) {
            stalls = segmentStalls(stalls, true)
            assertEquals(0, stalls)
            assertEquals(250L, requireNotNull(segmentRetryDelay(stalls)))
        }
    }

    @Test fun limitsAndProblemsKeepOriginalPolicy() {
        val state = DownloadRetry(0, 1, 10)
        val limit = Temporary("limit")
        assertFalse(downloadNetworkError(limit))
        assertTrue(state.shouldRetry(limit, 4, 2_000_000))
        assertFalse(state.shouldRetry(limit, 5, 2_000_000))
        for (error in listOf(Problem("space"), Problem("hash"), IllegalStateException())) {
            assertFalse(downloadNetworkError(error))
            assertFalse(DownloadRetry(0, 1).shouldRetry(error, 0, 1))
        }
    }
}
