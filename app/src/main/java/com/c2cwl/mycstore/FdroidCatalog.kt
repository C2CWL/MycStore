package com.c2cwl.mycstore

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

internal data class FdroidRepo(
    val id: String, val name: String, val url: String, val fingerprint: String, val builtIn: Boolean
)
internal data class FdroidApp(
    val repo: FdroidRepo, val packageName: String, val name: String, val summary: String,
    val categories: List<String>, val versions: List<FdroidVersion>,
    val webSite: String? = null, val issueTracker: String? = null,
    val artwork: Artwork = Artwork(), val lastUpdated: Long? = null, val author: String? = null
)
internal data class FdroidVersion(
    val name: String, val code: Long, val size: Long, val sha256: String, val signers: List<String>,
    val path: String, val minSdk: Int = 0, val maxSdk: Int? = null, val abis: List<String> = emptyList(),
    val notes: String = "", val targetSdk: Int? = null, val added: Long? = null,
    val releaseChannels: List<String>? = null
) {
    val preview get() = releaseChannels.orEmpty().any { it.equals("Beta", ignoreCase = true) }
}
internal data class FdroidSnapshot(val timestamp: Long, val apps: List<FdroidApp>)

internal data class IndexReport(val snapshot: FdroidSnapshot, val cached: Boolean = false, val sameEntry: Boolean = false)

internal fun noCache(conn: HttpURLConnection) {
    conn.setRequestProperty("Cache-Control", "no-cache")
    conn.setRequestProperty("Pragma", "no-cache")
}

private const val MAX_CUSTOM_REPOS = 64
private const val MAX_CONFIG_BYTES = 65536L
private const val MAX_SIGNED_ENTRY_BYTES = 1024L * 1024L
private const val CACHE_LIMIT = 48L * 1024L * 1024L
private const val FUTURE_SKEW = 48L * 60 * 60 * 1000
private val idPattern = Regex("[a-f0-9]{64}")
private val segmentPattern = Regex("[A-Za-z0-9_~+!.@-]+")
private val repoLock = Mutex()
private val refreshLocks = Array(8) { Mutex() }

private val builtInRepos = listOf(
    FdroidRepo("fdroid", "F-Droid", "https://f-droid.org/repo",
        "43238d512c1e5eb2d6569f4a3afbf5523418b82e0a3ed1552770abb9a9c9ccab", true),
    FdroidRepo("izzy", "IzzyOnDroid", "https://apt.izzysoft.de/fdroid/repo",
        "3bf0d6abfeae2f401707b6d966be743bf0eee49c2561b9ba39073711f628937a", true)
)

internal object FdroidCatalog {
    val defaults: List<FdroidRepo> get() = builtInRepos

    suspend fun repos(context: Context): List<FdroidRepo> = withContext(Dispatchers.IO) {
        repoLock.withLock { builtInRepos + readRepos(context) }
    }

    suspend fun add(context: Context, name: String, url: String, fingerprint: String): FdroidRepo =
        withContext(Dispatchers.IO) {
            val repo = customRepo(name, url, fingerprint)
            repoLock.withLock {
                val customs = readRepos(context)
                val existing = (builtInRepos + customs).firstOrNull { it.url == repo.url }
                if (existing != null) {
                    if (existing.fingerprint != repo.fingerprint) throw Problem("signer")
                    return@withLock existing
                }
                if (customs.size >= MAX_CUSTOM_REPOS) throw Problem("size")
                writeRepos(context, customs + repo)
                repo
            }
        }

    suspend fun remove(context: Context, repo: FdroidRepo) = withContext(Dispatchers.IO) {
        if (repo.builtIn || !idPattern.matches(repo.id)) throw Problem("invalid")
        mutex(repo).withLock {
            repoLock.withLock registryLock@{
                val customs = readRepos(context)
                if (customs.none { it == repo }) return@registryLock
                // Retain the small anti-rollback checkpoint even after removal, while deleting catalog data.
                readIndex(context, repo)?.let { index ->
                    writeRecord(checkpoint(context, repo), index.timestamp, index.indexHash)
                }
                writeRepos(context, customs.filterNot { it == repo })
                catalogFile(context, repo).delete()
                workDir(context, repo).deleteRecursively()
            }
        }
    }

    suspend fun cached(context: Context, repo: FdroidRepo): FdroidSnapshot? = withContext(Dispatchers.IO) {
        requireKnown(context, repo)
        // AtomicFile's recovery mutates its sidecars; the same lock coordinates readers and writers.
        mutex(repo).withLock {
            requireKnown(context, repo)
            readIndex(context, repo)?.snapshot(repo)
        }
    }

