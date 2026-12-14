package com.c2cwl.mycstore

import androidx.datastore.preferences.core.stringSetPreferencesKey

private val protectedPaths = listOf("/priv-app/", "/framework/", "/vendor/", "/odm/", "/oem/")
private val variants = setOf("gh", "github", "fdroid", "foss", "dev", "debug", "play", "beta", "lite", "pro", "free")
private val genericNames = setOf("com", "org", "net", "dev", "github", "android", "app", "apps", "application")

internal fun subscribedPackages(sources: List<Source>, inspected: List<Revision>): Set<String> {
    val known = inspected.groupBy { it.source }.mapValues { (_, rows) ->
        rows.map { it.pkg }.filter(String::isNotBlank).distinct().singleOrNull()
    }
    return sources.mapNotNullTo(mutableSetOf()) { it.updatePackage() ?: known[it.key] }
}

internal fun includePackage(
    pkg: String, self: String, subscribed: Set<String>, system: Boolean, updated: Boolean,
    path: String, includeSystem: Boolean
): Boolean {
    if (pkg == self || pkg in subscribed) return false
    if ((system || updated) && !includeSystem) return false
    return updated || protectedPaths.none { it in path }
}

internal fun basePackage(pkg: String): String? = pkg.substringBeforeLast('.').takeIf {
    '.' in it && pkg.substringAfterLast('.') in variants
}

internal data class LocalApp(val pkg: String, val name: String, val signer: String = "")

internal fun filterScanApps(apps: List<LocalApp>, query: String): List<LocalApp> {
    val term = query.trim()
    return if (term.isEmpty()) apps else apps.filter {
        it.name.contains(term, ignoreCase = true) || it.pkg.contains(term, ignoreCase = true)
    }
}

internal val scanSourcesKey = stringSetPreferencesKey("scan_sources")
internal const val SCAN_GITHUB = "github"

internal data class ScanSources(val offline: List<FdroidRepo>, val github: Boolean) {
    val ids = buildSet {
        offline.forEach { add(it.id) }
        if (github) add(SCAN_GITHUB)
    }
}

internal fun FdroidUiState.hasScanCache(repo: FdroidRepo) = (timestamps[repo.id] ?: 0L) > 0L

// A missing preference follows the available caches. An explicit empty set stays empty.
internal fun FdroidUiState.scanSources(saved: Set<String>?): ScanSources = ScanSources(
    repos.filter { hasScanCache(it) && (saved == null || it.id in saved) },
    SCAN_GITHUB in saved.orEmpty()
)

internal data class ScanSelection(val packages: Set<String> = emptySet()) {
    val count get() = packages.size
    fun canFind(sources: ScanSources) = count > 0 && sources.ids.isNotEmpty()

    fun change(apps: List<LocalApp>, checked: Boolean): ScanSelection {
        val affected = apps.mapTo(mutableSetOf()) { it.pkg }
        return ScanSelection(if (checked) packages + affected else packages - affected)
    }

    fun retainAvailable(apps: List<LocalApp>) = ScanSelection(selectedApps(apps).mapTo(mutableSetOf()) { it.pkg })

    fun selectedApps(apps: List<LocalApp>) = apps.filter { it.pkg in packages }
}

internal data class ScanCandidate(val repo: FdroidRepo, val pkg: String, val signers: List<List<String>>)
internal enum class ScanGroup { Signed, Review, Github, Missing }

internal data class ScanRow(
    val local: LocalApp, val group: ScanGroup, val candidate: ScanCandidate? = null,
    val others: Int = 0, val github: String? = null
) {
    val similar get() = candidate != null && candidate.pkg != local.pkg
    val selectedByDefault get() = group == ScanGroup.Signed
    // A conflicting or unknown exact signer cannot pass selectFdroid. Show it for information only.
    val selectable get() = selectedByDefault || github != null || (similar && !candidate?.signers.isNullOrEmpty())
    val key = when {
        !selectable -> null
        github != null -> sourceKey("GitHub", github, false)
        else -> candidate?.let { fdroidSourceKey(it.repo.id, it.pkg) }
    }
}

internal fun matchScan(local: LocalApp, index: Map<String, List<ScanCandidate>>): ScanRow {
    val exact = index[local.pkg].orEmpty()
    val candidates = exact.ifEmpty { basePackage(local.pkg)?.let { index[it] }.orEmpty() }
    fun signed(item: ScanCandidate) = item.pkg == local.pkg && item.signers.any { matchesSigner(it, local.signer) }
    val best = candidates.minWithOrNull(compareByDescending<ScanCandidate> { signed(it) }.thenBy {
        when (it.repo.id) { "fdroid" -> 0; "izzy" -> 1; else -> 2 }
    }.thenBy { it.repo.id }) ?: return ScanRow(local, ScanGroup.Missing)
    return ScanRow(local, if (signed(best)) ScanGroup.Signed else ScanGroup.Review, best, candidates.size - 1)
}

internal const val SCAN_SEARCH_LIMIT = 20
private const val SEARCH_TTL = 7 * 24 * 60 * 60_000L

internal fun ScanSources.nextGithubBatch(rows: List<ScanRow>, searched: Set<String>): List<ScanRow> {
    if (!github) return emptyList()
    return rows.asSequence().filter { it.group == ScanGroup.Missing && it.local.pkg !in searched }
        .take(SCAN_SEARCH_LIMIT).toList()
}

internal fun scanCacheFresh(saved: Long, now: Long) = now - saved in 0 until SEARCH_TTL

internal fun scanPauseUntil(status: Int, remaining: Int?, reset: Long?, retryAfter: String?, now: Long) =
    iconPauseUntil(status, if (remaining != null && remaining <= 5) 0 else remaining, reset, retryAfter, now)

internal fun scanSearchDelay(last: Long?, now: Long, authenticated: Boolean): Long {
    if (last == null) return 0
    val interval = if (authenticated) 2_000L else 6_000L
    return interval - (now - last).coerceIn(0L, interval)
}

internal fun scanQuery(app: LocalApp): String {
    val tail = app.pkg.substringAfterLast('.')
    return if (app.name != app.pkg && (tail.lowercase() in genericNames || tail.lowercase() in variants))
        app.name.filter { it.isLetterOrDigit() || it in " -_" }.trim().take(80).ifBlank { tail }
    else tail
}

internal fun repositoryScore(app: LocalApp, repository: String): Int {
    val name = repository.substringAfterLast('/').lowercase()
    if (name.isBlank()) return 0
    val parts = (app.pkg.lowercase().split('.') + app.name.lowercase()).distinct()
    return parts.filter { it.isNotBlank() && it !in genericNames && it !in variants }.map { part ->
        when {
            name == part -> 100
            part in name -> 50
            name in part -> 30
            else -> 0
        }
    }.sum()
}

internal fun bestRepository(app: LocalApp, names: List<String>): String? =
    names.take(5).mapNotNull { raw ->
        runCatching { sourceKey("GitHub", raw, false).address() }.getOrNull()
    }.map { it to repositoryScore(app, it) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
