package com.c2cwl.mycstore

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class VersionCatalogTest {
    private val hash = "a".repeat(64)
    private val pin = "b".repeat(64)
    private val repo = FdroidRepo("test", "Test", "https://example.org/repo", pin, false)
    private val packages = """{"org.example.app":{
        "metadata":{"webSite":"https://example.org","issueTracker":"https://example.org/issues"},
        "versions":{"$hash":{"file":{"name":"app_10.apk","size":32,"sha256":"$hash"},
        "added":1797225600000,"releaseChannels":["testing","bEtA"],
        "manifest":{"versionName":"1.0","versionCode":10,"signer":{"sha256":["$pin"]},
        "usesSdk":{"minSdkVersion":24,"targetSdkVersion":35}}}}}}"""

    @Test fun signedProjectionAndCachePreserveChannelsAndMetadata() {
        val data = """{"repo":{"timestamp":123},"packages":$packages}"""
        val projected = parseFdroidProjection(data.reader(), false)
        val app = FdroidCachedIndex(123, hash, projected).snapshot(repo).apps.single()
        assertEquals("https://example.org", app.webSite)
        assertEquals("https://example.org/issues", app.issueTracker)
        val beta = app.versions.single()
        assertEquals(24, beta.minSdk)
        assertEquals(35, beta.targetSdk)
        assertEquals(1797225600000L, beta.added)
        assertTrue(beta.preview)
        assertTrue(app.toRelease(beta).preview)
        assertFalse(beta.copy(releaseChannels = listOf("Alpha", "Beta2")).preview)
        assertFalse(beta.copy(releaseChannels = emptyList()).preview)
        val stable = beta.copy(code = 9, releaseChannels = null)
        val mixed = listOf(beta, stable)
        for (policy in PrereleasePolicy.entries) {
            val expected = if (policy.accepts(true, true)) beta else stable
            assertEquals(expected, pickFdroid(mixed, { true }, pin, null, policy = policy).latest)
        }
        assertNull(pickFdroid(listOf(beta), { true }, pin, null).latest)
        assertEquals(FdroidChoice(null, beta), pickFdroid(listOf(beta), { true }, pin, null, beta, true,
            policy = PrereleasePolicy.SHOWN))
        assertThrows(Problem::class.java) { pickFdroid(mixed, { true }, pin, null, beta, true) }
        assertEquals(FdroidChoice(stable, beta),
            pickFdroid(mixed, { true }, pin, null, beta, true, policy = PrereleasePolicy.SHOWN))
        val cache = """{"projectionVersion":2,"timestamp":123,"indexHash":"$hash","packages":$packages}"""
        val parsed = parseFdroidCache(cache.reader())
        assertTrue(parsed.completeProjection)
        assertEquals(app, parsed.snapshot(repo).apps.single())
    }

    @Test fun oldProjectionIsReadableAndDoesNotInferFromName() {
        val old = JSONObject(packages)
        val app = old.getJSONObject("org.example.app")
        app.remove("metadata")
        val version = app.getJSONObject("versions").getJSONObject(hash)
        version.remove("added")
        version.remove("releaseChannels")
        version.getJSONObject("manifest").put("versionName", "2.0-beta1").remove("usesSdk")
        val cache = parseFdroidCache("""{"timestamp":123,"indexHash":"$hash","packages":$old}""".reader())
        assertFalse(cache.completeProjection)
        val entry = cache.snapshot(repo).apps.single()
        assertNull(entry.webSite)
        assertNull(entry.issueTracker)
        val apk = entry.versions.single()
        assertNull(apk.added)
        assertNull(apk.targetSdk)
        assertNull(apk.releaseChannels)
        assertFalse(apk.preview)
    }

    @Test fun explicitQueueKeepsLatestAndChecksTheExactAsset() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LibraryDb::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.records()
            val key = "GitHub|0|owner/app"
            val file = Asset(1, "free-v2.apk", 12, null)
            val listed = Release("v2", listOf(file), true, "")
            val stable = Release("v1", listOf(file.copy(name = "free-v1.apk")), false, "")
            val task = Transfer(source = key, tag = "v2", file = file.json().toString())
            dao.add(listOf(Source(key, pkg = "org.example.app", signer = pin, variant = variant(file.name, "v2"))))
            dao.save(key, stable)
            assertFalse(dao.enqueue(task))
            assertFalse(dao.enqueueListed(task, stable))
            assertFalse(dao.enqueueListed(task.copy(file = file.copy(id = 3).json().toString()), listed))
            val paid = file.copy(name = "paid-v2.apk")
            assertFalse(dao.enqueueListed(task.copy(file = paid.json().toString()), listed.copy(files = listOf(paid))))
            dao.ignore(key, "v2")
            assertFalse(dao.enqueueListed(task, listed))
            dao.ignore(key, "")
            assertTrue(dao.enqueueListed(task, listed))
            assertFalse(dao.enqueueListed(task.copy(id = "repeat"), listed))
            assertEquals(stable, dao.source(key)?.latest())
            dao.saveSelection(key, null)
            assertNull(dao.source(key)?.latest())
            assertEquals(pin, dao.source(key)?.signer)

            val signedKey = fdroidSourceKey(repo.id, "org.example.app")
            val signed = Release("10", listOf(Asset(1, "app_10.apk", 32, "sha256:$hash",
                "https://example.org/repo/app_10.apk", listOf(pin))), true, "")
            dao.add(listOf(Source(signedKey)))
            dao.save(signedKey, signed)
            dao.saveSelection(signedKey, null)
            assertNull(dao.source(signedKey)?.latest())
            assertEquals(listOf(pin), dao.source(signedKey)?.indexFile()?.signers)
        } finally { db.close() }
    }
}
