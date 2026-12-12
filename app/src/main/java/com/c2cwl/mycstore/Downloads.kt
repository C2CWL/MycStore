package com.c2cwl.mycstore

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

fun Transfer.asset() = asset(JSONObject(file))
fun Transfer.apk(context: Context) = File(context.filesDir, "verified/$id.apk")
fun Transfer.partial(context: Context) = File(context.filesDir, "pending/$id.part")
private fun Transfer.parts(context: Context) = File(context.filesDir, "pending/$id.parts")
fun Transfer.validator(context: Context) = File(context.filesDir, "pending/$id.etag")
fun Transfer.cleanup(context: Context) {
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
    return info to sha
}

val downloadSlots = Semaphore(2)

suspend fun download(
    context: Context, task: Transfer,
    begin: (Long) -> Unit, bytes: (Long, Long) -> Unit,
    progress: suspend (Int) -> Unit
) = downloadSlots.withPermit {
    val asset = task.asset()
    begin(asset.size)
    val github = task.source.startsWith("GitHub|")
    val address = if (github) "https://api.github.com/repos/${task.source.address()}/releases/assets/${asset.id}" else asset.url
    val network = Network(context)
    val target = task.apk(context)
    val partial = task.partial(context)
    val parts = task.parts(context)
    if (!target.isFile && partial.length() == 0L && asset.size in MIN_PARALLEL_BYTES..MAX_BYTES) {
        if (parallelPayload(parts, target, asset.size, progress, bytes) { first, last, tag ->
                network.open(address, github, true, first, tag, last)
            }) return@withPermit
    }
    parts.deleteRecursively()
    transferPayload(partial, task.validator(context), target, asset, progress, bytes) { offset, tag ->
        network.open(address, github, true, offset, tag)
    }
}
