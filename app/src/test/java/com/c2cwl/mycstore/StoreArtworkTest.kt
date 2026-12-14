package com.c2cwl.mycstore

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class StoreArtworkTest {
    private val repo = FdroidRepo("test", "Test", "https://example.org/fdroid/repo", "a".repeat(64), false)
    private val pkg = "org.example.app"

    @Test fun localizedV2IconsAndOrderedScreensStayInsideTheRepo() {
        val metadata = JSONObject("""{
            "icon":{"en-US":{"name":"/icons/icon.png"},"zh_CN":{"name":"/icons/zh=.png"}},
            "screenshots":{"phone":{
                "zh-HK":[{"name":"/zh/1.png"},{"name":"/zh/2.png"},{"name":"/zh/1.png"}],
                "en-US":[{"name":"/en/one.png"}]
            }}
        }""")
        val zh = fdroidArtwork(repo, pkg, metadata, Locale.SIMPLIFIED_CHINESE)
        assertEquals("https://example.org/fdroid/repo/icons/zh=.png", zh.icon?.url)
        assertEquals(listOf("zh/1.png", "zh/2.png"), zh.screenshots.map { it.path })
        val fallback = fdroidArtwork(repo, pkg, metadata, Locale.FRENCH)
        assertEquals("icons/icon.png", fallback.icon?.path)
        assertEquals("https://example.org/fdroid/repo/en/one.png", fallback.screenshots.single().url)
    }

    @Test fun legacyFieldsUseDensityAndActualLocaleDirectory() {
        val metadata = JSONObject("""{"icon":"demo.12.png","localized":{
            "fr":{"phoneScreenshots":[]},"en_US":{"phoneScreenshots":["one.png","../bad.jpg","two.jpg"]},
            "zh-CN":{"phoneScreenshots":["zh.png"]}}}""")
        val art = fdroidArtwork(repo, pkg, metadata, Locale.FRANCE)
        assertEquals("${repo.url}/icons-640/demo.12.png", art.icon?.url)
        assertEquals(listOf("one.png", "two.jpg").map { "${repo.url}/$pkg/en_US/phoneScreenshots/$it" },
            art.screenshots.map { it.url })
        assertEquals("$pkg/zh-CN/phoneScreenshots/zh.png",
            fdroidArtwork(repo, pkg, metadata, Locale.CHINESE).screenshots.single().path)
        val plain = fdroidArtwork(repo, pkg, JSONObject("""{"phoneScreenshots":["1.png"]}"""), Locale.FRANCE)
        assertEquals("$pkg/en-US/phoneScreenshots/1.png", plain.screenshots.single().path)
    }

    @Test fun invalidMediaNeverBecomesAnExternalRequest() {
        for (path in listOf("//other.org/file", "https://other.org/file", "icon/../file", "a%2fb", "a?b", "a#b", "a\\b", "")) {
            val metadata = JSONObject().put("icon", JSONObject().put("en", JSONObject().put("name", path)))
            assertNull(path, fdroidArtwork(repo, pkg, metadata, Locale.US).icon)
        }
        val metadata = JSONObject("""{"icon":{"en":{"name":"a.png","size":1048577}},
            "screenshots":{"phone":{"en":[{"name":"b.png","size":5242881},{"name":"c","sha256":"bad"}]},
            "sevenInch":{"en":[{"name":"tablet.png","size":5242880}]}}}""")
        val art = fdroidArtwork(repo, pkg, metadata, Locale.US)
        assertNull(art.icon)
        assertEquals("tablet.png", art.screenshots.single().path)
        assertEquals(Artwork(), fdroidArtwork(repo, pkg, null, Locale.US))
        assertThrows(Problem::class.java) { art.screenshots.single().copy(repo = repo.copy(url = "http://example.org")).url }
    }

    @Test fun keysIncludeRepositoryPinKindAndRevision() {
        val icon = RepoImage(repo, "icon.png", ImageKind.Icon)
        val key = imageCacheKey(icon)
        assertTrue(key.matches(Regex("[0-9a-f]{64}")))
        assertEquals(key, imageCacheKey(icon.copy()))
        for (changed in listOf(icon.copy(path = "other.png"), icon.copy(kind = ImageKind.Screenshot),
            icon.copy(repo = repo.copy(fingerprint = "b".repeat(64))), icon.copy(updated = 2L),
            icon.copy(repo = repo.copy(url = "https://other.org")), icon.copy(sha256 = "f".repeat(64)))) {
            assertNotEquals(key, imageCacheKey(changed))
        }
    }

    @Test fun avatarAndSampleSizeAreStableAndBounded() {
        assertEquals("NP", avatarLetters("NewPipe"))
        assertEquals("云端", avatarLetters(" 云端播放器"))
        assertEquals("9L", avatarLetters("9-lives"))
        assertEquals("?", avatarLetters("..."))
        assertEquals(Math.floorMod(pkg.hashCode(), 7), avatarIndex(pkg, 7))
        assertTrue(avatarIndex("polygenelubricants", 7) in 0..6)
        assertEquals(1, imageSample(72, 72, 320))
        assertEquals(4, imageSample(1080, 2400, 640))
        assertEquals(2, imageSample(2400, 1080, 1920))
        assertNull(imageSample(0, 1, 320))
        assertNull(imageSample(12000, 12000, 320))
    }
}