    suspend fun cachedForScan(context: Context, repo: FdroidRepo, wanted: Set<String>): ScanCatalog? =
        withContext(Dispatchers.IO) {
            mutex(repo).withLock {
                requireKnown(context, repo)
                readIndex(context, repo)?.scanCatalog(repo, wanted)
            }
        }

    suspend fun refresh(context: Context, repo: FdroidRepo): FdroidSnapshot = refreshReported(context, repo).snapshot

    suspend fun refreshReported(context: Context, repo: FdroidRepo): IndexReport = withContext(Dispatchers.IO) {
        mutex(repo).withLock {
            requireKnown(context, repo)
            val cached = readIndex(context, repo)
            val floor = readRecord(checkpoint(context, repo))
            // Use a per-repo scratch directory so a process death never accumulates full index files.
            val directory = workDir(context, repo)
            if (!directory.deleteRecursively() || !directory.mkdirs()) throw IOException("catalog scratch directory")
            try {
                refreshIndex(context, repo, cached, floor, directory)
            } finally { directory.deleteRecursively() }
        }
    }

    private suspend fun refreshIndex(
        context: Context, repo: FdroidRepo, cached: FdroidCachedIndex?, floor: Pair<Long, String>?, directory: File
    ): IndexReport {
        val entryFile = File.createTempFile("entry-", ".jar", directory)
        val entry = try {
            fetch(repo, "entry.jar", entryFile, null, MAX_SIGNED_ENTRY_BYTES)
            readSignedFdroidEntry(entryFile, repo.fingerprint)
        } finally { entryFile.delete() }
        if (entry.timestamp > System.currentTimeMillis() + FUTURE_SKEW) throw Problem("invalid")
        guardFdroidGeneration(entry, cached?.let { it.timestamp to it.indexHash })
        guardFdroidGeneration(entry, floor)
        // Older projections omitted metadata such as artwork. A delta cannot fill unchanged rows.
        if (cached?.completeProjection == true && cached.timestamp == entry.timestamp) return IndexReport(cached.snapshot(repo), sameEntry = true)

        val diff = cached?.takeIf { it.completeProjection && !it.reduced }?.let { entry.diffs[it.timestamp] }?.takeIf { it.size < entry.index.size }
        val projection = if (cached != null && diff != null) {
            try {
                val update = fetchProjection(repo, diff, directory, diff = true)
                applyFdroidDiff(cached.projection, update, entry.timestamp, entry.index.packages)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (e is Temporary && e.waitMillis > 0) throw e
                // An unavailable or invalid delta is never published; verify the full signed index instead.
                fetchFull(repo, entry, directory)
            }
        } else fetchFull(repo, entry, directory)
        val index = FdroidCachedIndex(entry.timestamp, entry.index.sha256, projection)
        val snapshot = index.snapshot(repo)
        currentCoroutineContext().ensureActive()
        writeIndex(catalogFile(context, repo), index)
        return IndexReport(snapshot)
    }
}

internal fun guardFdroidGeneration(entry: FdroidSignedEntry, cached: Pair<Long, String>?) {
    if (cached != null && (entry.timestamp < cached.first ||
            (entry.timestamp == cached.first && entry.index.sha256 != cached.second))) throw Problem("invalid")
}

private fun mutex(repo: FdroidRepo): Mutex = refreshLocks[(repo.id.hashCode() and Int.MAX_VALUE) % refreshLocks.size]

private suspend fun requireKnown(context: Context, repo: FdroidRepo) {
    if (FdroidCatalog.repos(context).none { it == repo }) throw Problem("invalid")
}

private fun workDir(context: Context, repo: FdroidRepo) = File(dataDir(context), "${repo.id}.work")

private fun dataDir(context: Context): File = File(context.noBackupFilesDir, "fdroid-index-v2").apply {
    if (!mkdirs() && !isDirectory) throw IOException("catalog directory")
}

private fun catalogFile(context: Context, repo: FdroidRepo) = AtomicFile(File(dataDir(context), "${repo.id}.json"))
private fun checkpoint(context: Context, repo: FdroidRepo) = AtomicFile(File(dataDir(context), "${repo.id}.generation"))
private fun registry(context: Context) = AtomicFile(File(dataDir(context), "repositories.json"))

private fun customRepo(name: String, url: String, fingerprint: String): FdroidRepo {
    val title = name.trim()
    if (title.isEmpty() || title.length > 96 || title.any { it.isISOControl() }) throw Problem("invalid")
    val address = fdroidRepoUrl(url)
    val pin = fdroidPin(fingerprint)
    val id = fdroidSha256("$address\u0000$pin".toByteArray())
    return FdroidRepo(id, title, address, pin, false)
}

