package com.c2cwl.mycstore

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class UpdateChecksTest {
    private val source = Source("GitHub|0|owner/project")
    private val release = Release("1", listOf(Asset(1, "a.apk", 1, null)), false, "")
    private val pin = "a".repeat(64)
    private val first = FdroidVersion("1", 1, 12, pin, listOf(pin), "free-1.apk")

    @Test fun notificationsRequireANewCandidate() {
        val empty = release.copy(files = emptyList())
        assertTrue(shouldNotify(null, release, source))
        assertTrue(shouldNotify(release, release.copy(tag = "2"), source))
        assertTrue(shouldNotify(empty, release, source))
        assertFalse(shouldNotify(release, release, source))
        assertFalse(shouldNotify(null, empty, source))
        assertFalse(shouldNotify(empty, release, source.copy(ignored = "1")))
    }

    @Test fun syncOnOpenDefaultsOnAndRespectsPreviousOptOutAndExplicitChoices() {
        assertTrue(refreshOnOpenEnabled(emptyPreferences()))
        assertTrue(refreshOnOpenEnabled(preferencesOf(automatic to true)))
        assertFalse(refreshOnOpenEnabled(preferencesOf(automatic to false)))
        assertTrue(refreshOnOpenEnabled(preferencesOf(automatic to false, refreshOnOpen to true)))
        assertFalse(refreshOnOpenEnabled(preferencesOf(automatic to true, refreshOnOpen to false)))
    }

    @Test fun foregroundSkipsRecentAttemptsOrSuccessesAndSurvivesClockChanges() {
        val time = 10_000_000L
        assertFalse(shouldCheckOnForeground(false, 0, 0, time))
        assertTrue(shouldCheckOnForeground(true, 0, 0, time))
        assertFalse(shouldCheckOnForeground(true, time - 119_999, 0, time))
        assertFalse(shouldCheckOnForeground(true, 0, time - 119_999, time))
        assertTrue(shouldCheckOnForeground(true, time - 120_000, time - 120_000, time))
        assertFalse(shouldCheckOnForeground(true, time + 1, time - 1, time))
        assertFalse(shouldCheckOnForeground(true, time - 1, time + 1, time))
        assertTrue(shouldCheckOnForeground(true, time + 1, time + 1, time))
    }

    @Test fun versionStagesAndExplicitSelection() {
        val latest = first.copy(code = 2, path = "free-2.apk")
        val paid = first.copy(code = 3, path = "paid-3.apk")
        val versions = listOf(paid, first, latest)
        val bound = variant(first.path, "1")
        assertEquals(paid, pickFdroid(versions, { true }, "", null).latest)
        assertEquals(latest, pickFdroid(versions, { true }, pin, bound).latest)
        assertEquals(FdroidChoice(latest, first), pickFdroid(versions, { true }, pin, bound, first))
        fun failure(block: () -> Unit) = assertThrows(Problem::class.java) { block() }.reason
        for (signer in listOf("", pin))
            assertEquals("repo_variant", failure { pickFdroid(versions, { false }, signer, null) })
        assertEquals("signer", failure { pickFdroid(versions, { true }, "b".repeat(64), null) })
        assertEquals("repo_variant", failure { pickFdroid(versions, { true }, pin, "missing") })
        assertEquals("repo_changed", failure { pickFdroid(versions, { true }, pin, bound, first.copy(code = 7)) })
        assertEquals("package", failure { pickFdroid(versions, { true }, pin, bound, paid, true) })
        assertEquals("downgrade", failure { pickFdroid(versions, { true }, pin, bound, paid, true, 4L) })
    }

    @Test fun legacyAndCurrentKeysShareOnePackageLookup() {
        val old = Source("F-Droid|0|org.old")
        val modern = Source(fdroidSourceKey("fdroid", "org.modern"))
        val other = Source(fdroidSourceKey("izzy", "org.modern"))
        val groups = checkGroups(listOf(old, modern, other, source))
        assertEquals(listOf(old, modern), groups["repo|fdroid"])
        assertEquals(listOf(other), groups["repo|izzy"])
        assertEquals(listOf(source), groups[source.key])
        val repo = FdroidRepo("fdroid", "F-Droid", "https://example.org", pin, true)
        val apps = listOf("org.old", "org.modern").map { FdroidApp(repo, it, it, "", emptyList(), listOf(first)) }
        val lookup = FdroidSnapshot(1, apps).byPackage()
        assertEquals(apps, groups.getValue("repo|fdroid").map { lookup.getValue(requireNotNull(fdroidPackage(it.key))) })
    }

    @Test fun headersRequireRevalidationWithoutConditionalRequests() {
        val conn = object : HttpURLConnection(URL("https://example.org")) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
        }
        noCache(conn)
        assertEquals("no-cache", conn.getRequestProperty("Cache-Control"))
        assertEquals("no-cache", conn.getRequestProperty("Pragma"))
        assertNull(conn.getRequestProperty("If-None-Match"))
    }

    @Test fun retryAfterAndBoundedRescheduling() {
        assertEquals(120000L, parseRetryAfter(" 120 ", 0))
        assertEquals(1000L, parseRetryAfter("Thu, 01 Jan 1970 00:00:02 GMT", 1000))
        assertEquals(0L, parseRetryAfter("Thu, 01 Jan 1970 00:00:02 GMT", 3000))
        assertEquals(86400000L, parseRetryAfter("9999999999999999999999", 0))
        for (bad in listOf(null, "", "-2", "later")) assertNull(parseRetryAfter(bad, 0))
        assertEquals(60000L, checkWait(1, 0))
        assertEquals(21600000L, checkWait(86400000, 5))
        assertNull(checkWait(1000, 6))
        assertNull(checkWait(0, 0))
        assertEquals("network", serverFailure(503, null).reason)
        assertEquals("limit", serverFailure(503, 1000).reason)
        assertTrue(serverFailure(429, null).waitMillis > 0)
    }

    @Test fun checkLogIsPrivateAndBounded() {
        val line = formatCheckLine(0, "manual", "JSON|0|https://private.example/secret", "error:limit",
            IndexReport(FdroidSnapshot(123, emptyList()), sameEntry = true), 60000, 2)
        assertTrue(line.startsWith("1970-01-01T00:00:00Z manual JSON/"))
        assertFalse(line.contains("private"))
        assertFalse(line.contains("secret"))
        assertTrue(line.endsWith("cache=false sameEntry=true timestamp=123 error:limit waitMs=60000 retry=2"))
        val dir = Files.createTempDirectory("check-log").toFile()
        try {
            val file = File(dir, "check.log")
            repeat(700) { CheckLog.append(file, "$it $line") }
            assertTrue(file.length() in 32000L..65536L)
            assertTrue(file.readText().endsWith("699 $line\n"))
            assertFalse(file.readText().startsWith("0 "))
        } finally { dir.deleteRecursively() }
    }
}
