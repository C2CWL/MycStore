package com.c2cwl.mycstore

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class ScanCatalog(val entries: Map<String, FdroidApp>, val candidates: List<ScanCandidate>)

// Limit the normal validated snapshot to requested packages. Missing certificates are display-only
// hints from the signed projection, never versions that can be selected, saved or downloaded.
internal fun FdroidCachedIndex.scanCatalog(repo: FdroidRepo, wanted: Set<String>): ScanCatalog {
    val packages = projection.getJSONObject("packages")
    val subset = JSONObject()
    for (pkg in wanted) packages.optJSONObject(pkg)?.let { subset.put(pkg, it) }
    val entries = copy(projection = JSONObject().put("packages", subset)).snapshot(repo).apps.associateBy { it.packageName }
    val candidates = subset.keys().asSequence().mapNotNull { pkg ->
        val entry = entries[pkg]
        if (entry != null) return@mapNotNull ScanCandidate(repo, pkg, entry.versions.map { it.signers })
        val versions = subset.getJSONObject(pkg).optJSONObject("versions") ?: return@mapNotNull null
        val unsigned = versions.keys().asSequence().any { key ->
            val version = versions.optJSONObject(key) ?: return@any false
            val manifest = version.optJSONObject("manifest") ?: return@any false
            version.optJSONObject("file")?.optString("name")?.endsWith(".apk", true) == true &&
                (manifest.optJSONObject("signer")?.optJSONArray("sha256")?.length() ?: 0) == 0
        }
        if (unsigned) ScanCandidate(repo, pkg, emptyList()) else null
    }.toList()
    return ScanCatalog(entries, candidates)
}

internal data class ScanResult(val rows: List<ScanRow>, val missingRepos: Int, val unreadableRepos: Int)

private suspend fun scanSubscriptions(context: Context): Set<String> {
    val dao = context.records()
    return subscribedPackages(dao.sources(), dao.watchInspected().first())
}

private fun ApplicationInfo.eligible(self: String, subscribed: Set<String>, includeSystem: Boolean) =
    includePackage(packageName, self, subscribed,
        flags and ApplicationInfo.FLAG_SYSTEM != 0, flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0,
        sourceDir.orEmpty(), includeSystem)

@Suppress("DEPRECATION")
internal suspend fun listScanApps(context: Context, includeSystem: Boolean): List<LocalApp> = withContext(Dispatchers.IO) {
    val subscribed = scanSubscriptions(context)
    val pm = context.packageManager
    pm.getInstalledApplications(0).mapNotNull { info ->
        ensureActive()
        if (!info.eligible(context.packageName, subscribed, includeSystem)) return@mapNotNull null
        val pkg = info.packageName
        val name = runCatching { pm.getApplicationLabel(info).toString().trim() }.getOrNull().orEmpty().ifBlank { pkg }
        LocalApp(pkg, name)
    }.sortedWith(compareBy<LocalApp> { it.name.lowercase() }.thenBy { it.pkg })
}

@Suppress("DEPRECATION")
internal suspend fun scanInstalled(
    context: Context, includeSystem: Boolean, selected: List<LocalApp>, sources: ScanSources
): ScanResult = withContext(Dispatchers.IO) {
    require(selected.isNotEmpty() && sources.ids.isNotEmpty())
    val subscribed = scanSubscriptions(context)
    // A rescan may follow a subscription, uninstall or change in package visibility.
    val targets = selected.filter { app ->
        ensureActive()
        try {
            context.packageManager.getApplicationInfo(app.pkg, 0).eligible(context.packageName, subscribed, includeSystem)
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
    sources.matchTargets(targets, subscribed + context.packageName,
        load = { repo, wanted -> FdroidCatalog.cachedForScan(context, repo, wanted) },
        // installed() hashes all current signers, excluding historical rotation keys.
        signer = { app -> runCatching { installed(context, app.pkg)?.signer }.getOrNull().orEmpty() })
}

internal suspend fun ScanSources.matchTargets(
    targets: List<LocalApp>, excluded: Set<String>,
    load: suspend (FdroidRepo, Set<String>) -> ScanCatalog?, signer: (LocalApp) -> String
): ScanResult {
    if (targets.isEmpty() || offline.isEmpty()) {
        return ScanResult(targets.map { ScanRow(it, ScanGroup.Missing) }, 0, 0)
    }
    val wanted = buildSet {
        for (app in targets) {
            add(app.pkg)
            basePackage(app.pkg)?.takeUnless { it in excluded }?.let { add(it) }
        }
    }
    var missing = 0
    var unreadable = 0
    val candidates = mutableListOf<ScanCandidate>()
    for (repo in offline) {
        currentCoroutineContext().ensureActive()
        try {
            val catalog = load(repo, wanted)
            if (catalog == null) missing++ else candidates.addAll(catalog.candidates)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            unreadable++
        }
    }
    val index = candidates.groupBy { it.pkg }
    val rows = targets.map { app ->
        currentCoroutineContext().ensureActive()
        matchScan(app.copy(signer = signer(app)), index)
    }
    return ScanResult(rows, missing, unreadable)
}
