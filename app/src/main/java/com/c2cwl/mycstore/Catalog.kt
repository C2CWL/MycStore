package com.c2cwl.mycstore

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.first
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
fun Source.latest(): Release? {
    if (release.isEmpty()) return null
    val saved = decode(release)
    if (saved.suppressed) return null
    // Older cached GitLab responses never recorded the tag suffix as a prerelease.
    return if (key.startsWith("GitLab|") && !saved.preview && gitlabPrerelease(saved.tag, false))
        saved.copy(preview = true, hasPreviews = true) else saved
}

// A signed source with no eligible update must retain its index signer for source switching.
internal fun Source.indexFile() = release.takeIf { it.isNotEmpty() }?.let { decode(it).files.firstOrNull() }

data class Release(val tag: String, val files: List<Asset>, val preview: Boolean, val notes: String,
                   val hasPreviews: Boolean = preview, val suppressed: Boolean = false,
                   val versionName: String? = null) {
    fun encode() = JSONObject().put("tag", tag).put("preview", preview).put("notes", notes)
        .put("hasPreviews", hasPreviews).put("suppressed", suppressed).put("versionName", versionName)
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
        data.getBoolean("preview"), data.getString("notes"), data.optBoolean("hasPreviews", data.getBoolean("preview")),
        data.optBoolean("suppressed"), data.opt("versionName") as? String)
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
                .put("prerelease", gitlabPrerelease(data.getString("tag_name"), data.optBoolean("upcoming_release")))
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

    suspend fun latest(context: Context, key: String): Release? {
        validateKey(key)
        val source = context.records().source(key)
        val policy = context.settings.data.first().policyFor(key, source)
        if (fdroidPackage(key) != null) return signedLatest(context, key, policy)
        val list = projectVersions(context, key, policy)
        val local = source?.updatePackage()?.let { installed(context, it) }
        return list.recommended(policy, local, source ?: Source(key))?.release
    }

    internal suspend fun versions(context: Context, key: String): VersionList {
        validateKey(key)
        if (fdroidPackage(key) == null) return projectVersions(context, key, null)
        val app = signedApp(context, key, cached = true)
        return app.versionList(context.records().source(key), installed(context, app.packageName))
    }

    private suspend fun projectVersions(context: Context, key: String, policy: PrereleasePolicy?): VersionList {
        val kind = key.substringBefore('|')
        val path = key.address()
        val enough: (List<FeedItem>) -> Boolean = { fetched ->
            policy != null && fetched.any { policy.accepts(it.preview, fetched.any { item -> item.preview }) }
        }
        val items = projectFeed(kind, path, enough) { address ->
            val conn = Network(context).open(address, kind == "GitHub")
            try { conn.inputStream.bounded() } finally { conn.disconnect() }
        }
        if (items.isEmpty()) throw Problem("invalid")
        val hasPreviews = items.any { it.preview }
        val eligible = items.filter { policy == null || policy.accepts(it.preview, hasPreviews) }
        val entries = eligible.mapNotNull { item ->
            try {
                val raw = if (kind == "Codeberg") JSONArray().put(item.data).toString() else item.data.toString()
                val external = if (kind == "GitHub") null else normalize(kind, raw, path, true)
                // Pass one release at a time so JNI only ranks files, never releases by timestamp.
                val release = rank(raw, external)
                VersionEntry(release.copy(preview = item.preview, hasPreviews = hasPreviews), item.published)
            } catch (e: Exception) {
                // Reject an entire malformed release without losing the other pages or JSON diagnostics.
                if (eligible.size == 1) throw e
                null
            }
        }
        if (eligible.isNotEmpty() && entries.isEmpty()) throw Problem("invalid")
        return VersionList(entries, hasPreviews = hasPreviews)
    }

    private fun rank(raw: String, external: JSONObject?): Release {
        val ranked = selectApks(external?.toString() ?: raw, Build.SUPPORTED_ABIS.joinToString(","))
            ?: throw Problem("invalid")
        val result = decode(ranked)
        require(result.tag.isNotBlank() && result.tag.length <= 256)
        val files = result.files.take(100).map { file ->
            require(file.name.length <= 256 && file.size in 0..MAX_BYTES)
            if (external == null) file else asset(external.getJSONArray("assets").getJSONObject(file.id.toInt()-1))
        }
        return result.copy(notes = result.notes.take(16000), files = files)
    }
}
