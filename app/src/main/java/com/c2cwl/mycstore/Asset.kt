package com.c2cwl.mycstore

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest

const val MAX_BYTES = 1024L * 1024 * 1024

data class Asset(val id: Long, val name: String, val size: Long, val digest: String?)

internal fun allowedRedirect(url: URI): Boolean = url.scheme == "https" &&
    url.rawUserInfo == null && url.port in listOf(-1, 443) &&
    url.host in setOf("github.com", "release-assets.githubusercontent.com",
        "objects.githubusercontent.com", "github-releases.githubusercontent.com")

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

internal fun copyChecked(asset: Asset, input: InputStream, output: OutputStream,
                         progress: (Int) -> Unit): String {
    if (asset.size !in 1..MAX_BYTES) throw IOException("仅支持 1 GiB 以内的 APK")
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var total = 0L
    var last = -1
    while (true) {
        val count = input.read(buffer)
        if (count == -1) break
        total += count
        if (total > asset.size) throw IOException("文件超出声明大小")
        hash.update(buffer, 0, count)
        output.write(buffer, 0, count)
        val percent = (total * 100 / asset.size).toInt()
        if (percent != last) progress(percent)
        last = percent
    }
    if (total != asset.size) throw IOException("下载不完整")
    val hex = hash.digest().hex()
    if (asset.digest != null && !asset.digest.equals("sha256:$hex", ignoreCase = true)) {
        throw IOException("发布摘要不匹配或不支持，已拒绝该文件")
    }
    return hex
}
