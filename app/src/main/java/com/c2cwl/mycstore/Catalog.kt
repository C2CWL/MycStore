package com.c2cwl.mycstore

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

val providers = listOf("GitHub", "GitLab", "Codeberg", "F-Droid", "JSON")
fun sourceKey(kind: String, input: String, preview: Boolean): String {
    require(kind in providers || kind == FDROID_REPO_KIND)
    val text = input.trim().trimEnd('/')
    val value = when (kind) {
        FDROID_REPO_KIND -> text.also { require(parseFdroidSource(it) != null) }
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
    .put("digest", digest).put("url", url).also { if (signers.isNotEmpty()) it.put("signers", JSONArray(signers)) }
fun asset(item: JSONObject) = Asset(item.getLong("id"), item.getString("name"), item.getLong("size"),
    if (item.isNull("digest")) null else item.getString("digest"), item.optString("url", ""),
    item.optJSONArray("signers")?.let { list -> List(list.length()) { list.getString(it) } }.orEmpty())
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
        "Codeberg" -> {
            // "invalid" covers unusable releases. "repo_app" refers to signed catalogues only.
            val data = codebergRelease(JSONArray(raw), previews) ?: throw Problem("invalid")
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
                val (name, url) = gitlabApk(file) ?: continue
                add(name, url, 0)
            }
        }
        "JSON" -> {
            val data = JSONObject(raw)
            out.put("tag_name", data.requiredText("tag", "json_missing_")).put("body", data.optString("notes"))
            val files = data.optJSONArray("files") ?: throw Problem("json_missing_files")
            for (i in 0 until files.length()) {
                val prefix = "json_file_${i}_"
                val file = files.optJSONObject(i) ?: throw Problem(prefix + "name")
                val name = file.requiredText("name", prefix)
                if (!name.endsWith(".apk", true)) continue
                val url = file.requiredText("url", prefix)
                val size = file.opt("size")?.toString()?.toLongOrNull() ?: throw Problem(prefix + "size")
                add(name, url, size, "sha256:${file.requiredText("sha256", prefix)}")
            }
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
        if (kind == "F-Droid" || kind == FDROID_REPO_KIND) return signedLatest(context, key)
        val previews = key.contains("|1|")
        val url = when (kind) {
            "GitHub" -> "https://api.github.com/repos/$path/" + if (previews) "releases?per_page=30" else "releases/latest"
            "GitLab" -> "https://gitlab.com/api/v4/projects/${path.replace("/", "%2F")}/releases/permalink/latest"
            "Codeberg" -> "https://codeberg.org/api/v1/repos/$path/releases"
            else -> path
        }
        suspend fun readPage(address: String): String {
            val conn = Network(context).open(address, kind == "GitHub")
            return try { conn.inputStream.bounded() } finally { conn.disconnect() }
        }
        val raw = if (kind == "Codeberg" || (kind == "GitHub" && previews)) {
            val pages = mutableListOf<JSONArray>()
            for (n in 1..3) {
                val page = JSONArray(readPage(if (kind == "Codeberg") "$url?page=$n&limit=20" else "$url&page=$n"))
                pages.add(page)
                if (if (kind == "Codeberg") codebergRelease(page, previews) != null else githubPublished(page)) break
            }
            mergeReleasePages(pages)
        } else readPage(url)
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
