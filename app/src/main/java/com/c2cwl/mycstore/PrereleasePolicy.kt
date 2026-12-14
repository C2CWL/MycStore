package com.c2cwl.mycstore

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

enum class PrereleasePolicy {
    HIDDEN, SHOWN, BOTH, ONLY;

    fun visible(preview: Boolean) = !preview || this != HIDDEN

    fun accepts(preview: Boolean, hasPreviews: Boolean) = when (this) {
        HIDDEN, SHOWN -> !preview
        BOTH -> true
        ONLY -> preview || !hasPreviews
    }
}

internal val defaultPrerelease = stringPreferencesKey("default_prerelease")
internal val autoTranslateNotes = booleanPreferencesKey("auto_translate_notes")
internal fun prereleaseKey(key: String) = stringPreferencesKey("prerelease:$key")

private fun parsePolicy(value: String?) = PrereleasePolicy.entries.firstOrNull { it.name == value }

internal fun prereleasePolicy(key: String, stored: String? = null) =
    parsePolicy(stored) ?: if (key.contains("|1|")) PrereleasePolicy.BOTH else PrereleasePolicy.HIDDEN

internal fun Preferences.policy(key: String) = prereleasePolicy(key, this[prereleaseKey(key)])

internal fun Preferences.defaultPolicy() = parsePolicy(this[defaultPrerelease]) ?: PrereleasePolicy.HIDDEN

internal fun Preferences.newPolicy(key: String) =
    if (key.contains("|1|")) PrereleasePolicy.BOTH else defaultPolicy()

internal fun Preferences.policyFor(key: String, existing: Source?) =
    if (existing == null) newPolicy(key) else policy(key)

private val suffix = Regex("""-(alpha|beta|rc|pre|preview|dev)(?:\.?([0-9]+))?$""", RegexOption.IGNORE_CASE)
internal fun gitlabPrerelease(tag: String, upcoming: Boolean) = upcoming || suffix.containsMatchIn(tag)

// Prefer the first dotted version (a project name can itself contain digits).
private val dotted = Regex("""[0-9]+(?:\.[0-9]+)+""")
private val simple = Regex("""^[vV]?([0-9]+)$""")
internal data class TagVersion(val parts: List<Long>, val stage: Int, val revision: Long) : Comparable<TagVersion> {
    override fun compareTo(other: TagVersion): Int {
        for (i in 0 until maxOf(parts.size, other.parts.size)) {
            val order = (parts.getOrNull(i) ?: 0L).compareTo(other.parts.getOrNull(i) ?: 0L)
            if (order != 0) return order
        }
        return compareValuesBy(this, other, TagVersion::stage, TagVersion::revision)
    }
}

internal fun tagVersion(tag: String): TagVersion? {
    val text = tag.trim().substringBefore('+')
    val stage = suffix.find(text)
    val base = text.take(stage?.range?.first ?: text.length)
    val number = dotted.find(base)?.value ?: simple.matchEntire(base)?.groupValues?.get(1) ?: return null
    val parts = number.split('.').map { it.toLongOrNull() ?: return null }.dropLastWhile { it == 0L }
    val rank = when (stage?.groupValues?.get(1)?.lowercase()) {
        "dev" -> 0
        "alpha" -> 1
        "beta" -> 2
        "pre", "preview" -> 3
        "rc" -> 4
        else -> 5
    }
    return TagVersion(parts, rank, stage?.groupValues?.get(2)?.toLongOrNull() ?: 0L)
}

internal fun compareTags(left: String, right: String): Int? {
    val a = tagVersion(left) ?: return null
    val b = tagVersion(right) ?: return null
    return a.compareTo(b)
}

internal fun Release.olderThan(local: Identity?, signed: Boolean): Boolean {
    if (local == null) return false
    if (signed && (tag.toLongOrNull() ?: return true) < local.code) return true
    val name = if (signed) versionName ?: return false else tag
    return (compareTags(name, local.name) ?: 0) < 0
}

// A previously verified APK gives us a versionCode even for feeds that only expose tags.
internal fun Source.knownDowngrade(release: Release, local: Identity?): Boolean {
    if (local == null) return false
    if (release.olderThan(local, fdroidPackage(key) != null)) return true
    if (verifiedTag != release.tag || verifiedCode < 0 || verifiedCode >= local.code || verifiedAsset.isEmpty()) return false
    val checked = runCatching { asset(org.json.JSONObject(verifiedAsset)) }.getOrNull() ?: return false
    return checked in release.files
}

internal fun Release.matchesPolicy(policy: PrereleasePolicy) = policy.accepts(preview, hasPreviews)
