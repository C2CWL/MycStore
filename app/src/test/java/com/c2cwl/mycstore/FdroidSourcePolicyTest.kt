package com.c2cwl.mycstore

import org.junit.Assert.*
import org.junit.Test

class FdroidSourcePolicyTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    @Test fun repositoryKeyCannotPointAtAnotherOriginOrPath() {
        val key = fdroidSourceKey("official", "org.example.test")
        assertEquals("org.example.test", fdroidPackage(key))
        assertEquals(key, validateKey(key))
        assertEquals("org.example.test", fdroidPackage("F-Droid|0|org.example.test"))
        for (bad in listOf("https://x/a", "official/../org.example", "official/org.example?x", "official/org.example%2fa")) {
            assertNull(parseFdroidSource(bad))
        }
    }

    @Test fun exactApkCertificateSetIsRequiredInAdditionToSignedDigest() {
        val base = Asset(1, "app.apk", 10, "sha256:$b", "https://example.org/repo/app.apk", listOf(a))
        assertTrue(signedAssetMatches(base, a.uppercase()))
        assertFalse(signedAssetMatches(base, b))
        assertFalse(signedAssetMatches(base, "$a\n$b"))
        assertFalse(signedAssetMatches(base.copy(digest = null), a))
        assertFalse(signedAssetMatches(base.copy(signers = emptyList()), a))
        assertTrue(signedAssetMatches(base.copy(signers = listOf(b, a)), "$a\n$b"))
    }

    @Test fun selectingAnUpdateOriginDoesNotFallBackAfterRemoval() {
        val official = Source(fdroidSourceKey("official", "org.example.test"))
        val project = Source("GitHub|0|owner/app", pkg = "org.example.test")
        val selected = mapOf("org.example.test" to official.key)
        assertEquals(listOf(official), preferredRows(listOf(project, official), selected))
        assertTrue(official.allowedUpdate(selected))
        assertFalse(project.allowedUpdate(selected))
        assertEquals(listOf(project), preferredRows(listOf(project), selected)) // discoverable only
        assertFalse(project.allowedUpdate(selected)) // never use it for automatic updates
    }

    @Test fun signedVersionDtoCarriesNoAlternateDownloadHost() {
        val repo = FdroidRepo("official", "Test", "https://example.org/repo", a, true)
        val v = FdroidVersion("1.0", 1, 42, b, listOf(a), "org.example.test_1.apk")
        val app = FdroidApp(repo, "org.example.test", "Example", "", listOf("Utility"), listOf(v))
        val release = app.toRelease(v)
        assertEquals("1", release.tag)
        assertEquals("https://example.org/repo/org.example.test_1.apk", release.files.single().url)
        assertEquals(listOf(a), decode(release.encode()).files.single().signers)
        for (badPath in listOf("../app.apk", "https://other.org/app.apk", "/app.apk", "abc%2Fbad.apk")) {
            val bad = v.copy(path = badPath)
            assertThrows(Problem::class.java) { app.copy(versions = listOf(bad)).toRelease(bad) }
        }
    }
}
