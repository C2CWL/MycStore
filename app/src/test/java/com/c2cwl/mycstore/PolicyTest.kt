package com.c2cwl.mycstore

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.UnknownHostException

class PolicyTest {
    private val file = Asset(1, "app-free-v2.apk", 4, null)
    private val source = Source("GitHub|0|foo/bar", pkg = "io.foo", signer = "abc", variant = variant("app-free-v1.apk", "v1"))
    private val info = Identity("io.foo", 7, "abc")

    @Test fun guards() {
        fun compare(existing: Identity = info, apk: Identity = info, asset: Asset = file) =
            checkIdentity(source, "v2", asset, apk, existing)
        assertEquals("upgrade", compare(info.copy(code = 6)))
        assertEquals("current", compare())
        assertThrows(Problem::class.java) { compare(info.copy(code = 8)) }
        assertThrows(Problem::class.java) { compare(info.copy(signer = "other")) }
        assertThrows(Problem::class.java) { compare(apk = info.copy(pkg = "io.other")) }
        assertThrows(Problem::class.java) { compare(apk = info.copy(signer = "other")) }
        assertThrows(Problem::class.java) { compare(asset = file.copy(name = "app-paid-v2.apk")) }
    }
    @Test fun migrationAndIgnore() {
        assertEquals(source.key, sourceKey("GitHub", " https://github.com/Foo/BAR/ ", false))
        val release = Release("2", listOf(file), false, "notes")
        assertFalse(candidate(source.copy(ignored = "2"), release))
        assertTrue(candidate(source.copy(ignored = "1"), release))
        assertEquals(release, decode(release.encode()))
    }
    @Test fun partialAndResume() {
        val output = ByteArrayOutputStream()
        assertThrows(IOException::class.java) { runBlocking { stream("ab".byteInputStream(), output, 0, 4) {} } }
        assertEquals(2, output.size())
        assertEquals(0L, resumeOffset(2, 4, null, "W/\"a\""))
        val etag = "\"a\""
        assertEquals(2L, resumeOffset(2, 4, null, etag))
        assertFalse(canAppend(200, 2, 4, null, etag, etag))
        assertFalse(canAppend(206, 2, 4, "bytes 2-3/4", etag, "\"b\""))
        assertFalse(canAppend(206, 2, 4, "bytes 1-3/4", etag, etag))
        assertTrue(canAppend(206, 2, 4, "bytes 2-3/4", etag, etag))
        runBlocking { stream("cd".byteInputStream(), output, 2, 4) {} }
        assertEquals("abcd", output.toString())
    }
    @Test fun batchRespectsVerifiedIdentity() {
        val known = source.copy(verifiedTag = "2", verifiedAsset = file.json().toString(), verifiedCode = 7)
        assertFalse(needsDownload(known, "2", file, info))
        assertTrue(needsDownload(known, "3", file, info))
        assertTrue(needsDownload(known, "2", file.copy(id = 4), info))
        assertTrue(needsDownload(known, "2", file, info.copy(code = 5)))
    }
    @Test fun networkRetry() {
        assertTrue(retryable(UnknownHostException(), 0))
        assertFalse(retryable(UnknownHostException(), 5))
        assertFalse(retryable(Problem("hash"), 0))
    }
}
