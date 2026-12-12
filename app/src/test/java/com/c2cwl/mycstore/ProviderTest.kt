package com.c2cwl.mycstore

import org.junit.Assert.*
import org.junit.Test

class ProviderTest {
    @Test fun backupIsDataNotAuthority() {
        val source = Source("GitHub|1|owner/app", ignored = "v3", signer = "fingerprint", pkg = "org.example", release = "private notes")
        val text = backup(listOf(source, source))
        assertFalse(text.contains("fingerprint"))
        assertFalse(text.contains("private notes"))
        assertEquals(listOf(Source(source.key, ignored = "v3")), restore(text))
        assertThrows(IllegalArgumentException::class.java) { restore(text.replace("owner", "..")) }
        assertThrows(IllegalArgumentException::class.java) { sourceKey("JSON", "http://example.org/", false) }
        assertThrows(IllegalArgumentException::class.java) { sourceKey("JSON", "https://example.org/x?token=a", false) }
    }
    @Test fun adapters() {
        val fd = normalize("F-Droid", """{"packageName":"org.example","suggestedVersionCode":42,
            "packages":[{"versionCode":42,"versionName":"1.2"}]}""", "org.example", false)
        assertEquals("42", fd.getString("tag_name"))
        assertEquals("https://f-droid.org/repo/org.example_42.apk", fd.getJSONArray("assets").getJSONObject(0).getString("url"))
        val gitlab = normalize("GitLab", """{"tag_name":"v1","assets":{"links":[{"name":"Binary","url":"https://gitlab.com/app.apk"}]}}""", "a/b", false)
        assertEquals("app.apk", gitlab.getJSONArray("assets").getJSONObject(0).getString("name"))
        val codeberg = normalize("Codeberg", """[{"draft":true},{"prerelease":true},{"tag_name":"stable","assets":[]}]""", "a/b", false)
        assertEquals("stable", codeberg.getString("tag_name"))
    }
    @Test fun customRequiresDigestAndSameOrigin() {
        fun custom(host: String, hash: String) = normalize("JSON", """{"tag":"1","files":[{"url":"https://$host/1.apk",
            "name":"1.apk","size":123,"sha256":"$hash"}]}""", "https://example.org/app.json", false)
        val hash = "a".repeat(64)
        assertThrows(IllegalArgumentException::class.java) { custom("example.org", "bad") }
        assertThrows(IllegalArgumentException::class.java) { custom("other.org", hash) }
        assertEquals(1, custom("example.org", hash).getJSONArray("assets").length())
    }
}
