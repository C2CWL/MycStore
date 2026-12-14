package com.c2cwl.mycstore

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class VersionFeedTest {
    @Test fun gitlabUsesOnlyExplicitSuffixesOrUpcoming() {
        for (suffix in listOf("alpha", "beta", "RC", "pre", "preview", "dev")) {
            for (number in listOf("", ".12", "2")) assertTrue(gitlabPrerelease("v2.0-$suffix$number", false))
        }
        for (tag in listOf("1.0", "beta-tools-2.0", "v2.0-pretty", "v2.0-alpha.x", "device", "1.0-rc-1")) {
            assertFalse(gitlabPrerelease(tag, false))
            assertTrue(gitlabPrerelease(tag, true))
        }
    }

    @Test fun githubIgnoresDraftsAndUnpublishedItemsAndBoundsPagination() = runBlocking {
        val requests = mutableListOf<String>()
        val feed = projectFeed("GitHub", "owner/app") { url ->
            requests.add(url)
            JSONArray().apply {
                repeat(30) { index ->
                    put(JSONObject().put("draft", index == 0).put("tag_name", "${requests.size}.$index")
                        .put("prerelease", index == 2).put("published_at",
                            if (index == 1) JSONObject.NULL else "2026-12-14T06:32:45Z"))
                }
            }.toString()
        }
        assertEquals(3, requests.size)
        assertEquals("https://api.github.com/repos/owner/app/releases?per_page=30&page=3", requests.last())
        assertEquals(84, feed.size)
        assertEquals("1.2", feed.first().data.getString("tag_name"))
        assertTrue(feed.first().preview)
        assertEquals(Instant.parse("2026-12-14T06:32:45Z").toEpochMilli(), feed.first().published)
    }

    @Test fun codebergFallbackAndGitlabSubgroupsAndOrder() = runBlocking {
        val codeberg = projectFeed("Codeberg", "owner/app") {
            assertTrue(it.endsWith("?page=1&limit=20"))
            """[{"draft":true},{"prerelease":true,"tag_name":"2.0","created_at":"2026-12-14T14:32:45+08:00"}]"""
        }.single()
        assertTrue(codeberg.preview)
        assertEquals(Instant.parse("2026-12-14T06:32:45Z").toEpochMilli(), codeberg.published)
        val gitlab = projectFeed("GitLab", "group/sub/app") {
            assertTrue(it.contains("group%2Fsub%2Fapp/releases?per_page=30"))
            """[{"tag_name":"1.0","released_at":"2025-11-01T08:00:00Z"},
                {"tag_name":"v2-rc.1","released_at":"2026-11-01T08:00:00Z"},
                {"tag_name":"3.0","upcoming_release":true,"released_at":"2027-01-01T00:00:00Z"}]"""
        }
        assertEquals(listOf("3.0", "v2-rc.1", "1.0"), gitlab.map { it.data.getString("tag_name") })
        assertEquals(listOf(true, true, false), gitlab.map { it.preview })
        assertFalse(projectFeed("JSON", "https://example.org/feed") { """{"prerelease":true}""" }.single().preview)
    }

    @Test fun updateCheckStopsPagingOnceEligibleReleaseFound() = runBlocking {
        val requests = mutableListOf<String>()
        val feed = projectFeed("GitHub", "owner/app", { items -> items.any { !it.preview } }) { url ->
            requests.add(url)
            JSONArray().apply {
                repeat(30) { index ->
                    put(JSONObject().put("draft", false).put("tag_name", "${requests.size}.$index")
                        .put("prerelease", requests.size == 1).put("published_at", "2026-12-14T06:32:45Z"))
                }
            }.toString()
        }
        assertEquals(2, requests.size)
        assertEquals(60, feed.size)
    }

    @Test fun releaseTimeFollowsPhoneZoneAcrossMidnight() {
        val time = Instant.parse("2026-12-14T06:32:45Z").toEpochMilli()
        assertEquals("2026/12/14 14:32", formatReleaseTime(time, ZoneId.of("Asia/Shanghai"), false))
        assertEquals("2026/12/14 06:32", formatReleaseTime(time, ZoneId.of("UTC"), false))
        assertEquals("2026/12/13 22:32", formatReleaseTime(time, ZoneId.of("America/Los_Angeles"), false))
        assertEquals("2026/12/13", formatReleaseTime(time, ZoneId.of("America/Los_Angeles"), true))
    }

    @Test fun platformNames() {
        assertEquals("7.0", androidVersion(24))
        assertEquals(listOf("8.0", "8.1", "9", "10", "11", "12", "12L", "13", "14", "15", "16"),
            (26..36).map(::androidVersion))
        assertEquals("API 99", androidVersion(99))
    }

    @Test fun deriveOnlyTrustedLinks() {
        for ((kind, root) in listOf("GitHub" to "https://github.com", "Codeberg" to "https://codeberg.org")) {
            assertEquals(InfoLinks("$root/a/b", "$root/a/b/issues"), infoLinks(kind, "a/b", null, null))
        }
        val repo = "https://gitlab.com/group/sub/app"
        assertEquals(InfoLinks(repo, "$repo/-/issues"), infoLinks("GitLab", "group/sub/app", null, null))
        val site = "https://example.org"
        for (kind in listOf("F-Droid", "IzzyOnDroid", FDROID_REPO_KIND)) {
            assertEquals(InfoLinks(site, "$site/issues"), infoLinks(kind, "org.app", site, "$site/issues"))
            assertEquals(InfoLinks(null, "$site/issues"), infoLinks(kind, "org.app", null, "$site/issues"))
            assertEquals(InfoLinks(), infoLinks(kind, "org.app", "http://example.org", "javascript:alert(1)"))
            assertEquals(InfoLinks(), infoLinks(kind, "org.app", "https://a@host", "$site/" + "a".repeat(1024)))
        }
        assertEquals(InfoLinks(), infoLinks("GitLab", "../project", null, null))
        assertEquals(InfoLinks(), infoLinks("JSON", site, site, site))
    }
}
