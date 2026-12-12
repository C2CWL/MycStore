package com.c2cwl.mycstore

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun SettingsPage(model: StoreModel, prefs: Preferences) {
    val p = colors.current
    val vault by model.vaultInfo.collectAsStateWithLifecycle()
    val pending by model.pending.collectAsStateWithLifecycle()
    val permission = rememberLauncherForActivityResult(RequestPermission()) {
        if (!it) model.message.value = p.t("通知未授权，仍可在首页查看", "Notifications denied · check Home")
    }
    val create = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri ->
        if (uri != null) model.transfer(true, uri)
    }
    val open = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) model.transfer(false, uri)
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Card {
            val system = p.t("跟随系统", "System")
            val mode = prefs[theme] ?: 0
            val lang = prefs[language] ?: 0
            Button(p.t("主题", "Theme") + " · " + listOf(system, p.t("浅色", "Light"), p.t("深色", "Dark"))[mode]) { model.setting(theme, (mode+1)%3) }
            Button(p.t("语言", "Language") + " · " + listOf(system, "简体中文", "English")[lang]) { model.setting(language, (lang+1)%3) }
            val auto = prefs[automatic] == true
            Button((if (auto) "✓ " else "") + p.t("每 12 小时检查", "Check every 12 hours"), active = auto) { model.setting(automatic, !auto) }
            if (Build.VERSION.SDK_INT >= 33) Button(p.t("允许通知", "Allow notifications")) { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
            val enabled = prefs[shizuku] == true
            Button((if (enabled) "✓ " else "") + p.t("显示 Shizuku 安装按钮", "Show Shizuku installer"), active = enabled) { model.setting(shizuku, !enabled) }
            Hint(p.t("仅点确认时直接安装，不会后台安装。", "Direct install only on explicit confirmation. No unattended installs."))
        }
        Card {
            var token by remember { mutableStateOf("") }
            TextLine("GitHub" + if (vault.first) " ✓" else "", bold = true)
            Hint(p.t("剩余额度", "Remaining") + " · ${prefs[quota] ?: "—"}" + (prefs[resetAt]?.takeIf { it > 0 }?.let { " → ${date(it)}" } ?: ""))
            Field(p.t("只读令牌 · 仅发给 api.github.com", "Read-only token · api.github.com only"), token, true) { token = it }
            if (token.isNotBlank()) Button(p.t("加密保存", "Encrypt & save")) { model.token(token.trim()); token = "" }
            if (vault.first) Button(p.t("清除令牌", "Clear token"), danger = true) { model.token("") }
        }
        Card {
            TextLine(p.t("备份与恢复", "Backup & restore"), bold = true)
            Hint(p.t("明文 JSON 包含私有仓库名称、源地址与忽略项，不含凭据和信任记录。恢复仅新增。", "Plain JSON includes private repo names, URLs and ignored tags. No credentials or trust. Restore adds only."))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(p.t("导出", "Export")) { create.launch("MycStore.json") }
                Button(p.t("导入", "Import")) { open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
            }
            var url by remember { mutableStateOf("") }
            var user by remember { mutableStateOf("") }
            var pass by remember { mutableStateOf("") }
            var confirm by remember(vault.second) { mutableStateOf(false) }
            Field(p.t("WebDAV · HTTPS 文件地址", "WebDAV · HTTPS file URL"), url) { url = it }
            Field(p.t("用户名", "Username"), user) { user = it }
            Field(p.t("应用密码", "App password"), pass, true) { pass = it }
            if (url.isNotBlank()) Button(p.t("加密保存 WebDAV", "Encrypt & save WebDAV")) {
                model.server(url.trim(), user, pass); url = ""; user = ""; pass = ""
            }
            if (vault.second.isNotEmpty()) {
                Hint(vault.second)
                Button(if (confirm) p.t("确认上传并覆盖远端文件", "Confirm upload & replace remote file") else p.t("上传备份", "Upload backup"), danger = confirm) {
                    if (confirm) model.transfer(true)
                    confirm = !confirm
                }
                Button(p.t("从 WebDAV 恢复", "Restore from WebDAV")) { model.transfer(false) }
                Button(p.t("清除 WebDAV", "Clear WebDAV"), danger = true) { model.server("", "", "") }
            }
            pending?.let { rows ->
                Hint(rows.joinToString("\n") { it.key })
                Button(p.t("确认合并，启用定时检查后会访问这些来源", "Merge · periodic checks will contact these sources")) { model.merge(rows) }
                Button(p.t("取消", "Cancel")) { model.pending.value = null }
            }
        }
        Hint("MycStore · ${BuildConfig.VERSION_NAME} · AGPL-3.0-only")
    }
}
