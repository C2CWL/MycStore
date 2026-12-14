package com.c2cwl.mycstore

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.util.Locale

internal data class FdroidUiState(
    val repos: List<FdroidRepo> = emptyList(),
    val apps: List<FdroidApp> = emptyList(),
    val syncing: Set<String> = emptySet(),
    val errors: Map<String, String> = emptyMap(),
    val timestamps: Map<String, Long> = emptyMap(),
    val selected: Map<String, String> = emptyMap(),
    val initialized: Boolean = false
)

internal const val FDROID_REPO_KIND = "FDroidRepo"
private const val PREFERRED_PREFIX = "update-source:"
private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
private val idPattern = Regex("[A-Za-z0-9_-]{1,100}")
private val fingerprintPattern = Regex("[a-fA-F0-9]{64}")

internal fun parseFdroidSource(path: String): Pair<String, String>? {
    val id = path.substringBefore('/')
    val pkg = path.substringAfter('/', "")
    if (!idPattern.matches(id) || pkg.length >= 256 || !packagePattern.matches(pkg)) return null
    return id to pkg
}

internal fun fdroidSourceKey(repoId: String, pkg: String): String = sourceKey(FDROID_REPO_KIND, "$repoId/$pkg", false)

internal fun fdroidPackage(key: String): String? = when (key.substringBefore('|')) {
    "F-Droid" -> key.address().takeIf { it.length < 256 && packagePattern.matches(it) }
    FDROID_REPO_KIND -> parseFdroidSource(key.address())?.second
    else -> null
}

internal fun preferredSourceLabel(key: String, repos: List<FdroidRepo>): String =
    if (key.startsWith("$FDROID_REPO_KIND|")) {
        val id = parseFdroidSource(key.address())?.first
        repos.firstOrNull { it.id == id }?.name ?: "F-Droid"
    } else key.substringBefore('|')

internal fun Source.updatePackage() = fdroidPackage(key) ?: pkg.ifEmpty { null }

internal fun preferredSources(prefs: Preferences): Map<String, String> = prefs.asMap().mapNotNull { (key, value) ->
    val name = key.name
    (value as? String)?.takeIf { name.startsWith(PREFERRED_PREFIX) }?.let { name.removePrefix(PREFERRED_PREFIX) to it }
}.toMap()

internal fun Source.allowedUpdate(selected: Map<String, String>) =
    updatePackage()?.let { selected[it] }?.let { it == key } ?: true

internal fun preferredRows(rows: List<Source>, selected: Map<String, String>): List<Source> {
    val seen = mutableSetOf<String>()
    val keys = rows.mapTo(HashSet()) { it.key }
    return rows.filter { row ->
        val pkg = row.updatePackage()
        if (pkg == null) true
        else {
            val choice = selected[pkg]
            if (choice == null) seen.add(pkg)
            else if (choice == row.key) seen.add(pkg)
            else if (choice in keys) false
            else seen.add(pkg) // a recoverable row, but no fallback for checks/downloads
        }
    }
}

internal suspend fun rememberSource(context: Context, pkg: String, key: String) {
    require(packagePattern.matches(pkg))
    context.settings.edit { it[stringPreferencesKey(PREFERRED_PREFIX + pkg)] = key }
}

internal fun fdroidCompatible(v: FdroidVersion): Boolean =
    Build.VERSION.SDK_INT >= v.minSdk && (v.maxSdk == null || Build.VERSION.SDK_INT <= v.maxSdk) &&
        (v.abis.isEmpty() || Build.SUPPORTED_ABIS.any { it in v.abis })

internal fun validSignedAsset(asset: Asset): Boolean =
    asset.size in 1..MAX_BYTES && asset.digest?.let { it.startsWith("sha256:") &&
        fingerprintPattern.matches(it.removePrefix("sha256:")) } == true &&
        asset.signers.isNotEmpty() && asset.signers.all(fingerprintPattern::matches)

internal fun signedAssetMatches(asset: Asset, actual: String) =
    validSignedAsset(asset) && matchesSigner(asset.signers, actual)

internal fun matchesSigner(expected: List<String>, actual: String): Boolean =
    expected.isNotEmpty() && expected.all(fingerprintPattern::matches) &&
        expected.map { it.lowercase(Locale.ROOT) }.toSet() ==
        actual.lowercase(Locale.ROOT).split('\n').toSet()

internal fun FdroidApp.toRelease(v: FdroidVersion): Release =
    Release(v.code.toString(), listOf(assetFor(v)), v.preview,
        listOf(v.name, v.notes).filter(String::isNotBlank).joinToString("\n\n").take(16000),
        versions.any { it.preview }, versionName = v.name.takeUnless { it == v.code.toString() })

private fun FdroidApp.assetFor(v: FdroidVersion): Asset {
    require(v in versions && v.code > 0 && v.size in 1..MAX_BYTES && fingerprintPattern.matches(v.sha256))
    require(v.signers.isNotEmpty() && v.signers.all(fingerprintPattern::matches))
    val path = v.path
    // Validate again at the download handoff; a catalogue path is never an arbitrary URL.
    if (path != fdroidRelative(path) || !path.endsWith(".apk", true)) throw Problem("redirect")
    val base = secureUrl(repo.url.trimEnd('/') + "/")
    require(base.rawQuery == null)
    val url = base.resolve(URI(null, null, path, null)).toString()
    return Asset(1, path.substringAfterLast('/'), v.size,
        "sha256:" + v.sha256.lowercase(Locale.ROOT), url, v.signers.map { it.lowercase(Locale.ROOT) }.sorted())
}

