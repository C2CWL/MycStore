package com.c2cwl.mycstore

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

// Serialize across cancellations, screen recreation and successive batches.
private val searchLock = Mutex()

internal suspend fun searchScanGithub(context: Context, app: LocalApp): String? = withContext(Dispatchers.IO) {
    searchLock.withLock {
        val cache = context.getSharedPreferences("scan-github", 0)
        val id = fdroidSha256(app.pkg.toByteArray())
        val saved = cache.getString(id, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (saved != null && scanCacheFresh(saved.optLong("time"), now())) {
            val path = saved.optString("path")
            if (path.isEmpty()) return@withLock null
            bestRepository(app, listOf(path))?.let { return@withLock it }
        }

        val http = IconHttp(context, context.getSharedPreferences("store-icon-results", 0))
        val response = JSONObject(http.searchRepositories(scanQuery(app), cache))
        currentCoroutineContext().ensureActive()
        val items = response.getJSONArray("items")
        val names = List(minOf(5, items.length())) { items.getJSONObject(it).getString("full_name") }
        val result = bestRepository(app, names)
        if (result == null && response.optBoolean("incomplete_results")) throw Temporary("network")
        cache.edit().putString(id, JSONObject().put("time", now()).put("path", result.orEmpty()).toString()).apply()
        result
    }
}
