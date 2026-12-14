package com.c2cwl.mycstore

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import com.c2cwl.mycstore.PrereleasePolicy.*
import org.junit.Assert.*
import org.junit.Test

class PrereleasePolicyTest {
    private val stableKey = "GitHub|0|owner/app"
    private val previewKey = "Codeberg|1|owner/app"
    private val source = Source(stableKey)
    private val file = Asset(1, "app.apk", 12, null)
    private fun version(tag: String, preview: Boolean = false) =
        VersionEntry(Release(tag, listOf(file), preview, ""))

    @Test fun existingAndNewSubscriptionsUseDifferentDefaults() {
        assertEquals(BOTH, prereleasePolicy(previewKey))
        assertEquals(HIDDEN, prereleasePolicy(stableKey))
        assertEquals(HIDDEN, prereleasePolicy("GitLab|0|group/app"))
        assertEquals(HIDDEN, emptyPreferences().newPolicy(stableKey))
        val settings = preferencesOf(defaultPrerelease to ONLY.name, prereleaseKey(previewKey) to SHOWN.name)
        assertEquals(SHOWN, settings.policy(previewKey))
        assertEquals(BOTH, settings.policyFor(previewKey, null))
        assertEquals(ONLY, settings.policyFor(stableKey, null))
        assertEquals(HIDDEN, settings.policyFor(stableKey, source))
        assertEquals(HIDDEN, prereleasePolicy(previewKey, "HIDDEN"))
        assertEquals(previewKey, validateKey(previewKey))
        assertEquals("GitLab|0|group/sub/app", sourceKey("GitLab", "group/sub/app", true))
    }

    @Test fun backupRoundTripDoesNotTrustCredentialsOrReplaceTheKey() {
        val row = Source(previewKey, ignored = "v3")
        for (choice in PrereleasePolicy.entries) {
            val prefs = preferencesOf(prereleaseKey(previewKey) to choice.name)
            val text = backup(listOf(row.copy(signer = "private", pkg = "org.example")), prefs)
            assertFalse(text.contains("private"))
            assertEquals(RestoredSource(row, choice), restoreSubscriptions(text).single())
        }
        val old = """{"schema":1,"sources":[{"key":"$previewKey","ignored":"v3"},{"key":"$stableKey","ignored":""}]}"""
        assertEquals(listOf(BOTH, HIDDEN), restoreSubscriptions(old).map { it.policy })
    }

    @Test fun visibleAndAutomaticChannelsDiffer() {
        val stable = version("1.9.1")
        val beta = version("v2.0-beta1", true)
        val mixed = VersionList(listOf(stable, beta, version("1.8.9")))
        assertFalse(HIDDEN.visible(true))
        assertTrue(SHOWN.visible(true))
        assertTrue(ONLY.visible(false))
        assertEquals(stable, mixed.recommended(HIDDEN, null, source))
        assertEquals(stable, mixed.recommended(SHOWN, null, source))
        assertEquals(beta, mixed.recommended(BOTH, null, source))
        assertEquals(beta, mixed.recommended(ONLY, null, source))
        val newerStable = version("2.0")
        val withStable = VersionList(listOf(newerStable, beta))
        assertEquals(newerStable, withStable.recommended(BOTH, null, source))
        assertEquals(beta, withStable.recommended(ONLY, null, source))
        val local = Identity("org.example", 20, "abc", "2.0-beta1")
        assertNull(mixed.recommended(HIDDEN, local, source))
        assertNull(mixed.recommended(SHOWN, local, source))
        assertNull(mixed.recommended(BOTH, local.copy(name = "2.1"), source))
        assertEquals(beta, mixed.recommended(BOTH, local, source))
        assertTrue(beta.installedOn(local))
        assertTrue(stable.release.olderThan(local, signed = false))
    }

    @Test fun singleChannelFallbackAndNumericComparison() {
        val stable = version("v1.10.0")
        val beta = version("v1.11-rc.10", true)
        val stableOnly = VersionList(listOf(version("1.9.99"), stable))
        val betaOnly = VersionList(listOf(version("1.11-rc.2", true), beta))
        for (policy in PrereleasePolicy.entries) {
            assertEquals(stable, stableOnly.recommended(policy, null, source))
            assertEquals(if (policy == HIDDEN || policy == SHOWN) null else beta,
                betaOnly.recommended(policy, null, source))
        }
        assertEquals(0, compareTags("v1.2.0", "1.2"))
        assertTrue(compareTags("app-v1.2.3", "1.2.2")!! > 0)
        assertTrue(compareTags("2.0-beta1", "2.0")!! < 0)
        assertTrue(compareTags("2.0-rc1", "2.0-beta9")!! > 0)
        assertNull(compareTags("nightly", "2.0"))
        assertNull(VersionList(listOf(stable), hasPreviews = true).recommended(ONLY, null, source))
    }

    @Test fun rankedAssetsRetainBoundVariantAndSignedCodeWinsOverDisplayName() {
        val paid = file.copy(name = "paid-v2.apk")
        val free = file.copy(name = "free-v2.apk")
        val release = Release("v2", listOf(paid, free), false, "")
        val bound = source.copy(pkg = "org.example", variant = variant("free-v1.apk", "v1"))
        assertEquals(paid, VersionEntry(release).fileFor(source))
        assertEquals(free, VersionEntry(release).fileFor(bound))
        assertNull(VersionEntry(release.copy(files = listOf(paid))).fileFor(bound))
        val local = Identity("org.example", 41, "pin", "1.0")
        assertTrue(release.copy(tag = "40").olderThan(local, signed = true))
        assertFalse(release.copy(tag = "42").olderThan(local, signed = true))
        assertTrue(release.copy(tag = "42", versionName = "0.9").olderThan(local, signed = true))
        val verified = bound.copy(verifiedTag = "v2", verifiedCode = 40, verifiedAsset = free.json().toString())
        assertNull(VersionList(listOf(VersionEntry(release))).recommended(BOTH, local, verified))
        val gitlab = Source("GitLab|0|owner/app", release = release.copy(tag = "2.0-beta").encode())
        assertTrue(requireNotNull(gitlab.latest()).preview)
    }
}
