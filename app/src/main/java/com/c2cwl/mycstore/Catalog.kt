package com.c2cwl.mycstore

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Catalog {
    init { System.loadLibrary("mycstore") }
    private external fun selectApks(raw: String, device: String): String?

    fun latest(repo: String): Release {
        val connection = URL("https://api.github.com/repos/$repo/releases/latest")
            .openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "MycStore-Android")
            when (val code = connection.responseCode) {
                200 -> Unit
                404 -> throw IOException("找不到公开仓库或正式版发布记录")
                403, 429 -> throw IOException("请求受限，请稍后再试")
                else -> throw IOException("GitHub 返回 $code")
            }
            val raw = connection.inputStream.bufferedReader().use { reader ->
                val buffer = CharArray(8192)
                buildString {
                    while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        if (length + n > 2_000_000) throw IOException("发布信息过大")
                        append(buffer, 0, n)
                    }
                }
            }
            val result = selectApks(raw, Build.SUPPORTED_ABIS.joinToString(","))
                ?: throw IOException("无法解析发布信息")
            val data = JSONObject(result)
            val files = data.getJSONArray("files")
            return Release(repo, data.getString("tag"), List(files.length()) { files.getString(it) })
        } finally {
            connection.disconnect()
        }
    }
}

data class Release(val repo: String, val tag: String, val files: List<String>)
data class Screen(val saved: List<String>, val loading: Boolean = false,
                  val result: Release? = null, val error: String? = null)

class StoreModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("sources", 0)
    private val state = MutableStateFlow(Screen(prefs.getStringSet("repos", emptySet()).orEmpty().sorted()))
    val screen = state.asStateFlow()

    fun toggle(repo: String) {
        val saved = state.value.saved.toMutableSet()
        if (!saved.add(repo)) saved.remove(repo)
        prefs.edit().putStringSet("repos", saved).apply()
        state.value = state.value.copy(saved = saved.sorted())
    }

    fun check(text: String) {
        if (state.value.loading) return
        val repo = text.trim().removePrefix("https://github.com/").trimEnd('/').lowercase()
        if (!repo.matches(Regex("[a-z0-9][a-z0-9-]{0,38}/[a-z0-9._-]{1,100}")) ||
            repo.substringAfter('/') in listOf(".", "..")) {
            state.value = Screen(state.value.saved, error = "请输入 owner/repo 或 GitHub 仓库网址")
            return
        }
        state.value = Screen(state.value.saved, loading = true)
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { Catalog.latest(repo) }
                state.value = Screen(state.value.saved, result = result)
            } catch (e: IOException) {
                state.value = Screen(state.value.saved, error = e.message ?: "网络连接失败")
            }
        }
    }
}
