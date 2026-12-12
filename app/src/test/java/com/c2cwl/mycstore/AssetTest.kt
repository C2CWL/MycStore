package com.c2cwl.mycstore

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class AssetTest {
    private val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val apk = Asset(1, "demo.apk", 3, "sha256:$sha")
    private fun copy(asset: Asset) = copyChecked(asset, "abc".byteInputStream(), ByteArrayOutputStream()) {}

    @Test fun checksDigestAndLength() {
        assertEquals(sha, copy(apk))
        assertEquals(sha, copy(apk.copy(digest = null)))
        assertThrows(IOException::class.java) { copy(apk.copy(digest = "sha256:00")) }
        for (size in listOf(0L, 2L, 4L, MAX_BYTES + 1)) {
            assertThrows(IOException::class.java) { copy(apk.copy(size = size)) }
        }
    }

    @Test fun restrictsRedirects() {
        assertTrue(allowedRedirect(URI("https://release-assets.githubusercontent.com/file.apk")))
        for (value in listOf("http://github.com/a", "https://github.com:444/a",
                "https://github.com.example.org/", "file:///tmp/a")) {
            assertFalse(allowedRedirect(URI(value)))
        }
    }
}
