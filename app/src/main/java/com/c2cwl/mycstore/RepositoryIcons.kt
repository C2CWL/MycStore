package com.c2cwl.mycstore

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.util.LruCache
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors

internal object RepositoryIcons {
    private val dispatcher = Executors.newFixedThreadPool(2) { Thread(it, "store-icons") }.asCoroutineDispatcher()
    private val slots = Semaphore(2)
    private val sourceLocks = Array(32) { Mutex() }
    private val treeLocks = Array(32) { Mutex() }
    private data class Tree(val time: Long, val urls: List<String>)
    private val trees = LruCache<IconProject, Tree>(24)

    suspend fun load(context: Context, key: String, tag: String, layers: List<IconLayer>): Bitmap? =
        withContext(dispatcher) {
            sourceLocks[Math.floorMod(key.hashCode(), sourceLocks.size)].withLock {
                slots.withPermit { resolve(context, key, tag, layers) }
            }
        }

    private suspend fun candidates(http: IconHttp, project: IconProject, changedSince: Long): List<String> =
        treeLocks[Math.floorMod(project.hashCode(), treeLocks.size)].withLock {
            val cached = trees.get(project)
            if (cached != null && cached.time > changedSince && now() - cached.time in 0 until 300_000L)
                return@withLock cached.urls
            val urls = http.candidates(project)
            trees.put(project, Tree(now(), urls))
            urls
        }

    private suspend fun resolve(context: Context, key: String, tag: String, layers: List<IconLayer>): Bitmap? {
        val cache = context.getSharedPreferences("store-icon-results", 0)
        val id = fdroidSha256(key.toByteArray())
        val old = cache.record(id)
        val http = IconHttp(context, cache)
        val time = now()
        val version = tag.ifEmpty { old?.tag.orEmpty() }

        fun save(result: IconRecord) {
            cache.edit().putString(id, JSONObject().put("tag", result.tag).put("time", result.time)
                .put("url", result.url).put("imageTime", result.imageTime).put("failures", result.failures).toString()).apply()
        }

        suspend fun previous(): Bitmap? = old?.url?.let { StoreImages.remote(context, it, old.imageTime, null) }

        var failed = false
        suspend fun <T> attempt(block: suspend () -> T?): T? = try {
            block()
        } catch (_: Problem) {
            null
        } catch (e: IOException) {
            if (e is Temporary && e.reason == "limit") throw e
            failed = true
            null
        }

        suspend fun tryImage(url: String): Bitmap? {
            val image = attempt { StoreImages.remote(context, url, time, http) } ?: return null
            save(IconRecord(version, now(), url, imageTime = time))
            return image
        }

        try {
            if (old != null && old.fresh(tag, time)) {
                if (old.tag != version) save(old.copy(tag = version))
                if (old.failures > 0) return previous()
                val url = old.url ?: return null
                val image = attempt { StoreImages.remote(context, url, old.imageTime, http) }
                if (image != null) return image
                if (!failed) {
                    save(IconRecord(version, now(), null))
                    return null
                }
            } else {
                if (cache.getLong("pause", 0) > time) return previous()
                val hints = if (key.startsWith("JSON|")) {
                    val address = validateKey(key).address()
                    val text = attempt { http.json(address) }
                    if (text == null) IconHints(null, null) else jsonIconHints(address, JSONObject(text))
                } else IconHints(null, iconProject(key))
                hints.image?.let { tryImage(it) }?.let { return it }
                val project = hints.project
                if (project != null) {
                    val changedSince = if (old != null && old.tag != version) old.time else 0L
                    val urls = attempt { candidates(http, project, changedSince) }.orEmpty()
                    tryIconCandidates(urls) { tryImage(it) }?.let { return it }
                    if (!failed && IconLayer.Developer in layers) project.avatar?.let { tryImage(it) }?.let { return it }
                }
            }
        } catch (_: Temporary) {
            // A global limit is independent of the per-source failure count.
            return previous()
        } catch (_: org.json.JSONException) {
            failed = true
        }
        if (failed) {
            val failures = if (old != null && old.tag == version) old.failures + 1 else 1
            save(IconRecord(version, now(), old?.url, failures, old?.imageTime ?: time))
            return previous()
        }
        save(IconRecord(version, now(), null))
        return null
    }

    private fun SharedPreferences.record(id: String): IconRecord? {
        val raw = getString(id, null) ?: return null
        return runCatching {
            val data = JSONObject(raw)
            IconRecord(data.getString("tag"), data.getLong("time"), data.opt("url") as? String, data.optInt("failures"),
                data.getLong("imageTime"))
        }.getOrNull()
    }
}