private val syncGates = Array(8) { Mutex() }
private fun lastFetch(id: String) = longPreferencesKey("fdroid:last:$id")

internal suspend fun syncedFdroid(context: Context, repo: FdroidRepo, force: Boolean): FdroidSnapshot =
    syncedFdroidReported(context, repo, force).snapshot

internal suspend fun syncedFdroidReported(context: Context, repo: FdroidRepo, force: Boolean): IndexReport =
    syncGates[(repo.id.hashCode() and Int.MAX_VALUE) % syncGates.size].withLock {
        val previous = context.settings.data.first()[lastFetch(repo.id)] ?: 0L
        val fresh = now() - previous in 0 until 30 * 60_000L
        if (fresh && !force) FdroidCatalog.cached(context, repo)?.let { return@withLock IndexReport(it, cached = true) }
        FdroidCatalog.refreshReported(context, repo).also {
            context.settings.edit { prefs -> prefs[lastFetch(repo.id)] = now() }
        }
    }

internal fun fdroidRepoId(key: String): String? = when (key.substringBefore('|')) {
    "F-Droid" -> "fdroid"
    FDROID_REPO_KIND -> parseFdroidSource(key.address())?.first
    else -> null
}

internal fun Source.boundVariant() = variant.takeIf { pkg.isNotEmpty() }

internal data class FdroidChoice(val latest: FdroidVersion?, val selected: FdroidVersion?)

private fun fdroidCandidates(
    versions: List<FdroidVersion>, compatible: (FdroidVersion) -> Boolean, signer: String,
    boundVariant: String?, requested: FdroidVersion? = null
): List<FdroidVersion> {
    val device = versions.filter(compatible)
    if (device.isEmpty()) throw Problem("repo_variant")
    val signed = device.filter { signer.isEmpty() || matchesSigner(it.signers, signer) }
    if (signed.isEmpty()) throw Problem("signer")
    if (requested != null && requested !in signed)
        throw Problem(if (requested in versions) "repo_variant" else "repo_changed")
    val candidates = signed.filter {
        boundVariant == null || variant(it.path.substringAfterLast('/'), it.code.toString()) == boundVariant
    }
    if (candidates.isEmpty() && requested == null) throw Problem("repo_variant")
    return candidates
}

internal fun pickFdroid(
    versions: List<FdroidVersion>, compatible: (FdroidVersion) -> Boolean, signer: String,
    boundVariant: String?, requested: FdroidVersion? = null, download: Boolean = false,
    installedCode: Long? = null, policy: PrereleasePolicy = PrereleasePolicy.HIDDEN
): FdroidChoice {
    val candidates = fdroidCandidates(versions, compatible, signer, boundVariant, requested)
    if (requested != null && requested !in candidates) {
        if (download && installedCode != null && requested.code < installedCode) throw Problem("downgrade")
        throw Problem(if (download) "package" else "repo_variant")
    }
    val hasPreviews = versions.any { it.preview }
    if (requested != null && !policy.visible(requested.preview)) throw Problem("repo_variant")
    val latest = candidates.filter { policy.accepts(it.preview, hasPreviews) }.maxByOrNull { it.code }
    return FdroidChoice(latest, requested ?: latest)
}

internal fun FdroidApp.versionList(bound: Source?, local: Identity?): VersionList {
    val signer = bound?.signer.orEmpty().ifEmpty { local?.signer.orEmpty() }
    val candidates = fdroidCandidates(versions, ::fdroidCompatible, signer, bound?.boundVariant())
    return VersionList(candidates.map { v ->
        VersionEntry(toRelease(v), v.added, v.name, v.minSdk.takeIf { it > 0 }, v.targetSdk, v.code)
    }, this, versions.any { it.preview })
}

internal fun signedRelease(context: Context, app: FdroidApp, bound: Source?, policy: PrereleasePolicy): Release? {
    val local = installed(context, app.packageName)
    val list = app.versionList(bound, local)
    return list.recommended(policy, local, bound ?: Source(fdroidSourceKey(app.repo.id, app.packageName)))?.release
}

internal suspend fun signedApp(context: Context, key: String, cached: Boolean): FdroidApp {
    val pkg = fdroidPackage(key) ?: throw Problem("package")
    val repo = FdroidCatalog.repos(context).firstOrNull { it.id == fdroidRepoId(key) } ?: throw Problem("repo_missing")
    val snapshot = if (cached) FdroidCatalog.cached(context, repo) ?: throw Problem("repo_update_first")
        else syncedFdroid(context, repo, false)
    return snapshot.apps.firstOrNull { it.packageName == pkg } ?: throw Problem("repo_app")
}

internal suspend fun signedLatest(context: Context, key: String, policy: PrereleasePolicy): Release? =
    signedRelease(context, signedApp(context, key, cached = false), context.records().source(key), policy)
