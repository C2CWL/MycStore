package com.c2cwl.mycstore

import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class RecommendedReposTest {
    @Test fun recommendationsAreDistinctFromEachOtherAndBuiltIns() {
        assertEquals(37, recommendedRepos.size)
        val addresses = FdroidCatalog.defaults.map { fdroidRepoUrl(it.url) }.toMutableSet()
        for (repo in recommendedRepos) {
            val address = fdroidRepoUrl(repo.url)
            assertTrue(repo.name, addresses.add(address))
            assertEquals(repo.name, address, repo.url)
        }
    }

    @Test fun everyRecommendationPassesRepositoryReview() {
        val pin = Regex("[0-9A-F]{64}")
        for (repo in recommendedRepos) {
            assertTrue(repo.url, repo.name.isNotBlank() && repo.name.length <= 96)
            assertTrue(repo.name, repo.descriptionZh.isNotBlank() && repo.descriptionEn.isNotBlank())
            val uri = URI(repo.url)
            assertEquals(repo.name, "https", uri.scheme)
            assertFalse(repo.name, uri.host.isNullOrBlank())
            assertNull(repo.name, uri.rawUserInfo)
            assertNull(repo.name, uri.rawQuery)
            assertNull(repo.name, uri.rawFragment)
            assertTrue(repo.name, pin.matches(repo.fingerprint))
            assertEquals(repo.name, FdroidRepoInput(repo.name, repo.url, repo.fingerprint),
                reviewFdroidRepo(repo.name, repo.url, repo.fingerprint))
        }
    }

    @Test fun iconsStayInTheirOwnRepository() {
        for (repo in recommendedRepos) {
            val icon = repo.icon ?: continue
            assertEquals(repo.name, ImageKind.Icon, icon.kind)
            assertEquals(repo.name, "${repo.url}/${repo.iconPath}", icon.url)
        }
    }

    @Test fun addedStatusIgnoresHostCaseAndTrailingSlashesButPreservesPathCase() {
        val repo = FdroidRepo("test", "Renamed", "https://EXAMPLE.org/Apps/repo/", "ab".repeat(32), false)
        val added = AddedRepoUrls(listOf(repo))
        assertTrue("https://example.org/Apps/repo" in added)
        assertTrue("https://Example.ORG/Apps/repo//" in added)
        assertFalse("https://example.org/apps/repo" in added)
        assertFalse("https://example.org/Apps/archive" in added)
        assertFalse(repo.url in AddedRepoUrls(emptyList()))
    }

    @Test fun collaboraUsesTheFinalHostAndArchivesComeLast() {
        assertEquals("https://pkgs.collaboraoffice.com/downloads/fdroid/repo",
            recommendedRepos.single { it.name == "Collabora Office" }.url)
        assertEquals(listOf("F-Droid Archive", "Guardian Project Archive"), recommendedRepos.takeLast(2).map { it.name })
    }
}