internal fun fdroidPin(input: String): String {
    val normalized = input.trim().replace(":", "").replace(" ", "").lowercase(Locale.ROOT)
    if (!idPattern.matches(normalized)) throw Problem("signer")
    return normalized
}

internal fun fdroidRepoUrl(input: String): String {
    val raw = input.trim()
    val url = runCatching { URI(raw) }.getOrElse { throw Problem("invalid") }
    if (!url.scheme.equals("https", true) || url.host.isNullOrEmpty() ||
        url.rawUserInfo != null || url.port !in listOf(-1, 443) || url.rawQuery != null || url.rawFragment != null ||
        raw.length > 1500 || raw.any { it.isISOControl() }) throw Problem("invalid")
    val path = url.rawPath.orEmpty().trimEnd('/')
    if (path.isNotEmpty()) fdroidRelative(path)
    return "https://${url.host.lowercase(Locale.ROOT)}$path"
}

internal fun fdroidRelative(raw: String): String {
    val path = raw.removePrefix("/")
    if (path.isEmpty() || path.length > 1024 ||
        path.split('/').any { it == "." || it == ".." || !segmentPattern.matches(it) }) throw Problem("redirect")
    return path
}

private fun readRepos(context: Context): List<FdroidRepo> {
    val bytes = readAtomic(registry(context), MAX_CONFIG_BYTES) ?: return emptyList()
    return try {
        val rows = JSONArray(bytes.decodeToString())
        if (rows.length() > MAX_CUSTOM_REPOS) throw Problem("size")
        val repos = List(rows.length()) { index ->
            rows.getJSONObject(index).let { customRepo(it.getString("name"), it.getString("url"), it.getString("pin")) }
        }
        if ((builtInRepos + repos).map { it.url }.distinct().size != builtInRepos.size + repos.size) throw Problem("invalid")
        repos
    } catch (e: IOException) { throw e }
    catch (e: Exception) { throw Problem("invalid") }
}

private fun writeRepos(context: Context, repos: List<FdroidRepo>) {
    val rows = JSONArray()
    for (repo in repos) rows.put(JSONObject().put("name", repo.name).put("url", repo.url).put("pin", repo.fingerprint))
    writeAtomic(registry(context)) { it.write(rows.toString().toByteArray()) }
}

private fun readRecord(file: AtomicFile): Pair<Long, String>? {
    val record = readAtomic(file, 256)?.decodeToString() ?: return null
    val parts = record.split('\n')
    val timestamp = parts.getOrNull(0)?.toLongOrNull()?.takeIf { it > 0 } ?: throw Problem("invalid")
    val hash = parts.getOrNull(1)?.takeIf(idPattern::matches) ?: throw Problem("invalid")
    return timestamp to hash
}

private fun writeRecord(file: AtomicFile, timestamp: Long, hash: String) =
    writeAtomic(file) { it.write("$timestamp\n$hash".toByteArray()) }

private fun readIndex(context: Context, repo: FdroidRepo): FdroidCachedIndex? {
    val file = catalogFile(context, repo)
    val input = try { file.openRead() }
    catch (e: FileNotFoundException) { if (file.baseFile.exists()) throw e else return null }
    return input.use {
        if (it.channel.size() !in 1..CACHE_LIMIT) throw Problem("size")
        parseFdroidCache(it.reader(StandardCharsets.UTF_8))
    }
}

private fun writeIndex(file: AtomicFile, index: FdroidCachedIndex) = writeAtomic(file) { stream ->
    val out = stream.bufferedWriter(StandardCharsets.UTF_8)
    // Serialize one package at a time to avoid a second in-memory copy of the catalog.
    out.write("{\"projectionVersion\":$PROJECTION_VERSION,")
    if (index.reduced) out.write("\"reduced\":1,")
    out.write("\"timestamp\":${index.timestamp},\"indexHash\":\"")
    out.write(index.indexHash)
    out.write("\",\"packages\":{")
    val packages = index.projection.getJSONObject("packages")
    var first = true
    for (name in packages.keys()) {
        if (!first) out.write(",")
        first = false
        out.write(JSONObject.quote(name))
        out.write(":")
        out.write(packages.getJSONObject(name).toString())
    }
    out.write("}}")
    out.flush()
    if (stream.channel.size() > CACHE_LIMIT) throw Problem("size")
}

private suspend fun fetchFull(
    repo: FdroidRepo, entry: FdroidSignedEntry, directory: File
): JSONObject {
    val index = fetchProjection(repo, entry.index, directory, diff = false)
    validateFdroidProjection(index, entry.timestamp, entry.index.packages)
    return index
}

