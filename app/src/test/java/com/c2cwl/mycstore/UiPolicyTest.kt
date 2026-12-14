package com.c2cwl.mycstore

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import org.junit.Assert.*
import org.junit.Test

class UiPolicyTest {
    @Test fun untouchedUpgradesRemainOffAndExplicitSettingsWin() {
        assertTrue(initialAutomatic(emptyPreferences(), false))
        assertFalse(initialAutomatic(emptyPreferences(), true))
        assertFalse(initialAutomatic(preferencesOf(theme to 1), false))
        assertFalse(initialAutomatic(preferencesOf(automatic to false), false))
        assertTrue(initialAutomatic(preferencesOf(automatic to true), true))
        assertFalse(automaticEnabled(emptyPreferences()))
        assertTrue(automaticEnabled(preferencesOf(automatic to true)))
    }

    @Test fun intervalChoiceStoresHoursNotIndices() {
        assertEquals(listOf(1, 3, 6, 12), intervalHours)
        intervalHours.forEach { assertEquals(it, intervalHours(it)) }
        listOf(null, -1, 0, 2, 24).forEach { assertEquals(12, intervalHours(it)) }
    }

    @Test fun classifyWithErrorsFirstAndUnknownVersionsAsHints() {
        assertEquals(HomeGroup.Error, activityGroup("network", true, 1, 2))
        assertNull(activityGroup("", false, 3, 2))
        assertNull(activityGroup("", true, 1, 2))
        assertNull(activityGroup("", true, 2, 2))
        assertEquals(HomeGroup.Upgrade, activityGroup("", true, 3, 2))
        assertEquals(HomeGroup.Release, activityGroup("", true, null, 2))
        assertEquals(HomeGroup.Release, activityGroup("", true, 3, null))
    }

    @Test fun groupByCurrentTagAndPackage() {
        val release = Release("5", listOf(Asset(1, "app.apk", 1, null)), false, "").encode()
        val fd = Source(fdroidSourceKey("izzy", "org.test"), release)
        val project = Source("GitHub|0|a/b", release, pkg = "org.test", verifiedTag = "4", verifiedCode = 9)
        val current = project.copy(key = "GitLab|0|a/b", verifiedTag = "5", verifiedCode = 4)
        val unbound = Source("Codeberg|0|x/y", release)
        val error = Source("GitHub|0|x/y", error = "network")
        val groups = homeGroups(listOf(fd, project, current, unbound, error), listOf(
            Revision(project.key, "4", 0, 9, "org.test"),
            Revision(unbound.key, "5", 0, 8, "org.test")
        )) { if (it == "org.test") 4L else null }
        assertEquals(listOf(fd, unbound), groups[HomeGroup.Upgrade])
        assertEquals(listOf(project), groups[HomeGroup.Release])
        assertEquals(listOf(error), groups[HomeGroup.Error])
    }

    @Test fun onlyOpenExistingDetailFromExpectedAction() {
        val key = "GitHub|0|a/b"
        assertEquals(key, detailTarget(SHOW_DETAIL, key, setOf(key)))
        assertNull(detailTarget(SHOW_DETAIL, key, emptySet()))
        assertNull(detailTarget(SHOW_DETAIL, null, setOf(key)))
        assertNull(detailTarget(SHOW_DOWNLOADS, key, setOf(key)))
    }

    @Test fun projectAndAppPageChoices() {
        assertEquals(listOf("GitHub", "GitLab", "Codeberg"), linkChoices("a/b").map { it.kind })
        for (path in listOf("fdroid/index/apk", "packages")) {
            val url = "https://apt.izzysoft.de/$path/org.test"
            assertEquals(listOf(LinkChoice(FDROID_REPO_KIND, "izzy/org.test"), LinkChoice("JSON", url)), linkChoices(url))
        }
        for (locale in listOf("zh_Hans", "en")) {
            val url = "https://f-droid.org/$locale/packages/org.test/"
            assertEquals(listOf(LinkChoice("F-Droid", "org.test"), LinkChoice("JSON", url)), linkChoices(url))
        }
        for (url in listOf("org.test", "https://github.com/a/b", "https://f-droid.org/packages/org.test",
            "https://f-droid.org.evil/en/packages/org.test", "https://apt.izzysoft.de/packages/bad"))
            assertTrue(linkChoices(url).isEmpty())
    }

    @Test fun repositoryRequiresExplicitPinAndHttpsConversion() {
        val pin = "aB".repeat(32)
        for (scheme in listOf("fdroidrepos", "fdroidrepo", "https")) {
            val link = "$scheme://host/fdroid/repo?fingerprint=$pin"
            assertEquals(LinkChoice("repo", "https://host/fdroid/repo", pin), linkChoices(link).single())
            assertTrue(linkChoices(link.dropLast(1)).isEmpty())
            assertTrue(linkChoices(link + "&fingerprint=$pin").isEmpty())
        }
        assertTrue(linkChoices("http://host/fdroid/repo?fingerprint=$pin").isEmpty())
    }
}
