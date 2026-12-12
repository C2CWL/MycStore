package com.c2cwl.mycstore

import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.compose.ui.platform.LocalContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    private val model by viewModels<StoreModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Library(model) }
    }
}

@Composable
private fun Library(model: StoreModel) {
    val state by model.screen.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var previews by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val busy = state.loading || state.transfer != null
    val dark = isSystemInDarkTheme()
    val paper = if (dark) Color(0xFF101114) else Color(0xFFF3F4F8)
    val surface = if (dark) Color(0xFF1D1F24) else Color.White
    val ink = if (dark) Color.White else Color(0xFF17191F)
    val accent = if (dark) Color(0xFF85AEFF) else Color(0xFF1459CA)
    val quiet = ink.copy(alpha = 0.68f)
    val body = TextStyle(color = ink, fontSize = 16.sp)
    val caption = TextStyle(color = quiet, fontSize = 14.sp)
    val card = Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(surface)
    val scroll = rememberScrollState()
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    fun search(value: String) {
        focus.clearFocus()
        query = value
        model.check(value, previews)
    }
    LaunchedEffect(state.loading, state.transfer) {
        if (state.loading || state.transfer != null) scroll.scrollTo(0)
    }
    Column(Modifier.fillMaxSize().background(paper).safeDrawingPadding().imePadding()
        .verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BasicText("MycStore", style = body.copy(fontSize = 34.sp, fontWeight = FontWeight.Bold))
        Row(card.padding(5.dp)) {
            listOf("仅正式版", "含预发布").forEachIndexed { index, label ->
                val selected = previews == (index == 1)
                BasicText(label, Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                    .background(if (selected) accent.copy(alpha = 0.14f) else surface)
                    .clickable(enabled = !busy, role = Role.Tab) {
                        previews = index == 1
                        if (query.isNotBlank()) search(query)
                    }.padding(vertical = 13.dp), style = body.copy(color = if (selected) accent else quiet,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center))
            }
        }
        Column(card.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BasicTextField(query, { query = it }, singleLine = true, textStyle = body,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), cursorBrush = SolidColor(accent),
                decorationBox = { input ->
                    Box {
                        if (query.isEmpty()) BasicText("作者/仓库名 或 GitHub 网址", style = body.copy(color = quiet))
                        input()
                    }
                })
            BasicText(if (state.loading) "正在查询…" else "查询版本",
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF1459CA))
                    .clickable(enabled = !busy, role = Role.Button) { search(query) }.padding(14.dp),
                style = body.copy(color = Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center))
        }
        state.error?.let { BasicText(it, card.padding(18.dp), style = body) }
        state.transfer?.let { asset ->
            Column(card.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BasicText(asset.name, style = body)
                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(paper)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(state.percent / 100f).background(accent))
                }
                BasicText(if (state.percent == 100) "正在核对安装包" else "已下载 ${state.percent}%", style = caption)
                BasicText("取消下载", Modifier.clickable(role = Role.Button) { model.cancel() }.padding(vertical = 14.dp),
                    style = body.copy(color = accent))
            }
        }
        state.ready?.let { apk ->
            Column(card.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BasicText("${apk.packageId}  ·  ${apk.version}", style = body.copy(fontWeight = FontWeight.Bold))
                BasicText(apk.name, style = caption)
                BasicText(apk.status, style = body)
                BasicText(if (apk.matched) "GitHub SHA-256 一致" else "发布方未提供摘要，无法比对", style = body)
                BasicText("文件 SHA-256\n${apk.hash}\n证书 SHA-256\n${apk.fingerprints}", style = caption)
                BasicText("继续到系统安装器", Modifier.clickable(role = Role.Button) { install(context, apk) }
                    .padding(vertical = 14.dp), style = body.copy(color = accent))
            }
        }
        state.result?.let { release ->
            Column(card.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BasicText(release.repo, style = caption)
                BasicText(release.tag + if (release.preview) "  ·  预发布" else "", style = body.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold))
                BasicText(if (release.files.isEmpty()) "未找到候选 APK" else "按设备架构排序 · 仅依据文件名", style = caption)
                var expanded by remember(release) { mutableStateOf(false) }
                if (release.notes.isNotBlank()) {
                    BasicText(if (expanded) "收起更新日志" else "查看更新日志",
                        Modifier.clickable { expanded = !expanded }.padding(vertical = 12.dp), style = body.copy(color = accent))
                    if (expanded) BasicText(release.notes.take(12000), style = caption)
                }
                var count by remember(release) { mutableIntStateOf(8) }
                release.files.take(count).forEach { asset ->
                    val size = "%.1f MiB".format(asset.size / 1048576.0)
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(paper)
                        .clickable(enabled = !busy, role = Role.Button) { model.fetch(asset) }.padding(14.dp)) {
                        BasicText(asset.name, style = body)
                        BasicText("下载  ·  $size", style = caption.copy(color = accent))
                    }
                }
                if (count < release.files.size) BasicText("显示更多安装包",
                    Modifier.clickable { count += 8 }.padding(vertical = 14.dp), style = body.copy(color = accent))
                BasicText(if (release.repo in state.saved) "取消收藏" else "收藏仓库",
                    Modifier.clickable(role = Role.Button) { model.toggle(release.repo) }.padding(vertical = 14.dp),
                    style = body.copy(color = accent))
            }
        }
        BasicText("我的收藏  ${state.saved.size}", style = body.copy(fontWeight = FontWeight.SemiBold))
        Column(card) {
            if (state.saved.isEmpty()) BasicText("收藏后，点仓库名即可重新查询。", Modifier.padding(18.dp), style = caption)
            state.saved.forEach { repo ->
                BasicText(repo, Modifier.fillMaxWidth().clickable(enabled = !busy, role = Role.Button) {
                    search(repo)
                }.padding(18.dp), style = body)
            }
        }
    }
}

private fun install(context: Context, apk: ReadyApk) {
    fun notice(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    if (!apk.file.isFile) return notice("缓存已清理，请重新下载")
    try {
        if (!context.packageManager.canRequestPackageInstalls()) {
            notice("授权后请返回此页，再次点击安装")
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")))
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.apk", apk.file)
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    } catch (_: android.content.ActivityNotFoundException) {
        notice("系统未提供安装入口")
    } catch (_: SecurityException) {
        notice("系统不允许安装，请检查权限")
    }
}
