package com.c2cwl.mycstore

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

internal object StoreImages {
    private const val DISK_LIMIT = 64L * 1024 * 1024
    private val memory = object : LruCache<String, Bitmap>(
        minOf(24L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val slots = Semaphore(3)
    private val locks = Array(32) { Mutex() }
    private val cleanup = Mutex()
    private var writes = 0

    private val archiveChanges = MutableSharedFlow<String>()
    private val extraction = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    suspend fun load(context: Context, image: RepoImage, full: Boolean = false): Bitmap? =
        withContext(Dispatchers.IO) {
            slots.withPermit {
                safely {
                    val edge = when {
                        image.kind == ImageKind.Icon -> 320
                        full -> 1920
                        else -> 640
                    }
                    cached(File(context.cacheDir, "store-images"), imageCacheKey(image), edge, image) {
                        fetchArtwork(image, it)
                    }
                }
            }
        }

    suspend fun icon(context: Context, source: Source, pkg: String?, app: FdroidApp?): Bitmap? =
        withContext(Dispatchers.IO) {
            safely {
                val release = source.release.takeIf { it.isNotEmpty() }?.let { decode(it) }
                val expected = source.signer.takeIf { it.isNotEmpty() }?.split('\n')
                    ?: release?.files?.firstOrNull()?.signers?.takeIf { it.isNotEmpty() }
                    ?: app?.versions?.firstOrNull()?.signers.orEmpty()
                val image = app?.artwork?.icon
                val id = archiveId(source.key)
                val archive = context.getSharedPreferences("store-apk-icons", 0).getString(id, null)?.split('|', limit = 3)
                val usable = archive?.takeIf { it.size == 3 && (pkg == null || pkg == it[0]) &&
                    (expected.isEmpty() || matchesSigner(expected, it[1])) }
                val actualPackage = pkg ?: usable?.get(0)
                val signers = expected.ifEmpty { usable?.get(1)?.split('\n').orEmpty() }
                val identity = actualPackage?.let { name ->
                    slots.withPermit { runCatching { installed(context, name) }.getOrNull() }
                }
                val order = iconOrder(signers, identity?.signer, image != null, source.key.substringBefore('|'))
                val directory = File(context.cacheDir, "store-images")
                for (layer in order) {
                    val result = when (layer) {
                        IconLayer.Installed -> slots.withPermit { safely { local(context, checkNotNull(actualPackage), directory) } }
                        IconLayer.Archive -> usable?.let { record ->
                            slots.withPermit { safely { cached(directory, archiveKey(id, record[2]), 192, null, null) } }
                        }
                        IconLayer.Index -> load(context, checkNotNull(image))
                        IconLayer.Repository -> RepositoryIcons.load(context, source.key, release?.tag.orEmpty(), order)
                        // The resolver stores one outcome, including a possible developer fallback.
                        IconLayer.Developer, IconLayer.Letters -> null
                    }
                    if (result != null) return@safely result
                }
                null
            }
        }

    // Scanning must never fall through to a network image layer.
    suspend fun installedIcon(context: Context, pkg: String): Bitmap? = withContext(Dispatchers.IO) {
        slots.withPermit { safely { local(context, pkg, File(context.cacheDir, "store-images")) } }
    }

    private fun archiveSource(key: String) =
        if (key.startsWith("F-Droid|") && fdroidPackage(key) != null) fdroidSourceKey("fdroid", key.address()) else key

    // Subscribe before the initial load so a just-finished extraction cannot be missed.
    fun iconUpdates(key: String) = archiveChanges.onSubscription { emit(archiveSource(key)) }
        .filter { it == archiveSource(key) }

    private fun archiveId(key: String) = fdroidSha256(archiveSource(key).toByteArray())

    private fun archiveKey(id: String, sha: String) = fdroidSha256("apk:$id:$sha".toByteArray())

    @Suppress("DEPRECATION")
    fun extract(context: Context, source: String, file: File, info: Identity, sha: String) {
        extraction.launch {
            safely {
                val id = archiveId(source)
                val bitmap = cached(File(context.cacheDir, "store-images"), archiveKey(id, sha), 192, null) { target ->
                    val pm = context.packageManager
                    val archive = checkNotNull(pm.getPackageArchiveInfo(file.path, 0))
                    check(archive.packageName == info.pkg)
                    val app = checkNotNull(archive.applicationInfo)
                    check(app.icon != 0)
                    app.sourceDir = file.path
                    app.publicSourceDir = file.path
                    writeIcon(app.loadIcon(pm), target)
                }
                if (bitmap != null) {
                    context.getSharedPreferences("store-apk-icons", 0).edit()
                        .putString(id, "${info.pkg}|${info.signer}|$sha").apply()
                    archiveChanges.emit(archiveSource(source))
                }
                bitmap
            }
        }
    }

    suspend fun remote(context: Context, url: String, time: Long, http: IconHttp?): Bitmap? {
        val key = fdroidSha256("project:$time:$url".toByteArray())
        val directory = File(context.cacheDir, "store-images")
        if (http == null) return cached(directory, key, 320, null, null)
        return cached(directory, key, 320, null) { http.image(url, it) }
    }

    private suspend fun safely(block: suspend () -> Bitmap?): Bitmap? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        memory.evictAll()
        null
    }

    @Suppress("DEPRECATION")
    private suspend fun local(context: Context, pkg: String, directory: File): Bitmap? {
        val pm = context.packageManager
        val info = pm.getPackageInfo(pkg, 0)
        val key = fdroidSha256("installed:$pkg:${info.lastUpdateTime}".toByteArray())
        return cached(directory, key, 192, null) { file ->
            writeIcon(pm.getApplicationIcon(pkg), file)
        }
    }

    private fun writeIcon(icon: Drawable, file: File) {
        val drawable = icon.mutate()
        val bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, bitmap.width, bitmap.height)
        drawable.draw(Canvas(bitmap))
        file.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    // Thumbnails and the viewer share one encoded file, with separate sampled bitmaps.
    private suspend fun cached(
        directory: File, key: String, edge: Int, image: RepoImage?, write: (suspend (File) -> Unit)?
    ): Bitmap? = locks[Math.floorMod(key.hashCode(), locks.size)].withLock {
        val memoryKey = "$key:$edge"
        memory.get(memoryKey)?.let { return@withLock it }
        directory.mkdirs()
        val file = File(directory, "$key.img")
        val limit = image?.kind?.limit ?: ImageKind.Icon.limit
        if (file.length() in 1..limit && valid(file, image)) {
            decodeBitmap(file, edge)?.let {
                file.setLastModified(System.currentTimeMillis())
                memory.put(memoryKey, it)
                return@withLock it
            }
        }
        if (write == null) return@withLock null
        val temp = File.createTempFile("image-", ".part", directory)
        try {
            write(temp)
            currentCoroutineContext().ensureActive()
            if (temp.length() !in 1..limit) return@withLock null
            val bitmap = decodeBitmap(temp, edge) ?: return@withLock null
            memory.put(memoryKey, bitmap)
            if (temp.renameTo(file)) trim(directory, file.length())
            bitmap
        } finally {
            temp.delete()
        }
    }

    private fun valid(file: File, image: RepoImage?): Boolean {
        if (image?.size != null && image.size != file.length()) return false
        val expected = image?.sha256 ?: return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32768)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().hex() == expected
    }

    private fun decodeBitmap(file: File, edge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        bounds.inSampleSize = imageSample(bounds.outWidth, bounds.outHeight, edge) ?: return null
        bounds.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(file.path, bounds)
    }

    private suspend fun trim(directory: File, bytes: Long) = cleanup.withLock {
        if (writes++ % 16 != 0 && bytes < 512 * 1024) return@withLock
        val files = directory.listFiles() ?: return@withLock
        val stale = System.currentTimeMillis() - 24 * 60 * 60_000L
        files.filter { it.extension == "part" && it.lastModified() < stale }.forEach { it.delete() }
        val cached = files.filter { it.extension == "img" }
        var total = cached.sumOf { it.length() }
        if (total <= DISK_LIMIT && cached.size <= 1500) return@withLock
        var count = cached.size
        for (file in cached.sortedBy { it.lastModified() }) {
            if (total <= DISK_LIMIT * 3 / 4 && count <= 1200) break
            val length = file.length()
            if (file.delete()) { total -= length; count-- }
        }
    }
}
