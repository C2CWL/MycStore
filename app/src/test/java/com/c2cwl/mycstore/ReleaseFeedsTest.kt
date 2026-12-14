package com.c2cwl.mycstore

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleaseFeedsTest {
    @Test fun pageSelectionAndMerging() {
        val first = JSONArray("""[{"draft":true,"published_at":"today"},{"draft":false,"prerelease":true,"published_at":null}]""")
        val second = JSONArray("""[{"draft":false,"published_at":"yesterday","tag_name":"v2","assets":[]}]""")
        assertFalse(githubPublished(first))
        assertTrue(githubPublished(second))
        assertNull(codebergRelease(first, false))
        assertTrue(requireNotNull(codebergRelease(first, true)).getBoolean("prerelease"))
        val merged = mergeReleasePages(listOf(first, second))
        assertEquals(3, JSONArray(merged).length())
        assertEquals("v2", normalize("Codeberg", merged, "a/b", false).getString("tag_name"))
        assertEquals("invalid", assertThrows(Problem::class.java) {
            normalize("Codeberg", first.toString(), "a/b", false)
        }.reason)
    }

    @Test fun gitlabMatchesOnlyFileEvidence() {
        fun link(path: String, name: String = "Binary", type: String = "other", direct: String = "") =
            gitlabApk(JSONObject().put("url", "https://gitlab.com/$path").put("name", name)
                .put("link_type", type).put("direct_asset_url", direct))
        assertEquals("a.APK", link("a.APK?token=abc")?.first)
        assertEquals("a.apk", link("get?filename=a%2Eapk")?.first)
        assertEquals("a.apk", link("get?file=sub%2Fa.apk")?.first)
        assertEquals("a.apk", link("get?response-content-disposition=attachment%3B%20filename%3D%22a.apk%22")?.first)
        assertEquals("app.apk", link("get", "Android app.apk (release)", "package")?.first)
        assertEquals("https://gitlab.com/direct", link("a.apk", direct = "https://gitlab.com/direct")?.second)
        assertEquals("https://gitlab.com/get", link("get", "app.apk", direct = "http://example.org")?.second)
        assertNull(link("get?description=a.apk"))
        assertNull(link("get?filename=a.apk.zip"))
        assertNull(link("get", "Android app.apk (release)"))
        assertNull(link("get", "apk installer", "package"))
        assertNull(link("get", "file.apk.exe", "package"))
    }

    @Test fun jsonDiagnosticsAreSpecificAndDisplayAsInvalid() {
        fun reason(raw: String): String {
            val error = assertThrows(Problem::class.java) { normalize("JSON", raw, "https://example.org/feed", false) }
            assertEquals("invalid", error.reason())
            return error.reason
        }
        assertEquals("json_missing_tag", reason("{}"))
        assertEquals("json_missing_files", reason("""{"tag":"1"}"""))
        val file = JSONObject().put("name", "a.apk").put("url", "https://example.org/a.apk")
            .put("size", 123).put("sha256", "a".repeat(64))
        for (field in listOf("name", "url", "size", "sha256")) {
            val broken = JSONObject(file.toString())
            broken.remove(field)
            assertEquals("json_file_1_$field", reason("""{"tag":"1","files":[{"name":"README"},$broken]}"""))
        }
        assertEquals(0, normalize("JSON", """{"tag":"1","files":[{"name":"notes.txt"}]}""",
            "https://example.org/feed", false).getJSONArray("assets").length())
    }
}