private suspend fun fetchProjection(repo: FdroidRepo, ref: FdroidIndexRef, directory: File, diff: Boolean): JSONObject {
    val file = File.createTempFile("index-", ".json", directory)
    return try {
        fetch(repo, ref.path, file, ref, ref.size)
        currentCoroutineContext().ensureActive()
        val projection = if (diff) parseFdroidProjection(file.reader(StandardCharsets.UTF_8), true)
            else fullFdroidProjection { file.reader(StandardCharsets.UTF_8) }
        if (projection.getJSONObject("packages").length() != ref.packages) throw Problem("size")
        projection
    } finally { file.delete() }
}

internal suspend fun fetchArtwork(image: RepoImage, target: File) {
    val repo = image.repo.copy(url = fdroidRepoUrl(image.repo.url))
    try {
        fetch(repo, image.path, target, null, image.kind.limit, image)
    } catch (e: Problem) {
        if (!image.legacyIcon || e.reason != "HTTP 404") throw e
        fetch(repo, "icons/${image.path.substringAfterLast('/')}", target, null, image.kind.limit, image)
    }
}

private suspend fun fetch(
    repo: FdroidRepo, relative: String, target: File, ref: FdroidIndexRef?, max: Long, image: RepoImage? = null
) {
    fun safePath(path: String) = if (image == null) fdroidRelative(path) else imagePath(path)
    val expectedSize = ref?.size ?: image?.size
    val expectedHash = ref?.sha256 ?: image?.sha256
    val base = URI(repo.url + "/")
    var current = base.resolve(safePath(relative))
    val redirects = mutableSetOf<URI>()
    repeat(4) {
        if (!redirects.add(current) || current.scheme != "https" || current.rawUserInfo != null ||
            !current.host.equals(base.host, true) || current.port !in listOf(-1, 443) ||
            current.rawQuery != null || current.rawFragment != null ||
            !current.rawPath.startsWith(base.rawPath)) throw Problem("redirect")
        safePath(current.rawPath.removePrefix(base.rawPath))
        val conn = current.toURL().openConnection() as HttpURLConnection
        try {
            noCache(conn)
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("User-Agent", "MycStore-Android")
            conn.setRequestProperty("Accept-Encoding", "identity")
            when (val status = conn.responseCode) {
                301, 302, 303, 307, 308 -> {
                    val location = conn.getHeaderField("Location") ?: throw Problem("redirect")
                    if (location.contains("..") || location.contains('%') || location.contains('\\')) throw Problem("redirect")
                    current = runCatching { current.resolve(location) }.getOrElse { throw Problem("redirect") }
                }
                200 -> {
                    val length = conn.contentLengthLong
                    if (length > max || (expectedSize != null && length >= 0 && length != expectedSize)) throw Problem("size")
                    val encoding = conn.getHeaderField("Content-Encoding")
                    if (encoding != null && !encoding.equals("identity", true)) throw Problem("invalid")
                    conn.inputStream.use { input ->
                        target.outputStream().buffered().use { output ->
                            val digest = MessageDigest.getInstance("SHA-256")
                            val buffer = ByteArray(64 * 1024)
                            var saved = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buffer)
                                if (n == -1) break
                                saved += n
                                if (saved > max) throw Problem("size")
                                digest.update(buffer, 0, n)
                                output.write(buffer, 0, n)
                            }
                            if (saved == 0L || (expectedSize != null && saved != expectedSize)) throw Problem("size")
                            if (expectedHash != null && digest.digest().hex() != expectedHash) throw Problem("hash")
                        }
                    }
                    return
                }
                429, 503 -> throw serverFailure(status, conn.retryDelay())
                408, in 500..599 -> throw Temporary("network")
                else -> throw Problem("HTTP $status")
            }
        } finally { conn.disconnect() }
    }
    throw Problem("redirect")
}

internal fun fdroidSha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

private fun readAtomic(file: AtomicFile, max: Long): ByteArray? {
    val stream = try { file.openRead() }
    catch (e: FileNotFoundException) { if (!file.baseFile.exists()) return null else throw e }
    return stream.use {
        if (it.channel.size() !in 1..max) throw Problem("size")
        it.readBytes()
    }
}

private inline fun writeAtomic(file: AtomicFile, write: (java.io.FileOutputStream) -> Unit) {
    val stream = file.startWrite()
    try {
        write(stream)
        file.finishWrite(stream)
    } catch (e: Throwable) {
        file.failWrite(stream)
        throw e
    }
}
