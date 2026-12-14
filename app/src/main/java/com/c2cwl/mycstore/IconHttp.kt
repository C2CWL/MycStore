package com.c2cwl.mycstore

import android.content.Context
import android.content.SharedPreferences
import android.util.JsonReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URLEncoder

// The update client records quota and changes scheduling state. Icons can read that state, never write it.
internal class IconHttp(private val context: Context, private val cache: SharedPreferences) {
    private suspend fun <T> read(
        url: String, limit: Long, githubTree: Boolean = false, search: SharedPreferences? = null,
        consume: (InputStream) -> T
    ): T? {
        var uri = secureUrl(url)
        val limits = search ?: cache
        repeat(4) { hop ->
            currentCoroutineContext().ensureActive()
            if (cache.getLong("pause", 0) > now()) throw Temporary("limit")
            val connection = uri.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8000
                connection.readTimeout = 12000
                connection.setRequestProperty("User-Agent", "MycStore-Android")
                connection.setRequestProperty("Accept-Encoding", "identity")
                if ((githubTree || search != null) && hop == 0) {
                    require(uri.host == "api.github.com")
                    require(if (search != null) uri.path == "/search/repositories" else uri.path.startsWith("/repos/"))
                    val searchToken = search?.let { Vault(context).get("github") }
                    if (search != null) {
                        if (search.getLong("pause", 0) > now()) throw Temporary("limit")
                        val last = search.getLong("last", 0L).takeIf { it > 0 }
                        delay(scanSearchDelay(last, now(), !searchToken.isNullOrEmpty()))
                        if (cache.getLong("pause", 0) > now()) throw Temporary("limit")
                    }
                    val settings = context.settings.data.first()
                    val reset = settings[resetAt] ?: 0L
                    if (cache.getLong("reserve", 0) > now() || (settings[blockedUntil] ?: 0L) > now() ||
                        (reset > now() && (settings[quota]?.toIntOrNull() ?: Int.MAX_VALUE) <= 5)) throw Temporary("limit")
                    val token = searchToken ?: Vault(context).get("github")
                    if (token.isNotEmpty()) connection.setRequestProperty("Authorization", "Bearer $token")
                    currentCoroutineContext().ensureActive()
                    search?.edit()?.putLong("last", now())?.apply()
                }
                val status = connection.responseCode
                val left = connection.getHeaderField("X-RateLimit-Remaining")?.toIntOrNull()
                val reset = connection.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()
                // Leave the last few GitHub requests for release checks and downloads.
                if (githubTree && left != null && left in 1..5 && reset != null) {
                    cache.edit().putLong("reserve", reset * 1000).apply()
                }
                val retry = connection.getHeaderField("Retry-After")
                val pause = if (search != null) scanPauseUntil(status, left, reset, retry, now())
                    else iconPauseUntil(status, left, reset, retry, now())
                if (pause > 0) {
                    synchronized(limits) {
                        if (pause > limits.getLong("pause", 0)) limits.edit().putLong("pause", pause).apply()
                    }
                    if (status != 200) throw Temporary("limit")
                }
                when (status) {
                    301, 302, 303, 307, 308 -> {
                        if (search != null) return null
                        val location = connection.getHeaderField("Location") ?: return null
                        val next = secureUrl(uri.resolve(location).toString())
                        if (!uri.host.equals(next.host, true) &&
                            !(uri.host == "github.com" && next.host == "avatars.githubusercontent.com")) return null
                        uri = next
                    }
                    200 -> {
                        val encoding = connection.contentEncoding
                        if (connection.contentLengthLong > limit ||
                            (encoding != null && !encoding.equals("identity", true))) return null
                        val job = currentCoroutineContext()
                        val input = object : FilterInputStream(connection.inputStream) {
                            var remainingBytes = limit
                            private fun count(n: Int) {
                                job.ensureActive()
                                if (n > 0) remainingBytes -= n
                                if (remainingBytes < 0) throw Problem("size")
                            }
                            override fun read(): Int = super.read().also { count(if (it == -1) 0 else 1) }
                            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { count(it) }
                        }
                        return try { input.use(consume) } catch (_: Problem) { null }
                    }
                    -1, 408, in 500..599 -> throw Temporary("network")
                    else -> return null
                }
            } finally { connection.disconnect() }
        }
        return null
    }

    suspend fun image(url: String, target: File) {
        read(url, ImageKind.Icon.limit) { input -> target.outputStream().buffered().use { input.copyTo(it) } }
            ?: throw Problem("invalid")
    }

    suspend fun json(address: String) = read(address, 4_000_000L) { it.bounded() }

    suspend fun searchRepositories(term: String, limits: SharedPreferences): String {
        val query = URLEncoder.encode(term, "UTF-8")
        return read("https://api.github.com/search/repositories?q=$query&per_page=5", 1_000_000L,
            search = limits) { it.bounded() } ?: throw Problem("invalid")
    }

    suspend fun candidates(project: IconProject): List<String> {
        val paths = mutableListOf<String>()
        for (page in 1..3) {
            val pagePaths = mutableListOf<String>()
            val more = read(project.treeUrl(page), 12L * 1024 * 1024, project.github) { input ->
                try {
                    JsonReader(input.bufferedReader()).use { treePage(it, project, pagePaths) }
                } catch (e: IllegalStateException) {
                    if (e is CancellationException) throw e
                    throw IOException("Invalid tree", e)
                }
            } ?: break
            paths.addAll(pagePaths)
            if (!more) break
        }
        val name = manifestPath(paths)?.let { file ->
            try {
                read(project.rawUrl(file), 256L * 1024) { declaredIcon(it.bufferedReader().readText()) }
            } catch (e: IOException) {
                if (e is Temporary && e.reason == "limit") throw e
                // A failed optional manifest should not hide usable launcher images.
                if (rankIconPaths(paths, null).isEmpty()) throw e
                null
            }
        }
        return rankIconPaths(paths, name).map(project::rawUrl)
    }
}

// Stream the tree and keep only possible artwork and manifests, not the full API response.
private fun treePage(reader: JsonReader, project: IconProject, paths: MutableList<String>): Boolean {
    var count = 0
    var truncated = false
    fun entries() {
        reader.beginArray()
        while (reader.hasNext()) {
            count++
            var path = ""
            var blob = false
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "type" -> blob = reader.nextString() == "blob"
                    "path" -> path = reader.nextString()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (blob && path.length in 1..1024 && (path.endsWith("AndroidManifest.xml") ||
                    path.endsWith(".png", true) || path.endsWith(".webp", true) || path.endsWith(".jpg", true))) {
                paths.add(path)
            }
        }
        reader.endArray()
    }
    if (project.gitlab) {
        entries()
        return count >= 100
    }
    reader.beginObject()
    while (reader.hasNext()) {
        when (reader.nextName()) {
            "tree" -> entries()
            "truncated" -> truncated = reader.nextBoolean()
            else -> reader.skipValue()
        }
    }
    reader.endObject()
    if (project.github && truncated) paths.clear()
    return !project.github && count > 0 && (truncated || count >= 1000)
}
