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
