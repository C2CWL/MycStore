package com.c2cwl.mycstore

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ScanPolicyTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val app = LocalApp("org.example.reader", "Reader", a)
    private val fdroid = FdroidRepo("fdroid", "F-Droid", "https://example.org/repo", b, true)
    private val izzy = fdroid.copy(id = "izzy")
    private val custom = fdroid.copy(id = "custom", builtIn = false)
    private val signed = ScanCandidate(fdroid, app.pkg, listOf(listOf(a)))

    private val allSources = ScanSources(listOf(fdroid, izzy, custom), false)

    private fun match(local: LocalApp, vararg candidates: ScanCandidate) =
        matchScan(local, candidates.groupBy { it.pkg })

    @Test fun filtersByNameOrPackageIgnoringCaseAndSurroundingSpaces() {
        val books = LocalApp("org.library.books", "Book Shelf")
        val apps = listOf(app, books)
        assertEquals(listOf(books), filterScanApps(apps, "  sHeLf "))
        assertEquals(listOf(app), filterScanApps(apps, "EXAMPLE.RE"))
        assertEquals(apps, filterScanApps(apps, "  "))
        assertTrue(filterScanApps(apps, "[.*]").isEmpty())
    }

    @Test fun bulkActionsOnlyChangeSearchResultsAndCountEachPackageOnce() {
        val notes = LocalApp("org.notes", "Notes")
        val second = LocalApp("org.books", "Reader")
        val apps = listOf(app, notes, second)
        val readers = filterScanApps(apps, "reader")
        val initial = ScanSelection().change(listOf(notes), true)
        val all = initial.change(readers, true).change(readers, true)
        assertEquals(3, all.count)
        assertTrue(all.canFind(allSources))
        assertEquals(apps, all.selectedApps(apps))
        assertEquals(all, all.change(emptyList(), false))
        assertEquals(initial, all.change(readers, false))
        assertEquals(1, initial.count)
    }

    @Test fun refreshingAvailableAppsDropsRemovedSelectionsAndDoesNotRestoreThem() {
        val system = LocalApp("org.system", "System")
        val removed = LocalApp("org.removed", "Removed")
        val apps = listOf(app, system, removed)
        val selected = ScanSelection().change(apps, true)
        val refreshed = selected.retainAvailable(listOf(app.copy(name = "Renamed"), LocalApp("org.new", "New")))
        assertEquals(setOf(app.pkg), refreshed.packages)
        assertEquals(refreshed, refreshed.retainAvailable(apps))
        assertFalse(refreshed.retainAvailable(emptyList()).canFind(allSources))
    }

    @Test fun onlySelectedAppsAreMatchedAndOnlySelectedMissesReachGithub() {
        val missing = LocalApp("org.notes", "Notes")
        val skipped = app.copy(pkg = "org.ignored")
        val apps = listOf(skipped, app, missing, LocalApp("org.other", "Other"))
        val selected = ScanSelection().change(listOf(missing, app), true)
        val index = listOf(signed, signed.copy(pkg = skipped.pkg)).groupBy { it.pkg }
        val rows = selected.selectedApps(apps).map { matchScan(it, index) }
        assertEquals(listOf(app, missing), rows.map { it.local })
        assertEquals(listOf(ScanGroup.Signed, ScanGroup.Missing), rows.map { it.group })
        assertEquals(listOf(missing), ScanSources(emptyList(), true).nextGithubBatch(rows, emptySet()).map { it.local })
    }

    @Test fun cannotFindSourcesInitiallyOrAfterClearingSelection() {
        val apps = listOf(app)
        val cleared = ScanSelection().change(apps, true).change(apps, false)
        for (selection in listOf(ScanSelection(), cleared)) {
            assertEquals(0, selection.count)
            assertFalse(selection.canFind(allSources))
            assertTrue(selection.selectedApps(apps).isEmpty())
        }
    }

    @Test fun signsOneVersionAtATimeAndRequiresEveryCurrentSigner() {
        val multiple = signed.copy(signers = listOf(listOf(b, a)))
        val both = app.copy(signer = "$a\n$b")
        assertEquals(ScanGroup.Signed, match(both, multiple).group)
        assertEquals(ScanGroup.Review, match(app, multiple).group)
        assertEquals(ScanGroup.Review, match(both, signed).group)
        val separate = signed.copy(signers = listOf(listOf(b), listOf(a.uppercase())))
        assertEquals(ScanGroup.Review, match(both, separate).group)
        assertTrue(match(app, separate).selectedByDefault)
        assertFalse(match(app.copy(signer = b), signed).selectedByDefault)
    }

    @Test fun mismatchesAndMissingSignersAreForReviewOnly() {
        for (signers in listOf(emptyList(), listOf(listOf(b)), listOf(listOf("bad")))) {
            val result = match(app, signed.copy(signers = signers))
            assertEquals(ScanGroup.Review, result.group)
            assertFalse(result.selectedByDefault)
            assertFalse(result.selectable)
        }
        assertEquals(ScanGroup.Review, match(app.copy(signer = ""), signed).group)
        assertEquals(ScanGroup.Missing, match(app, signed.copy(pkg = "org.other.reader")).group)
    }

    @Test fun unsignedApkIsOnlyAScanHintAndCannotEnterTheSubscriptionSnapshot() {
        val version = JSONObject().put("file", JSONObject().put("name", "reader.apk").put("sha256", a).put("size", 10))
            .put("manifest", JSONObject().put("versionCode", 1))
        val data = JSONObject().put("versions", JSONObject().put(a, version))
        val packages = JSONObject().put(app.pkg, data).put("org.other.reader", data)
        val index = FdroidCachedIndex(123L, b, JSONObject().put("packages", packages))
        val result = index.scanCatalog(fdroid, setOf(app.pkg))
        assertTrue(result.entries.isEmpty())
        assertEquals(ScanGroup.Review, match(app, result.candidates.single()).group)
        assertTrue(index.snapshot(fdroid).apps.isEmpty())
        version.getJSONObject("manifest").put("signer", JSONObject().put("sha256", org.json.JSONArray().put(a)))
        val verified = index.scanCatalog(fdroid, setOf(app.pkg))
        assertEquals(setOf(app.pkg), verified.entries.keys)
        assertTrue(match(app, verified.candidates.single()).selectedByDefault)
    }

    @Test fun signerWinsThenBuiltInPriorityThenStableCustomId() {
        val second = signed.copy(repo = izzy)
        val other = signed.copy(repo = custom)
        val wrong = signed.copy(signers = listOf(listOf(b)))
        val all = match(app, other, second, signed)
        assertEquals(fdroid, all.candidate?.repo)
        assertEquals(2, all.others)
        assertEquals(izzy, match(app, other, wrong, second).candidate?.repo)
        assertEquals(custom, match(app, wrong, other).candidate?.repo)
        assertEquals(custom, match(app, other.copy(repo = custom.copy(id = "xyz")), other).candidate?.repo)
        assertEquals(fdroid, match(app, wrong.copy(repo = izzy), wrong).candidate?.repo)
    }

    @Test fun strippedSuffixNeverUpgradesAWeakMatchOrOverridesExactPackage() {
        for (suffix in "gh github fdroid foss dev debug play beta lite pro free".split(' ')) {
            val variant = app.copy(pkg = "${app.pkg}.$suffix")
            val weak = match(variant, signed)
            assertTrue(weak.similar)
            assertEquals(ScanGroup.Review, weak.group)
            assertFalse(weak.selectedByDefault)
            assertEquals("FDroidRepo|0|fdroid/${app.pkg}", weak.key)
            assertTrue(match(variant, signed, signed.copy(pkg = variant.pkg, repo = custom)).selectedByDefault)
        }
        assertNull(basePackage("reader.dev"))
        assertNull(basePackage("org.reader.stable"))
    }

    @Test fun excludesLegacyRepoBoundAndUnambiguousInspectedPackages() {
        val project = Source("GitHub|0|owner/app")
        val rows = listOf(Source("F-Droid|0|org.legacy"), Source("FDroidRepo|0|izzy/org.modern"),
            Source("GitLab|0|owner/test", pkg = "org.bound"), project)
        val inspected = listOf(Revision(project.key, "1", 1L, 1L, "org.inspected"))
        val excluded = subscribedPackages(rows, inspected)
        assertEquals(setOf("org.legacy", "org.modern", "org.bound", "org.inspected"), excluded)
        assertFalse("org.inspected" in subscribedPackages(rows, inspected + inspected.single().copy(pkg = "org.other")))
        for (pkg in excluded + "org.self")
            assertFalse(includePackage(pkg, "org.self", excluded, false, false, "/data/app", true))
    }

    @Test fun protectsSystemPackagesExceptUpdatedAppsWithExplicitOptIn() {
        fun include(system: Boolean, updated: Boolean, path: String, optIn: Boolean) =
            includePackage(app.pkg, "org.self", emptySet(), system, updated, path, optIn)
        assertTrue(include(false, false, "/data/app", false))
        assertFalse(include(true, false, "/system/app", false))
        assertTrue(include(true, false, "/system/app", true))
        assertFalse(include(false, true, "/data/app", false))
        for (dir in listOf("priv-app", "framework", "vendor", "odm", "oem")) {
            val path = "/system/$dir/Reader/base.apk"
            assertFalse(include(true, false, path, true))
            assertFalse(include(true, true, path, false))
            assertTrue(include(true, true, path, true))
        }
    }

    @Test fun scoresOnlyUsefulNamesAndValidatesProjectKeys() {
        val local = LocalApp("com.github.android.reader", "Reader", a)
        assertEquals("reader", scanQuery(local))
        assertEquals("Reader", scanQuery(local.copy(pkg = "org.reader.foss")))
        assertEquals(100, repositoryScore(local, "owner/Reader"))
        assertEquals(50, repositoryScore(local, "ReaderPlus"))
        assertEquals(30, repositoryScore(local, "read"))
        assertEquals(0, repositoryScore(local, "android"))
        assertNull(bestRepository(local, listOf("owner/unrelated", "../reader", "owner/reader/path")))
        assertNull(bestRepository(local, List(5) { "owner/unrelated" } + "owner/reader"))
        val best = bestRepository(local, listOf("me/ReaderPlus", "Owner/Reader"))
        assertEquals("owner/reader", best)
        val guess = ScanRow(local, ScanGroup.Github, github = best)
        assertFalse(guess.selectedByDefault)
        assertEquals("GitHub|0|owner/reader", guess.key)
        assertEquals("FDroidRepo|0|fdroid/${app.pkg}", match(app, signed).key)
    }

    @Test fun onlySearchesUnmatchedAppsAndAdvancesPastTheFirstTwenty() {
        val missing = List(24) { match(app.copy(pkg = "org.reader.app$it")) }
        val rows = listOf(match(app, signed), match(app.copy(signer = b), signed),
            ScanRow(app, ScanGroup.Github, github = "owner/reader")) + missing
        val first = ScanSources(emptyList(), true).nextGithubBatch(rows, emptySet())
        assertEquals(missing.take(20), first)
        assertEquals(missing.drop(20), ScanSources(emptyList(), true).nextGithubBatch(rows, first.map { it.local.pkg }.toSet()))
    }

    @Test fun throttleReservesFiveAndRespectsBothServerDeadlines() {
        assertEquals(0L, scanSearchDelay(null, 1000L, false))
        assertEquals(6000L, scanSearchDelay(1000L, 1000L, false))
        assertEquals(1L, scanSearchDelay(1000L, 6999L, false))
        assertEquals(2000L, scanSearchDelay(1000L, 1000L, true))
        assertEquals(0L, scanSearchDelay(1000L, 3000L, true))
        assertEquals(0L, scanPauseUntil(200, 6, 10, null, 1000))
        assertEquals(10000L, scanPauseUntil(200, 5, 10, null, 1000))
        assertTrue(scanPauseUntil(200, 0, null, null, 1000) > 1000)
        assertEquals(10000L, scanPauseUntil(403, 7, 10, "2", 1000))
        assertEquals(16000L, scanPauseUntil(429, null, 10, "15", 1000))
    }

    @Test fun cacheExpiresAtSevenDaysAndRejectsFutureRecords() {
        val week = 7 * 24 * 60 * 60_000L
        assertTrue(scanCacheFresh(1000, 1000))
        assertTrue(scanCacheFresh(1000, 999 + week))
        assertFalse(scanCacheFresh(1000, 1000 + week))
        assertFalse(scanCacheFresh(1000, 999))
    }

    @Test fun defaultSourcesAreAllSyncedReposWithGithubUnchecked() {
        val state = FdroidUiState(repos = listOf(fdroid, izzy, custom), timestamps = mapOf("fdroid" to 10L, "izzy" to 20L))
        val sources = state.scanSources(null)
        assertEquals(listOf(fdroid, izzy), sources.offline)
        assertFalse(sources.github)
        assertFalse(state.hasScanCache(custom))
        assertTrue(state.hasScanCache(fdroid))
    }

    @Test fun savedSourcesIgnoreRemovedReposAndKeepExplicitEmptyChoice() {
        val state = FdroidUiState(repos = listOf(fdroid, custom),
            timestamps = mapOf("fdroid" to 10L, "izzy" to 20L, "custom" to 30L))
        val saved = state.scanSources(setOf("izzy", "custom", SCAN_GITHUB, "removed"))
        assertEquals(listOf(custom), saved.offline)
        assertTrue(saved.github)
        assertEquals(setOf("custom", SCAN_GITHUB), saved.ids)
        val none = state.scanSources(emptySet())
        assertTrue(none.ids.isEmpty())
        assertFalse(ScanSelection().change(listOf(app), true).canFind(none))
        assertFalse(ScanSelection().canFind(allSources))
        assertTrue(ScanSelection().change(listOf(app), true).canFind(ScanSources(emptyList(), true)))
    }

    @Test fun githubBatchIsEmptyUnlessGithubIsSelected() {
        val missing = listOf(ScanRow(app, ScanGroup.Missing))
        assertTrue(ScanSources(listOf(fdroid), false).nextGithubBatch(missing, emptySet()).isEmpty())
        assertEquals(missing, ScanSources(emptyList(), true).nextGithubBatch(missing, emptySet()))
    }

    @Test fun onlySelectedSourcesAreLoadedAndGithubOnlyLoadsNothing() = kotlinx.coroutines.runBlocking {
        val loaded = mutableListOf<String>()
        val load: suspend (FdroidRepo, Set<String>) -> ScanCatalog? = { repo, _ ->
            loaded += repo.id
            ScanCatalog(emptyMap(), listOf(ScanCandidate(repo, app.pkg, listOf(listOf(a)))))
        }
        val only = ScanSources(listOf(izzy), false).matchTargets(listOf(app), emptySet(), load) { a }
        assertEquals(listOf("izzy"), loaded)
        assertEquals(izzy, only.rows.single().candidate?.repo)
        loaded.clear()
        val githubOnly = ScanSources(emptyList(), true).matchTargets(listOf(app), emptySet(), load) { a }
        assertTrue(loaded.isEmpty())
        assertEquals(ScanGroup.Missing, githubOnly.rows.single().group)
    }
}
