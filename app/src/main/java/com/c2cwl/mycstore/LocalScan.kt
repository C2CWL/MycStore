package com.c2cwl.mycstore

import android.content.Context
import android.content.pm.ApplicationInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class ScanCatalog(val entries: Map<String, FdroidApp>, val candidates: List<ScanCandidate>)

// Limit the normal validated snapshot to visible packages. Missing certificates are display-only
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

@Suppress("DEPRECATION")
internal suspend fun scanInstalled(context: Context, includeSystem: Boolean): ScanResult = withContext(Dispatchers.IO) {
    val dao = context.records()
    val subscribed = subscribedPackages(dao.sources(), dao.watchInspected().first())
    val pm = context.packageManager
    val visible = pm.getInstalledApplications(0).filter { info ->
        includePackage(info.packageName, context.packageName, subscribed,
            info.flags and ApplicationInfo.FLAG_SYSTEM != 0, info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0,
            info.sourceDir.orEmpty(), includeSystem)
    }
    val wanted = buildSet {
        for (info in visible) {
            add(info.packageName)
            basePackage(info.packageName)?.takeUnless { it in subscribed || it == context.packageName }?.let { add(it) }
        }
    }
    var missing = 0
    var unreadable = 0
    val candidates = mutableListOf<ScanCandidate>()
    for (repo in FdroidCatalog.repos(context)) {
        ensureActive()
        try {
            val catalog = FdroidCatalog.cachedForScan(context, repo, wanted)
            if (catalog == null) missing++ else candidates.addAll(catalog.candidates)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            unreadable++
        }
    }
    val index = candidates.groupBy { it.pkg }
    val rows = visible.map { info ->
        ensureActive()
        val pkg = info.packageName
        val name = runCatching { pm.getApplicationLabel(info).toString().trim() }.getOrNull().orEmpty().ifBlank { pkg }
        // installed() hashes apkContentsSigners (all current signers), excluding historical rotation keys.
        val signer = runCatching { installed(context, pkg)?.signer }.getOrNull().orEmpty()
        matchScan(LocalApp(pkg, name, signer), index)
    }.sortedWith(compareBy<ScanRow> { it.local.name.lowercase() }.thenBy { it.local.pkg })
    ScanResult(rows, missing, unreadable)
}
