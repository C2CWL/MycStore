package com.c2cwl.mycstore

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

fun Transfer.asset() = asset(JSONObject(file))
fun Transfer.apk(context: Context) = File(context.filesDir, "verified/$id.apk")
fun Transfer.partial(context: Context) = File(context.filesDir, "pending/$id.part")
fun Transfer.validator(context: Context) = File(context.filesDir, "pending/$id.etag")
fun Transfer.cleanup(context: Context) {
    listOf(apk(context), partial(context), validator(context)).forEach { it.delete() }
}

// Preserve flavor / ABI markers; only remove an explicit release token.
fun variant(name: String, tag: String): String {
    val version = tag.removePrefix("v").removePrefix("V")
    if (version.isBlank()) return name
    return name.replace(Regex("(?i)(^|[-_.+])v?${Regex.escape(version)}(?=[-_.+]|$)"), "$1#")
}

data class Identity(val pkg: String, val code: Long, val signer: String, val name: String = "")

fun needsDownload(source: Source, tag: String, file: Asset, local: Identity?): Boolean {
    if (source.verifiedTag != tag || source.verifiedAsset.isEmpty() || local == null) return true
    val checked = asset(JSONObject(source.verifiedAsset))
    return checked != file || local.code < source.verifiedCode
}

fun checkIdentity(source: Source, tag: String, file: Asset, apk: Identity, installed: Identity?): String {
    if (source.key.startsWith("F-Droid|") && (source.key.address() != apk.pkg || tag != apk.code.toString())) throw Problem("package")
    if (source.pkg.isNotEmpty()) {
        if (source.pkg != apk.pkg || source.variant != variant(file.name, tag)) throw Problem("package")
        if (source.signer != apk.signer) throw Problem("signer")
    }
    if (installed == null) return if (BuildVisibility.restricted()) "unknown" else "absent"
    if (installed.signer != apk.signer) throw Problem("signer")
    if (installed.code > apk.code) throw Problem("downgrade")
    return if (installed.code == apk.code) "current" else "upgrade"
}

private object BuildVisibility { fun restricted() = Build.VERSION.SDK_INT >= 30 }

@Suppress("DEPRECATION")
private fun flags() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

@Suppress("DEPRECATION")
private fun PackageInfo.identity(): Identity {
    val certs = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    if (certs.isNullOrEmpty()) throw Problem("signer")
    val signer = certs.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }.sorted().joinToString("\n")
    return Identity(packageName, if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong(), signer, versionName.orEmpty())
}

@Suppress("DEPRECATION")
fun installed(context: Context, pkg: String): Identity? = try {
    context.packageManager.getPackageInfo(pkg, flags()).identity()
} catch (_: PackageManager.NameNotFoundException) { null }

@Suppress("DEPRECATION")
fun inspect(context: Context, task: Transfer, source: Source): Pair<Identity, String> {
    val file = task.apk(context)
    val asset = task.asset()
    val sha = file.inputStream().use { verify(if (asset.size == 0L) asset.copy(size = file.length()) else asset, it) }
    if (task.sha.isNotEmpty() && task.sha != sha) throw Problem("hash")
    val info = context.packageManager.getPackageArchiveInfo(file.path, flags())?.identity() ?: throw Problem("invalid")
    checkIdentity(source, task.tag, asset, info, installed(context, info.pkg))
    return info to sha
}

val downloadSlots = Semaphore(2)

suspend fun download(context: Context, task: Transfer, progress: suspend (Int) -> Unit) = downloadSlots.withPermit {
    val file = task.partial(context)
    val validator = task.validator(context)
    val target = task.apk(context)
    file.parentFile!!.mkdirs()
    target.parentFile!!.mkdirs()
    val asset = task.asset()
    if (asset.size !in 0..MAX_BYTES) throw Problem("size")
    val github = task.source.startsWith("GitHub|")
    val address = if (github) "https://api.github.com/repos/${task.source.address()}/releases/assets/${asset.id}" else asset.url
    val metadata = if (validator.exists()) validator.readLines() else emptyList()
    val previous = metadata.getOrNull(1).orEmpty()
    val expected = asset.size.takeIf { it > 0 } ?: metadata.firstOrNull()?.toLongOrNull() ?: 0L
    var offset = resumeOffset(file.length(), expected, asset.digest, previous)
    repeat(2) {
        val conn = Network(context).open(address, github, true, offset, if (offset > 0) previous else "")
        try {
            val etag = conn.getHeaderField("ETag").orEmpty().takeIf { strong(it) }.orEmpty()
            val append = canAppend(conn.responseCode, offset, expected, conn.getHeaderField("Content-Range"), previous, etag)
            if (!append && conn.responseCode != 200) {
                offset = 0
                return@repeat
            }
            if (!append) offset = 0
            val size = if (append) expected else if (asset.size > 0) asset.size else conn.contentLengthLong
            if (size !in 1..MAX_BYTES) throw Problem("size")
            if (file.parentFile!!.usableSpace < size - offset) throw Problem("space")
            FileOutputStream(file, append).use { output ->
                validator.writeText("$size\n$etag")
                conn.inputStream.use { input -> stream(input, output, offset, size, progress) }
            }
            if (!file.renameTo(target)) throw IOException()
            validator.delete()
            return@withPermit
        } finally { conn.disconnect() }
    }
    throw Problem("range")
}
