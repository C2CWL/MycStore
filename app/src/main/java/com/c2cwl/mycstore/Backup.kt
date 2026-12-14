package com.c2cwl.mycstore

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import org.json.JSONObject
import org.json.JSONArray
import java.net.HttpURLConnection
import java.io.InputStream

// Never export credentials, signers, downloaded paths or network responses.
fun backup(sources: List<Source>, prefs: Preferences = emptyPreferences()): String {
    val rows = JSONArray()
    for (source in sources) rows.put(JSONObject().put("key", source.key).put("ignored", source.ignored)
        .put("prerelease", prefs.policy(source.key).name))
    return JSONObject().put("schema", 1).put("sources", rows).toString()
        .also { require(it.length <= 1_000_000 && sources.size <= 500) }
}

internal data class RestoredSource(val source: Source, val policy: PrereleasePolicy) {
    val key get() = source.key
}

fun restore(text: String): List<Source> = restoreSubscriptions(text).map { it.source }

internal fun restoreSubscriptions(text: String): List<RestoredSource> {
    val json = JSONObject(text)
    require(json.getInt("schema") == 1)
    val list = json.getJSONArray("sources")
    require(list.length() <= 500)
    return List(list.length()) { i ->
        val item = list.getJSONObject(i)
        val row = Source(validateKey(item.getString("key")), ignored = item.getString("ignored").also { require(it.length <= 256) })
        RestoredSource(row, prereleasePolicy(row.key, item.opt("prerelease") as? String))
    }.distinctBy { it.key }
}

fun InputStream.bounded(): String = bufferedReader().use { reader ->
    val buffer = CharArray(8192)
    buildString {
        while (true) {
            val n = reader.read(buffer)
            if (n < 0) break
            if (length + n > 1_000_000) throw Problem("size")
            append(buffer, 0, n)
        }
    }
}

fun document(context: Context, uri: Uri, content: String?): String? {
    val resolver = context.contentResolver
    if (content == null) return requireNotNull(resolver.openInputStream(uri)).bounded()
    requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(content.toByteArray()) }
    return null
}

fun dav(context: Context, content: String?): String? {
    val settings = JSONObject(Vault(context).get("dav"))
    val uri = secureUrl(settings.getString("url"))
    val connection = uri.toURL().openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
        val user = settings.getString("user")
        if (user.isNotEmpty()) {
            val auth = Base64.encodeToString("$user:${settings.getString("pass")}".toByteArray(), Base64.NO_WRAP)
            connection.setRequestProperty("Authorization", "Basic $auth")
        }
        if (content != null) {
            connection.requestMethod = "PUT"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(content.toByteArray()) }
        }
        if (connection.responseCode !in 200..204) throw Problem("HTTP ${connection.responseCode}")
        return if (content == null) connection.inputStream.bounded() else null
    } finally { connection.disconnect() }
}
