package com.c2cwl.mycstore

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Composable
internal fun ChangelogViewer(name: String, entries: List<VersionEntry>, local: Identity?, auto: Boolean, close: () -> Unit) {
    val p = colors.current
    var translated by rememberSaveable { mutableStateOf(auto) }
    val translations = remember(p.zh) { mutableStateMapOf<String, String>() }
    val translator = remember { Mutex() }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(p.paper).safeDrawingPadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(48.dp).press(close).semantics { contentDescription = p.t("返回", "Back") }.panel(16),
                    contentAlignment = Alignment.Center) { StoreIcon(10, p.ink, Modifier.size(22.dp)) }
                Column {
                    TextLine(p.t("更新日志", "Changelog"), 20, bold = true)
                    Caption(name)
                }
            }
            Row(Modifier.fillMaxWidth().panel().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    TextLine(p.t("显示译文", "Show translations"), 15, bold = true)
                    Hint(p.t("英译中 · 首次需下载模型", "Chinese → English · first use downloads a model"))
                }
                Box(Modifier.weight(1f)) {
                    Segments(listOf(p.t("原文", "Original"), p.t("译文", "Translated")), if (translated) 1 else 0) {
                        translated = it == 1
                    }
                }
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (entries.isEmpty()) item { Hint(p.t("暂无更新日志。", "No release notes available.")) }
                items(entries) { entry ->
                    val installed = entry.installedOn(local)
                    val outline = if (installed) Modifier.border(2.dp, p.accent, RoundedCornerShape(22.dp)) else Modifier
                    Column(Modifier.fillMaxWidth().panel().then(outline).padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) { VersionHeading(entry, false, installed) }
                            releaseTime(entry)?.let { TextLine(it, 11, p.muted) }
                        }
                        val original = entry.release.notes
                        if (original.isBlank()) Hint(p.t("该版本没有更新日志。", "No notes for this version."))
                        else {
                            var failure by remember(original, translated, p.zh) { mutableStateOf<String?>(null) }
                            if (translated && translations[original] == null) {
                                LaunchedEffect(original, p.zh) {
                                    try {
                                        translator.withLock {
                                            if (translations[original] == null) translations[original] = translate(original, p.zh)
                                        }
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { failure = e.message?.takeIf { it.isNotBlank() }?.take(180) ?: p.label(e.reason()) }
                                }
                                if (failure == null) Hint(p.t("正在准备离线模型并翻译…", "Preparing model and translating…"))
                                else TextLine(p.t("翻译失败，已显示原文 · ", "Translation failed, showing original · ") + failure,
                                    13, p.danger)
                            }
                            val body = if (translated) translations[original] ?: original else original
                            SelectionContainer { TextLine(body, 15) }
                        }
                    }
                }
            }
        }
    }
}
