package com.c2cwl.mycstore

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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

    suspend fun load(context: Context, image: RepoImage?, pkg: String?, full: Boolean = false): Bitmap? =
        withContext(Dispatchers.IO) {
            slots.withPermit {
                val directory = try { File(context.cacheDir, "store-images") }
                    catch (_: Exception) { return@withPermit null }
                val remote = if (image == null) null else safely {
                    val edge = when {
                        image.kind == ImageKind.Icon -> 320
                        full -> 1920
                        else -> 640
                    }
                    cached(directory, imageCacheKey(image), edge, image) { file -> fetchArtwork(image, file) }
                }
                if (remote != null || pkg.isNullOrBlank()) remote else safely { local(context, pkg, directory) }
            }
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
            val drawable = pm.getApplicationIcon(pkg).mutate()
            val bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, bitmap.width, bitmap.height)
            drawable.draw(Canvas(bitmap))
            file.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
    }

    // Thumbnails and the viewer share one encoded file, with separate sampled bitmaps.
    private suspend fun cached(
        directory: File, key: String, edge: Int, image: RepoImage?, write: suspend (File) -> Unit
    ): Bitmap? = locks[Math.floorMod(key.hashCode(), locks.size)].withLock {
        val memoryKey = "$key:$edge"
        memory.get(memoryKey)?.let { return@withLock it }
        directory.mkdirs()
        val file = File(directory, "$key.img")
        val limit = image?.kind?.limit ?: ImageKind.Icon.limit
        if (file.length() in 1..limit && valid(file, image)) {
            decode(file, edge)?.let {
                file.setLastModified(System.currentTimeMillis())
                memory.put(memoryKey, it)
                return@withLock it
            }
        }
        val temp = File.createTempFile("image-", ".part", directory)
        try {
            write(temp)
            currentCoroutineContext().ensureActive()
            if (temp.length() !in 1..limit) return@withLock null
            val bitmap = decode(temp, edge) ?: return@withLock null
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

    private fun decode(file: File, edge: Int): Bitmap? {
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
