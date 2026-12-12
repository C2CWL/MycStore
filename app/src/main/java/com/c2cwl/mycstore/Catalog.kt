package com.c2cwl.mycstore

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

val providers = listOf("GitHub", "GitLab", "Codeberg", "F-Droid", "JSON")
fun sourceKey(kind: String, input: String, preview: Boolean): String {
    require(kind in providers)
    val text = input.trim().trimEnd('/')
    val value = when (kind) {
        "JSON" -> secureUrl(text).also { require(it.rawQuery == null && text.length < 1024) }.toString()
        "F-Droid" -> text.removePrefix("https://f-droid.org/packages/").also {
            require(it.length < 256 && it.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")))
        }
        else -> {
            val host = if (kind == "Codeberg") "codeberg.org" else "${kind.lowercase()}.com"
            val path = text.removePrefix("https://$host/")
            val parts = path.split('/')
            require(parts.size in 2..(if (kind == "GitLab") 10 else 2) && parts.all {
                it.matches(Regex("[a-zA-Z0-9_.-]{1,100}")) && it !in listOf(".", "..")
            })
            if (kind == "GitHub") path.lowercase() else path
        }
    }
    return "$kind|${if (preview && kind in listOf("GitHub", "Codeberg")) 1 else 0}|$value"
}
fun String.address() = substringAfterLast('|')
fun validateKey(key: String): String {
    require(sourceKey(key.substringBefore('|'), key.address(), key.contains("|1|")) == key)
    return key
}
fun Source.latest() = if (release.isEmpty()) null else decode(release)

data class Release(val tag: String, val files: List<Asset>, val preview: Boolean, val notes: String) {
    fun encode() = JSONObject().put("tag", tag).put("preview", preview).put("notes", notes)
        .put("files", JSONArray(files.map { it.json() })).toString()
}
fun Asset.json() = JSONObject().put("id", id).put("name", name).put("size", size)
    .put("digest", digest).put("url", url)
fun asset(item: JSONObject) = Asset(item.getLong("id"), item.getString("name"), item.getLong("size"),
    if (item.isNull("digest")) null else item.getString("digest"), item.optString("url", ""))
fun decode(value: String): Release {
    val data = JSONObject(value)
    val list = data.getJSONArray("files")
    return Release(data.getString("tag"), List(list.length()) { asset(list.getJSONObject(it)) },
        data.getBoolean("preview"), data.getString("notes"))
}

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

// Normalize other feeds into the same Rust ABI ranker. Zero means size must be learned over HTTPS.
fun normalize(kind: String, raw: String, path: String, previews: Boolean): JSONObject {
    val out = JSONObject()
    val assets = JSONArray()
    fun add(name: String, url: String, size: Long, digest: String? = null) {
        if (!name.endsWith(".apk", true)) return
        require(name.length <= 256 && size in 0..MAX_BYTES)
        val host = secureUrl(url).host
        if (kind == "JSON") require(host == secureUrl(path).host && size > 0 &&
            digest?.matches(Regex("sha256:[0-9a-fA-F]{64}")) == true)
        assets.put(Asset(assets.length()+1L, name, size, digest, url).json())
    }
    when (kind) {
        "F-Droid" -> {
            val data = JSONObject(raw)
            require(data.getString("packageName") == path)
            val code = data.getLong("suggestedVersionCode")
            require(code > 0)
            val pkg = data.getJSONArray("packages").objects().first { it.getLong("versionCode") == code }
            out.put("tag_name", "$code").put("body", pkg.getString("versionName"))
            add("${path}_$code.apk", "https://f-droid.org/repo/${path}_$code.apk", 0)
        }
        "Codeberg" -> {
            val data = JSONArray(raw).objects().first { !it.optBoolean("draft") && (previews || !it.optBoolean("prerelease")) }
            out.put("tag_name", data.getString("tag_name")).put("body", data.optString("body"))
                .put("prerelease", data.optBoolean("prerelease"))
            for (file in data.getJSONArray("assets").objects()) {
                add(file.getString("name"), file.getString("browser_download_url"), file.getLong("size"))
            }
        }
        "GitLab" -> {
            val data = JSONObject(raw)
            out.put("tag_name", data.getString("tag_name")).put("body", data.optString("description"))
            for (file in data.getJSONObject("assets").getJSONArray("links").objects()) {
                val url = file.getString("url")
                val name = file.optString("name").takeIf { it.endsWith(".apk", true) }
                    ?: URI(url).path?.substringAfterLast('/') ?: continue
                add(name, url, 0)
            }
        }
        "JSON" -> {
            val data = JSONObject(raw)
            out.put("tag_name", data.getString("tag")).put("body", data.optString("notes"))
            for (file in data.getJSONArray("files").objects()) add(file.getString("name"),
                file.getString("url"), file.getLong("size"), "sha256:${file.getString("sha256")}")
        }
        else -> error("Unsupported feed")
    }
    return out.put("assets", assets)
}

object Catalog {
    init { System.loadLibrary("mycstore") }
    private external fun selectApks(raw: String, device: String): String?

    suspend fun latest(context: Context, key: String): Release {
        val path = validateKey(key).address()
        val kind = key.substringBefore('|')
        val previews = key.contains("|1|")
        val url = when (kind) {
            "GitHub" -> "https://api.github.com/repos/$path/" + if (previews) "releases?per_page=10" else "releases/latest"
            "GitLab" -> "https://gitlab.com/api/v4/projects/${path.replace("/", "%2F")}/releases/permalink/latest"
            "Codeberg" -> "https://codeberg.org/api/v1/repos/$path/releases?limit=20"
            "F-Droid" -> "https://f-droid.org/api/v1/packages/$path"
            else -> path
        }
        val conn = Network(context).open(url, kind == "GitHub")
        val raw = try { conn.inputStream.bounded() } finally { conn.disconnect() }
        val external = if (kind == "GitHub") null else normalize(kind, raw, path, previews)
        val ranked = selectApks(external?.toString() ?: raw, Build.SUPPORTED_ABIS.joinToString(","))
            ?: throw Problem("invalid")
        val result = decode(ranked)
        require(result.tag.isNotBlank() && result.tag.length <= 256)
        val files = result.files.take(100).map { file ->
            require(file.name.length <= 256)
            if (external == null) file else asset(external.getJSONArray("assets").getJSONObject(file.id.toInt()-1))
        }
        return result.copy(notes = result.notes.take(16000), files = files)
    }
}
