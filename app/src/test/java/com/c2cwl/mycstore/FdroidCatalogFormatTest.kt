package com.c2cwl.mycstore

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class FdroidCatalogFormatTest {
    private inline fun <reified T : Throwable> assertFailsWith(label: String? = null, crossinline body: () -> Unit): T =
        assertThrows(label, T::class.java) { body() }

    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)
    private val repo = FdroidRepo("test", "Test", "https://catalog.example/repo", a, false)

    @Test fun parsesArtifactIdentityAndBounds() {
        val payload = """{"repo":{"timestamp":123},"packages":{
            "org.example.app":{"metadata":{"name":{"en-US":"Example"},"summary":{"en-US":"Description"},"categories":["Internet"]},
            "versions":{"$a":{"file":{"name":"/sub/files/app.apk","sha256":"$a","size":567},
            "manifest":{"versionName":"1.2","versionCode":19,"nativecode":["arm64-v8a"],"usesSdk":{"minSdkVersion":24},"maxSdkVersion":36,
            "signer":{"sha256":["$b","$c"]}},"whatsNew":{"en-US":"Release notes"}},
            "$b":{"file":{"name":"/../outside.apk","sha256":"$b","size":100},"manifest":{"versionCode":1,"signer":{"sha256":["$c"]}}},
            "$c":{"file":{"name":"/invalid.apk","sha256":"$a","size":100},"manifest":{"versionCode":2,"signer":{"sha256":["$c"]}}}}}}}"""
        val project = parseFdroidProjection(payload.reader(), diff = false)
        validateFdroidProjection(project, 123L, 1)
        val app = FdroidCachedIndex(123L, a, project).snapshot(repo).apps.single()
        assertEquals("org.example.app", app.packageName)
        assertEquals("Example", app.name)
        assertEquals("Description", app.summary)
        assertEquals(listOf("Internet"), app.categories)
        assertEquals(FdroidVersion("1.2", 19L, 567L, a, listOf(b, c), "sub/files/app.apk", 24,
            36, listOf("arm64-v8a"), "Release notes"), app.versions.single())
    }

    @Test fun recursiveDiffDeletesFieldsAndPackagesWithoutMutatingCache() {
        val old = parseFdroidProjection("""{"repo":{"timestamp":100},"packages":{"org.example.keep":{"metadata":{"summary":{"en-US":"old","zh-CN":"old"},"categories":["old"]}},"org.example.remove":{}}}""".reader(), false)
        val diff = parseFdroidProjection("""{"repo":{"timestamp":200},"packages":{"org.example.keep":{"metadata":{"summary":{"en-US":null,"zh-CN":"new"},"categories":["new"]}},"org.example.remove":null}}""".reader(), true)
        assertFailsWith<Problem> { applyFdroidDiff(old, diff, 200, 2) }
        val merged = applyFdroidDiff(old, diff, 200, 1).getJSONObject("packages")
        assertFalse(merged.has("org.example.remove"))
        val metadata = merged.getJSONObject("org.example.keep").getJSONObject("metadata")
        assertFalse(metadata.getJSONObject("summary").has("en-US"))
        assertEquals("new", metadata.getJSONObject("summary").getString("zh-CN"))
        assertEquals("new", metadata.getJSONArray("categories").getString(0))
        assertTrue(old.getJSONObject("packages").has("org.example.remove"))
        assertEquals("old", old.getJSONObject("packages").getJSONObject("org.example.keep")
            .getJSONObject("metadata").getJSONObject("summary").getString("en-US"))
    }

    @Test fun rejectsRollbackAndTimestampEquivocation() {
        val signed = FdroidSignedEntry(100, FdroidIndexRef("index-v2.json", a, 170, 0), emptyMap())
        guardFdroidGeneration(signed, 99L to b)
        guardFdroidGeneration(signed, 100L to a)
        assertFailsWith<Problem> { guardFdroidGeneration(signed, 100L to b) }
        assertFailsWith<Problem> { guardFdroidGeneration(signed, 101L to a) }
    }

    @Test fun enforcesPinnedHttpsRepoRootsAndSafeRelativePaths() {
        assertEquals("https://catalog.example/repo", fdroidRepoUrl("HTTPS://CATALOG.example:443/repo/"))
        assertEquals(a, fdroidPin(List(32) { "AA" }.joinToString(":")))
        for (url in listOf("http://example.org/repo", "https://u@example.org/repo", "https://example.org:444/repo",
            "https://example.org/repo?fingerprint=$a", "https://example.org/repo#fragment",
            "https://example.org/repo/../app", "https://example.org/repo/%2e%2e")) {
            assertFailsWith<Problem>(url) { fdroidRepoUrl(url) }
        }
        for (path in listOf("//elsewhere/entry.jar", "../app.apk", "/x/../app.apk", "x/%2fapp.apk", "x\\app.apk", "app.apk?q=1")) {
            assertFailsWith<Problem>(path) { fdroidRelative(path) }
        }
        assertEquals("sub/app.apk", fdroidRelative("/sub/app.apk"))
        assertFailsWith<Problem> { fdroidPin("") }
    }

    @Test fun rejectsUnsignedEntryEvenIfShapeIsValid() {
        val file = File.createTempFile("fdroid-entry-test-", ".jar")
        try {
            JarOutputStream(file.outputStream()).use {
                it.putNextEntry(JarEntry("entry.json"))
                it.write("""{"timestamp":100,"version":20000,"index":{"name":"/index-v2.json","sha256":"$a","size":180,"numPackages":0}}""".toByteArray())
                it.closeEntry()
            }
            val error = assertFailsWith<Problem> { readSignedFdroidEntry(file, a) }
            assertEquals("signer", error.reason)
        } finally { file.delete() }
    }

    @Test fun boundsTokensBeforeMaterializingUnknownFields() {
        val padding = "a".repeat(525000)
        val payload = """{"repo":{"timestamp":100,"unused":"$padding"},"packages":{}}"""
        assertEquals("size", assertFailsWith<Problem> { parseFdroidProjection(payload.reader(), false) }.reason)
    }

    @Test fun duplicateTrustedFieldsAndMalformedGenerationsAreRejected() {
        assertFailsWith<Problem> {
            parseFdroidProjection("""{"repo":{"timestamp":100,"timestamp":101},"packages":{}}""".reader(), false)
        }
        assertFailsWith<Problem> {
            parseFdroidProjection("""{"repo":{"timestamp":"100"},"packages":{}}""".reader(), false)
        }
    }
}
