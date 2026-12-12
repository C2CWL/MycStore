package com.c2cwl.mycstore

import android.os.Bundle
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
        model.check(value)
    }
    LaunchedEffect(state.loading) { if (state.loading) scroll.scrollTo(0) }
    Column(Modifier.fillMaxSize().background(paper).safeDrawingPadding().imePadding()
        .verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BasicText("MycStore", style = body.copy(fontSize = 34.sp, fontWeight = FontWeight.Bold))
        BasicText("查找 GitHub 正式版", style = caption)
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
                    .clickable(enabled = !state.loading, role = Role.Button) { search(query) }.padding(14.dp),
                style = body.copy(color = Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center))
        }
        state.error?.let { BasicText(it, style = body) }
        state.result?.let { release ->
            Column(card.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BasicText(release.repo, style = caption)
                BasicText(release.tag, style = body.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold))
                BasicText(if (release.files.isEmpty()) "未找到候选 APK" else "按设备架构排序 · 仅依据文件名", style = caption)
                release.files.take(8).forEach { BasicText(it, style = body) }
                BasicText(if (release.repo in state.saved) "取消收藏" else "收藏仓库",
                    Modifier.clickable(role = Role.Button) { model.toggle(release.repo) }.padding(vertical = 14.dp),
                    style = body.copy(color = accent))
            }
        }
        BasicText("我的收藏  ${state.saved.size}", style = body.copy(fontWeight = FontWeight.SemiBold))
        Column(card) {
            if (state.saved.isEmpty()) BasicText("收藏后，点仓库名即可重新查询。", Modifier.padding(18.dp), style = caption)
            state.saved.forEach { repo ->
                BasicText(repo, Modifier.fillMaxWidth().clickable(enabled = !state.loading, role = Role.Button) {
                    search(repo)
                }.padding(18.dp), style = body)
            }
        }
    }
}
