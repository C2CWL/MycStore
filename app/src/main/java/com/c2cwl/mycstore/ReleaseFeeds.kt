package com.c2cwl.mycstore

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

internal fun codebergRelease(page: JSONArray, previews: Boolean): JSONObject? =
    (0 until page.length()).mapNotNull { page.optJSONObject(it) }.firstOrNull {
        !it.optBoolean("draft") && (previews || !it.optBoolean("prerelease"))
    }

internal fun githubPublished(page: JSONArray): Boolean = (0 until page.length()).any { i ->
    val item = page.optJSONObject(i)
    item != null && item.opt("draft") == false && item.opt("published_at") is String
}

internal fun mergeReleasePages(pages: List<JSONArray>): String {
    val merged = JSONArray()
    for (page in pages) for (i in 0 until page.length()) merged.put(page.get(i))
    return merged.toString()
}

private fun apkFilename(value: String): String? =
    value.substringAfterLast('/').substringAfterLast('\\').takeIf { it.endsWith(".apk", true) }

private fun linkFilename(url: String): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    apkFilename(uri.path.orEmpty())?.let { return it }
    for (param in uri.rawQuery.orEmpty().split('&')) {
        val key = param.substringBefore('=').lowercase()
        if (key !in listOf("filename", "file", "response-content-disposition")) continue
        val value = URLDecoder.decode(param.substringAfter('=', ""), "UTF-8")
        val name = if (key == "response-content-disposition") value.substringAfterLast('=')
            .substringAfter("''").trim().trim('"') else value
        apkFilename(name)?.let { return it }
    }
    return null
}

private val packageFilename = Regex("""(?i)[^\s/\\()\[\]"]+\.apk(?=$|[\s()\[\],])""")

internal fun gitlabApk(file: JSONObject): Pair<String, String>? {
    val original = file.optString("url", "")
    val direct = file.optString("direct_asset_url", "").takeIf { it.startsWith("https://") }
    val url = direct ?: original
    val label = file.optString("name", "")
    val name = apkFilename(label) ?: linkFilename(url) ?: linkFilename(original)
        ?: (if (file.optString("link_type") == "package") packageFilename.find(label)?.value else null)
        ?: return null
    return name to url
}

internal fun JSONObject.requiredText(field: String, prefix: String): String =
    (opt(field) as? String)?.takeIf { it.isNotBlank() } ?: throw Problem(prefix + field)

internal data class FeedItem(val data: JSONObject, val preview: Boolean, val published: Long?)

private fun JSONObject.time(field: String): Long? = (opt(field) as? String)?.let {
    runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull()
}

// [enough] lets an update check stop paging once the fetched pages already hold an eligible release.
internal suspend fun projectFeed(
    kind: String, path: String, enough: (List<FeedItem>) -> Boolean = { false }, read: suspend (String) -> String
): List<FeedItem> {
    if (kind == "JSON") return listOf(FeedItem(JSONObject(read(path)), false, null))
    val pages = mutableListOf<JSONArray>()
    val limit = if (kind == "Codeberg") 20 else 30
    for (page in 1..3) {
        val url = when (kind) {
            "GitHub" -> "https://api.github.com/repos/$path/releases?per_page=30&page=$page"
            "Codeberg" -> "https://codeberg.org/api/v1/repos/$path/releases?page=$page&limit=20"
            "GitLab" -> "https://gitlab.com/api/v4/projects/${path.replace("/", "%2F")}/releases?per_page=30&order_by=released_at&sort=desc"
            else -> throw Problem("invalid")
        }
        val items = JSONArray(read(url))
        pages.add(items)
        if (kind == "GitLab" || items.length() < limit || enough(feedItems(kind, pages))) break
    }
    return feedItems(kind, pages)
}

private fun feedItems(kind: String, pages: List<JSONArray>): List<FeedItem> {
    val all = JSONArray(mergeReleasePages(pages))
    return (0 until all.length()).mapNotNull { i ->
        val item = all.optJSONObject(i) ?: return@mapNotNull null
        if (item.optBoolean("draft")) return@mapNotNull null
        when (kind) {
            "GitHub" -> {
                if (item.opt("draft") != false || item.opt("published_at") !is String) return@mapNotNull null
                FeedItem(item, item.optBoolean("prerelease"), item.time("published_at"))
            }
            "Codeberg" -> FeedItem(item, item.optBoolean("prerelease"),
                item.time("published_at") ?: item.time("created_at"))
            else -> FeedItem(item, gitlabPrerelease(item.getString("tag_name"), item.optBoolean("upcoming_release")),
                item.time("released_at"))
        }
    }.sortedByDescending { it.published }.distinctBy { it.data.getString("tag_name") }
}
