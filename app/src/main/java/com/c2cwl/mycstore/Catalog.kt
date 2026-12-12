package com.c2cwl.mycstore

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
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

    fun latest(repo: String, previews: Boolean): Release {
        val endpoint = if (previews) "releases?per_page=10" else "releases/latest"
        val connection = URL("https://api.github.com/repos/$repo/$endpoint")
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
                ?: throw IOException("没有可用的发布记录或解析失败")
            val data = JSONObject(result)
            val files = data.getJSONArray("files")
            return Release(repo, data.getString("tag"), List(files.length()) {
                val item = files.getJSONObject(it)
                Asset(item.getLong("id"), item.getString("name"), item.getLong("size"),
                    if (item.isNull("digest")) null else item.getString("digest"))
            }, data.getBoolean("preview"), data.getString("notes"))
        } finally {
            connection.disconnect()
        }
    }
}

data class Release(val repo: String, val tag: String, val files: List<Asset>, val preview: Boolean, val notes: String)
data class Screen(val saved: List<String>, val loading: Boolean = false,
                  val result: Release? = null, val error: String? = null,
                  val transfer: Asset? = null, val percent: Int = 0, val ready: ReadyApk? = null)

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

    private var job: Job? = null
    fun cancel() { job?.cancel() }

    fun fetch(asset: Asset) {
        val current = state.value
        val release = current.result ?: return
        if (current.transfer != null) return
        state.value = current.copy(transfer = asset, ready = null, percent = 0, error = null)
        job = viewModelScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    download(getApplication(), release.repo, asset) { n -> state.update { it.copy(percent = n) } }
                }
                state.update { it.copy(ready = apk) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(error = if (e.javaClass == IOException::class.java) e.message
                    else "下载或解析失败，请检查网络与安装包") }
            } finally {
                state.update { it.copy(transfer = null) }
            }
        }
    }

    fun check(text: String, previews: Boolean) {
        if (state.value.loading || state.value.transfer != null) return
        val repo = text.trim().removePrefix("https://github.com/").trimEnd('/').lowercase()
        if (!repo.matches(Regex("[a-z0-9][a-z0-9-]{0,38}/[a-z0-9._-]{1,100}")) ||
            repo.substringAfter('/') in listOf(".", "..")) {
            state.value = Screen(state.value.saved, error = "请输入 owner/repo 或 GitHub 仓库网址")
            return
        }
        state.value = Screen(state.value.saved, loading = true)
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { Catalog.latest(repo, previews) }
                state.value = Screen(state.value.saved, result = result)
            } catch (e: IOException) {
                state.value = Screen(state.value.saved, error = e.message ?: "网络连接失败")
            }
        }
    }
}
