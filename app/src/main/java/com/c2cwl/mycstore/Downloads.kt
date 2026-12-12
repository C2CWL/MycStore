package com.c2cwl.mycstore

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

class ReadyApk(val file: File, val name: String, val packageId: String, val version: String,
               val hash: String, val matched: Boolean, val fingerprints: String, val status: String)

private fun openAsset(repo: String, id: Long): HttpURLConnection {
    var url = URI("https://api.github.com/repos/$repo/releases/assets/$id")
    repeat(4) {
        val connection = url.toURL().openConnection() as HttpURLConnection
        var keep = false
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.setRequestProperty("Accept", "application/octet-stream")
            connection.setRequestProperty("User-Agent", "MycStore-Android")
            when (val code = connection.responseCode) {
                200 -> {
                    keep = true
                    return connection
                }
                301, 302, 303, 307, 308 -> {
                    val location = connection.getHeaderField("Location") ?: throw IOException("缺少下载链接")
                    url = url.resolve(location)
                    if (!allowedRedirect(url)) throw IOException("非 GitHub 下载地址")
                }
                else -> throw IOException("下载请求失败：$code")
            }
        } finally {
            if (!keep) connection.disconnect()
        }
    }
    throw IOException("下载重定向次数过多")
}

@Suppress("DEPRECATION")
private fun PackageInfo.signers(): Set<String> {
    val certs = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    if (certs.isNullOrEmpty()) throw IOException("无法读取 APK 签名")
    return certs.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }.toSet()
}

@Suppress("DEPRECATION")
private fun inspect(context: Context, file: File, asset: Asset, sha: String): ReadyApk {
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
    val apk = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: throw IOException("无效的 APK 或签名")
    val signers = apk.signers()
    val existing = try {
        pm.getPackageInfo(apk.packageName, flags)
    } catch (_: PackageManager.NameNotFoundException) { null }
    val status = if (existing == null) "未检测到可见的已安装版本，请核对来源" else {
        if (existing.signers() != signers) throw IOException("签名与已安装版本不同，已阻止安装")
        fun PackageInfo.code() = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
        if (apk.code() < existing.code()) throw IOException("版本低于已安装应用，已阻止降级")
        "已安装 ${existing.versionName} · 签名相同"
    }
    return ReadyApk(file, asset.name, apk.packageName, apk.versionName ?: "未知版本", sha,
        asset.digest != null, signers.joinToString("\n"), status)
}

suspend fun download(context: Context, repo: String, asset: Asset, progress: (Int) -> Unit): ReadyApk {
    if (asset.size !in 1..MAX_BYTES) throw IOException("仅支持 1 GiB 以内的 APK")
    val dir = File(context.cacheDir, "verified").apply { mkdirs() }
    dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86400000L }?.forEach { it.delete() }
    if (dir.usableSpace < asset.size) throw IOException("可用空间不足")
    val temporary = File.createTempFile("download", ".part", context.cacheDir)
    val task = currentCoroutineContext()
    try {
        val connection = openAsset(repo, asset.id)
        val sha = try {
            connection.inputStream.use { input ->
                temporary.outputStream().use { output ->
                    copyChecked(asset, input, output) { task.ensureActive(); progress(it) }
                }
            }
        } finally { connection.disconnect() }
        task.ensureActive()
        val target = File(dir, "$sha.apk")
        if (!temporary.renameTo(target)) throw IOException("保存文件失败")
        try {
            return inspect(context, target, asset, sha)
        } catch (e: Exception) {
            target.delete()
            throw e
        }
    } finally { temporary.delete() }
}
