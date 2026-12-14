package com.c2cwl.mycstore

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.security.MessageDigest

fun Transfer.asset() = asset(JSONObject(file))
fun Transfer.apk(context: Context) = File(context.filesDir, "verified/$id.apk")
fun Transfer.partial(context: Context) = File(context.filesDir, "pending/$id.part")
private fun Transfer.parts(context: Context) = File(context.filesDir, "pending/$id.parts")
fun Transfer.validator(context: Context) = File(context.filesDir, "pending/$id.etag")
internal fun Transfer.retryFile(context: Context) = RetryFile(File(context.filesDir, "pending/$id.retry"))

// UI reports are sampled and may miss the last writes before a disconnect.
internal fun Transfer.savedPayload(context: Context): List<File> {
    val target = apk(context)
    if (target.isFile) return listOf(target)
    val single = partial(context)
    if (single.length() > 0) return listOf(single)
    return parts(context).listFiles().orEmpty().filter { it.extension == "part" }
}

fun Transfer.cleanup(context: Context) {
    retryFile(context).clear()
    listOf(apk(context), partial(context), validator(context), validatorTemp(validator(context))).forEach { it.delete() }
    parts(context).deleteRecursively()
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
    val repoPackage = fdroidPackage(source.key)
    if (repoPackage != null) {
        if (repoPackage != apk.pkg || tag != apk.code.toString()) throw Problem("package")
        if (!signedAssetMatches(file, apk.signer)) throw Problem("signer")
    }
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
    if (task.state != "ready") runCatching { StoreImages.extract(context.applicationContext, task.source, file, info, sha) }
    return info to sha
}

internal suspend fun download(
    context: Context, task: Transfer, count: Int,
    begin: (Long) -> Unit,
    report: suspend (Long, Long, List<Float>) -> Unit
) {
    val asset = task.asset()
    begin(asset.size)
    val github = task.source.startsWith("GitHub|")
    val address = if (github) "https://api.github.com/repos/${task.source.address()}/releases/assets/${asset.id}" else asset.url
    val network = Network(context)
    downloadPayload(task.apk(context), task.partial(context), task.parts(context), task.validator(context),
        asset, count, report) { first, last, tag ->
        network.open(address, github, true, first, tag, last)
    }
}

internal suspend fun downloadPayload(
    target: File, partial: File, parts: File, metadata: File, asset: Asset, count: Int,
    report: suspend (Long, Long, List<Float>) -> Unit,
    open: suspend (Long, Long?, String) -> HttpURLConnection
) {
    if (asset.size !in 0..MAX_BYTES) throw Problem("size")
    if (!target.isFile && partial.length() == 0L && count > 1) {
        if (parallelPayload(parts, target, asset.size, {}, count = count, digest = asset.digest,
                report = report, open = open)) return
        report(0, asset.size, listOf(0f))
    }
    if (!parts.deleteRecursively()) throw java.io.IOException("discard segments")
    transferPayload(partial, metadata, target, asset, {}, { received, total ->
        report(received, total, listOf(if (total > 0) received.toFloat() / total else 0f))
    }) { offset, tag ->
        open(offset, null, tag)
    }
}
