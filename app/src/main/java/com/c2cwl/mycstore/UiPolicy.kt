package com.c2cwl.mycstore

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey

internal val checkInterval = intPreferencesKey("checks:hours")
internal val fullRound = longPreferencesKey("checks:round-start")
internal val intervalHours = listOf(1, 3, 6, 12)
internal fun intervalHours(value: Int?) = value?.takeIf { it in intervalHours } ?: 12

internal fun initialAutomatic(prefs: Preferences, priorUse: Boolean) =
    prefs[automatic] ?: (!priorUse && prefs.asMap().isEmpty())

// Until startup resolves the missing key, never assume consent on an upgrade.
internal fun automaticEnabled(prefs: Preferences) = prefs[automatic] == true

internal fun refreshOnOpenEnabled(prefs: Preferences) = prefs[refreshOnOpen] ?: prefs[automatic] ?: true

internal const val SHOW_DETAIL = "com.c2cwl.mycstore.SHOW_DETAIL"
internal fun detailTarget(action: String?, key: String?, available: Set<String>) =
    key?.takeIf { action == SHOW_DETAIL && it.isNotBlank() && it in available }

internal enum class HomeGroup { Upgrade, Release, Error }

internal fun activityGroup(error: String, candidate: Boolean, latest: Long?, local: Long?) = when {
    error.isNotEmpty() -> HomeGroup.Error
    !candidate -> null
    latest == null || local == null -> HomeGroup.Release
    latest > local -> HomeGroup.Upgrade
    else -> null
}

internal fun homeGroups(rows: List<Source>, inspected: List<Revision>, localCode: (String) -> Long?): Map<HomeGroup, List<Source>> {
    val revisions = inspected.associateBy { it.source to it.tag }
    val groups = mutableMapOf<HomeGroup, MutableList<Source>>()
    for (row in rows) {
        val release = row.latest()
        val revision = release?.let { revisions[row.key to it.tag] }
        val pkg = row.updatePackage() ?: revision?.pkg?.takeIf { it.isNotBlank() }
        val code = when {
            release == null -> null
            fdroidPackage(row.key) != null -> release.tag.toLongOrNull()
            row.verifiedTag == release.tag && row.verifiedCode >= 0 -> row.verifiedCode
            revision?.pkg == pkg -> revision?.code
            else -> null
        }
        val group = activityGroup(row.error, release != null && candidate(row, release),
            code?.takeIf { it >= 0 }, if (code != null && pkg != null) localCode(pkg) else null) ?: continue
        groups.getOrPut(group) { mutableListOf() }.add(row)
    }
    return groups
}

internal data class LinkChoice(val kind: String, val input: String, val fingerprint: String = "")

internal fun linkChoices(raw: String): List<LinkChoice> {
    val text = raw.trim()
    if (runCatching { sourceKey("GitHub", text, false) }.isSuccess && "://" !in text)
        return listOf("GitHub", "GitLab", "Codeberg").map { LinkChoice(it, text) }
    val scheme = text.substringBefore("://").lowercase()
    if (scheme !in listOf("https", "fdroidrepos", "fdroidrepo")) return emptyList()
    val url = "https://" + text.substringAfter("://", "")
    val uri = runCatching { secureUrl(url) }.getOrNull() ?: return emptyList()
    val query = uri.rawQuery
    if (query != null) {
        val pin = Regex("fingerprint=([a-f0-9]{64})", RegexOption.IGNORE_CASE)
            .matchEntire(query)?.groupValues?.get(1) ?: return emptyList()
        val address = url.substringBefore('?').trimEnd('/')
        return listOf(LinkChoice("repo", address, pin))
    }
    if (scheme != "https") return emptyList()
    val path = uri.rawPath.trimEnd('/')
    val pkg = path.substringAfterLast('/')
    if (parseFdroidSource("fdroid/$pkg") == null) return emptyList()
    val app = when (uri.host.lowercase()) {
        "apt.izzysoft.de" -> if (path == "/fdroid/index/apk/$pkg" || path == "/packages/$pkg")
            LinkChoice(FDROID_REPO_KIND, "izzy/$pkg") else null
        "f-droid.org" -> if (Regex("/[a-zA-Z_-]+/packages").matches(path.substringBeforeLast('/')))
            LinkChoice("F-Droid", pkg) else null
        else -> null
    } ?: return emptyList()
    return listOf(app, LinkChoice("JSON", url))
}

internal fun recentlyUpdated(apps: List<FdroidApp>, selected: Map<String, String>): List<FdroidApp> =
    apps.asSequence().filter { app ->
        val key = selected[app.packageName]
        app.lastUpdated != null && (key == null || (fdroidRepoId(key) == app.repo.id && fdroidPackage(key) == app.packageName))
    }.sortedByDescending { it.lastUpdated }.distinctBy { it.packageName }.take(6).toList()

internal fun Source.quickAsset(release: Release, local: Identity?): Asset? {
    if (error.isNotEmpty() || !candidate(this, release) || knownDowngrade(release, local)) return null
    if (pkg.isNotEmpty() && (signer.isEmpty() || (local != null && signer != local.signer))) return null
    val file = release.files.singleOrNull { pkg.isEmpty() || variant(it.name, release.tag) == variant } ?: return null
    if (fdroidPackage(key) != null && (!validSignedAsset(file) ||
            (local != null && !matchesSigner(file.signers, local.signer)))) return null
    return file
}
