package com.c2cwl.mycstore

import com.c2cwl.mycstore.IconLayer.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IconPolicyTest {
    @Test fun manifestPrefersProductionModulesAndIgnoresTestAndBuildTrees() {
        val excluded = listOf("build/generated", "a/src/test", "app/src/androidTest", "test/src/main")
            .map { "$it/AndroidManifest.xml" }
        assertNull(manifestPath(excluded))
        val shallow = "client/src/main/AndroidManifest.xml"
        val android = "android/app/src/main/AndroidManifest.xml"
        val app = "app/src/main/AndroidManifest.xml"
        val others = excluded + listOf("deep/module/$shallow", shallow)
        assertEquals(shallow, manifestPath(others))
        assertEquals(android, manifestPath(others + android))
        assertEquals(app, manifestPath(others + android + app))
    }

    @Test fun onlyApplicationIconIsRead() {
        val xml = """<manifest>
            <!-- <application android:icon="@mipmap/ignored"/> -->
            <application android:roundIcon="@mipmap/round"
                android:icon = '@drawable/Brand_Logo'>
                <activity android:icon="@drawable/activity_icon"/>
            </application></manifest>"""
        assertEquals("brand_logo", declaredIcon(xml))
        assertEquals("app", declaredIcon("""<application android:icon="@mipmap/app"/>"""))
        assertNull(declaredIcon("""<application><activity android:icon="@drawable/other"/></application>"""))
        assertNull(declaredIcon("""<application android:icon="@string/icon"/>"""))
    }

    @Test fun declaredNameWinsAndEachStemKeepsOnlyItsHighestDensity() {
        val declared = "app/res/drawable/other.png"
        val largest = "res/mipmap-xxxhdpi-v26/ic_launcher.webp"
        val round = "res/mipmap-xxxhdpi/ic_launcher_round.png"
        val foreground = "res/drawable-xxxhdpi/ic_launcher_foreground.webp"
        val square = "drawable-mdpi/app_icon.png"
        val store = "fastlane/metadata/android/en-US/images/icon.png"
        val paths = listOf(foreground, round, "res/mipmap-xxhdpi/ic_launcher.png", square, store, largest,
            "res/drawable-xhdpi/ic_launcher.png", declared, largest)
        assertEquals(listOf(declared, largest, store, square, round, foreground), rankIconPaths(paths, "other"))
        assertFalse(declared in rankIconPaths(paths, null))
    }

    @Test fun storeArtworkLocaleAndDensityBreakTies() {
        val en = "metadata/en/images/icon.jpg"
        val us = "metadata/en-US/images/icon.webp"
        val fr = "metadata/fr/images/icon.png"
        val launcher = "mipmap-xxhdpi/icon.png"
        assertEquals(listOf(launcher, us), rankIconPaths(listOf(fr, en, us, launcher), null))
        assertEquals(listOf(en), rankIconPaths(listOf(fr, en), null))
        val ordered = listOf("xxxhdpi", "xxhdpi", "xhdpi", "hdpi", "mdpi", "ldpi", "nodpi")
            .mapIndexed { i, density -> "drawable-$density/icon_$i.png" }
        assertEquals(ordered, rankIconPaths(ordered.reversed(), null))
    }

    @Test fun rejectNonLaunchersAndBackgroundLayersAndBoundTheList() {
        val skip = listOf("background", "monochrome", "notification", "splash", "banner", "feature",
            "badge", "store", "source", "back", "bg").map { "mipmap/ic_launcher_$it.png" } +
            listOf("drawable/something.png", "mipmap/icon.xml", "drawable/app_icon.jpg", "assets/ic_launcher.webp",
                "res/../drawable/icon.png", "metadata/en/images/icon.xml")
        val kept = listOf("drawable/icon_round.png", "drawable/appicon_fg.webp", "mipmap/launcher_fore.png")
        assertEquals(kept, rankIconPaths(skip + kept, null))
        assertEquals(12, rankIconPaths((1..20).map { "mipmap/icon$it.png" }, null).size)
    }

    @Test fun failedDecodesAdvanceOnlyThroughThreeDistinctCandidates() {
        val tried = mutableListOf<String>()
        val paths = listOf("html", "html", "missing", "valid", "extra")
        fun load(name: String): String? {
            tried.add(name)
            return name.takeIf { it == "valid" }
        }
        assertEquals("valid", tryIconCandidates(paths, ::load))
        assertEquals(listOf("html", "missing", "valid"), tried)
        tried.clear()
        assertNull(tryIconCandidates(listOf("bad") + paths, ::load))
        assertEquals(listOf("bad", "html", "missing"), tried)
    }

    @Test fun projectUrlsEscapeSegmentsAndOnlyPublicGithubHasAnAvatar() {
        val github = requireNotNull(iconProject("GitHub|1|owner/name"))
        assertEquals("https://api.github.com/repos/owner/name/git/trees/HEAD?recursive=1", github.treeUrl(1))
        assertEquals("https://raw.githubusercontent.com/owner/name/HEAD/a%20b/c%23%2B.png", github.rawUrl("a b/c#+.png"))
        assertEquals("https://github.com/owner.png", github.avatar)
        assertThrows(IllegalArgumentException::class.java) { github.rawUrl("../escape.png") }
        val lab = requireNotNull(iconProject("GitLab|0|org/sub/MyApp"))
        assertEquals("https://gitlab.com/api/v4/projects/org%2Fsub%2FMyApp/repository/tree?recursive=true&ref=HEAD&per_page=100&page=2",
            lab.treeUrl(2))
        assertEquals("https://gitlab.com/org/sub/MyApp/-/raw/HEAD/res/icon.png", lab.rawUrl("res/icon.png"))
        assertNull(lab.avatar)
        val berg = requireNotNull(iconProject("Codeberg|0|owner/app"))
        assertEquals("https://codeberg.org/api/v1/repos/owner/app/git/trees/HEAD?recursive=true&per_page=1000&page=3",
            berg.treeUrl(3))
        assertEquals("https://codeberg.org/owner/app/raw/HEAD/icon.png", berg.rawUrl("icon.png"))
        assertNull(berg.avatar)
    }

    @Test fun jsonHintsAreOptionalAndNeverTreatArbitraryHostsAsGithub() {
        val url = "https://example.org/app/feed.json"
        assertEquals(IconHints(null, null), jsonIconHints(url, JSONObject()))
        val hints = jsonIconHints(url, JSONObject().put("icon", "logo.png")
            .put("repository", "https://gitlab.com/org/team/app.git"))
        assertEquals("https://example.org/app/logo.png", hints.image)
        assertEquals(IconProject("gitlab.com", "org/team/app"), hints.project)
        val invalid = JSONObject().put("iconUrl", "http://example.org/logo.png")
            .put("repo", "https://github.com.evil.example/o/r")
        assertEquals(IconHints(null, null), jsonIconHints(url, invalid))
        assertEquals(IconProject("codeberg.org", "o/r"),
            jsonIconHints(url, JSONObject().put("homepage", "https://codeberg.org/o/r/")).project)
        assertEquals("https://github.com/o.png",
            jsonIconHints("https://raw.githubusercontent.com/o/r/main/feed.json", JSONObject()).project?.avatar)
    }

    @Test fun cacheUsesTagAndSevenDaysForBothHitsAndMisses() {
        val week = 7L * 24 * 3_600_000
        for (url in listOf("https://example.org/icon.png", null)) {
            val record = IconRecord("v1", 123L, url)
            assertTrue(record.fresh("v1", 123L + week - 1))
            assertFalse(record.fresh("v1", 123L + week))
            assertFalse(record.fresh("v2", 124L))
            assertTrue(record.fresh("", 124L))
            assertFalse(record.fresh("v1", 122L))
        }
    }

    @Test fun transientFailuresBackOffSeparatelyFromGlobalLimits() {
        val hour = 3_600_000L
        listOf(1, 2, 4, 8, 16, 24, 24).forEachIndexed { i, hours ->
            val record = IconRecord("v1", 10L, null, i + 1)
            assertTrue(record.fresh("v1", 9L + hours * hour))
            assertFalse(record.fresh("v1", 10L + hours * hour))
        }
        assertEquals(0L, iconPauseUntil(500, null, null, null, 1000L))
        assertEquals(0L, iconPauseUntil(200, 10, 100L, null, 1000L))
        assertEquals(100_000L, iconPauseUntil(200, 0, 100L, null, 1000L))
        assertEquals(100_000L, iconPauseUntil(429, null, 100L, "15", 1000L))
        assertEquals(121_000L, iconPauseUntil(403, null, 100L, "120", 1000L))
        assertEquals(1000L + hour, iconPauseUntil(403, null, null, null, 1000L))
        assertEquals(21_000L, iconPauseUntil(503, null, null, "20", 1000L))
    }

    @Test fun localRequiresCompatibleSignerAndProjectsAreLazy() {
        val signer = "a".repeat(64)
        assertEquals(listOf(Installed, Archive, Index, Letters), iconOrder(listOf(signer), signer, true, "F-Droid"))
        assertEquals(listOf(Archive, Index, Letters), iconOrder(listOf(signer), "b".repeat(64), true, "F-Droid"))
        assertEquals(listOf(Installed, Archive, Letters), iconOrder(emptyList(), signer, false, "GitHub"))
        assertEquals(listOf(Archive, Index, Letters), iconOrder(emptyList(), null, true, "GitHub"))
        assertEquals(listOf(Archive, Repository, Developer, Letters), iconOrder(emptyList(), null, false, "GitHub"))
        assertEquals(listOf(Archive, Repository, Letters), iconOrder(emptyList(), null, false, "GitLab"))
        assertEquals(listOf(Archive, Letters), iconOrder(emptyList(), null, false, FDROID_REPO_KIND))
    }
}
