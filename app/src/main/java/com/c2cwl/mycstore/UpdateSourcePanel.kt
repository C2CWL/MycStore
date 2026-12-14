package com.c2cwl.mycstore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun UpdateSourcePanel(model: StoreModel, source: Source, openSource: (String) -> Unit) {
    val pkg = source.updatePackage() ?: return
    val p = colors.current
    val prefs by model.fdState.collectAsStateWithLifecycle()
    val loaded: List<Source>? by model.sources.collectAsStateWithLifecycle(initialValue = null)
    val sources = loaded ?: return
    val selectedKey = prefs.selected[pkg]
    var choosing by remember(pkg, selectedKey) { mutableStateOf(false) }
    if (selectedKey != null && sources.none { it.key == selectedKey }) {
        Card {
            TextLine(p.t("首选的更新来源已被删除", "Preferred update source removed"), 18, p.danger, true)
            Hint(p.t("为避免自动切换来源，已暂停此应用的更新检查。请选择新来源，或解除锁定以恢复自动选择。",
                "Checks are paused to avoid switching sources without your approval. Choose a source or unlock automatic selection."))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(p.t("选择新来源", "Choose new source"), active = true) { choosing = true }
                Button(p.t("解除锁定", "Unlock")) { model.unlockSource(pkg, selectedKey) }
            }
        }
        if (!choosing) return
    }
    val repoApps = remember(prefs.apps, pkg) { prefs.apps.filter { it.packageName == pkg && it.versions.any(::fdroidCompatible) } }
    val repoKeys = remember(repoApps) { repoApps.map { fdroidSourceKey(it.repo.id, pkg) }.toSet() }
    val other = remember(sources, pkg, repoKeys) { sources.filter { it.updatePackage() == pkg && it.key !in repoKeys } }
    if (repoApps.isEmpty() && other.size <= 1 && (selectedKey == null || selectedKey == source.key)) return
    var confirm by remember(pkg) { mutableStateOf<Pair<String, String>?>(null) }
    Card {
        TextLine(p.t("更新来源", "Update source"), 20, bold = true)
        Hint(when {
            selectedKey == null -> p.t("未锁定来源。手动选择后，更新只跟随选中的来源。", "No source is pinned. Choose one to use it for updates.")
            sources.none { it.key == selectedKey } -> p.t("已选来源不在订阅中，不会自动改用其他来源。", "The selected source is unavailable. Updates won’t switch automatically.")
            selectedKey != source.key -> p.t("当前页面不是选中的更新来源。", "This page isn’t the selected update source.")
            else -> p.t("★ 已锁定此来源，不自动换源。", "★ Pinned to this source · no automatic switching")
        })
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            for (entry in repoApps) {
                val key = fdroidSourceKey(entry.repo.id, pkg)
                Button((if (selectedKey == key) "★ " else "") + entry.repo.name, Modifier.fillMaxWidth().semantics { selected = selectedKey == key }, tint = selectedKey == key) {
                    if (selectedKey == key && sources.any { it.key == key }) openSource(key)
                    else confirm = key to entry.repo.name
                }
            }
            for (row in other) {
                val name = preferredSourceLabel(row.key, prefs.repos) +
                    if (fdroidPackage(row.key) == null) " · " + row.key.address() else ""
                Button((if (selectedKey == row.key) "★ " else "") + name, Modifier.fillMaxWidth().semantics { selected = selectedKey == row.key }, tint = selectedKey == row.key) {
                    if (selectedKey == row.key) openSource(row.key)
                    else confirm = row.key to name
                }
            }
        }
    }
    confirm?.let { selection ->
        Dialog(onDismissRequest = { confirm = null }) {
            Card {
                TextLine(p.t("使用此更新来源？", "Use this update source?"), 21, bold = true)
                Hint(selection.second)
                Hint(p.t("不会卸载应用或清除旧订阅。签名不符时不会切换。", "This won’t uninstall the app or remove existing subscriptions. Different signing keys block switching."))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(p.t("取消", "Cancel")) { confirm = null }
                    Button(p.t("选定来源", "Choose source"), active = true) {
                        val key = selection.first
                        confirm = null
                        val repo = repoApps.firstOrNull { fdroidSourceKey(it.repo.id, pkg) == key }
                        if (repo != null) model.selectFdroid(repo, done = openSource)
                        else other.firstOrNull { it.key == key }?.let { row ->
                            model.selectProjectSource(row) { if (row.key != source.key) openSource(row.key) }
                        }
                    }
                }
            }
        }
    }
}
