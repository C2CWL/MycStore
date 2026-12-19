package com.c2cwl.mycstore

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.os.Build
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle

@Composable
fun SettingsPage(model: StoreModel, prefs: Preferences) {
    val p = colors.current
    val vault by model.vaultInfo.collectAsStateWithLifecycle()
    val pending by model.pending.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val dismissed by model.notificationDismissed.collectAsStateWithLifecycle()
    fun needsPermission() = Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    fun allowed() = !needsPermission() &&
        context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
    var notifications by remember { mutableStateOf(allowed()) }
    LifecycleResumeEffect(context) {
        notifications = allowed()
        onPauseOrDispose { }
    }
    val permission = rememberLauncherForActivityResult(RequestPermission()) {
        notifications = allowed()
        if (!it) model.message.value = p.t("通知未授权，仍可在下载页查看", "Notifications denied · check Downloads")
    }
    val create = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri ->
        if (uri != null) model.transfer(true, uri)
    }
    val open = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) model.transfer(false, uri)
    }

    Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
        SettingsGroup(p.t("外观", "Appearance")) {
            val system = p.t("跟随系统", "System")
            SettingChoice(
                3, p.t("主题", "Theme"),
                listOf(system, p.t("浅色", "Light"), p.t("深色", "Dark")),
                prefs[theme] ?: 0
            ) { model.setting(theme, it) }
            SettingsDivider()
            SettingChoice(
                14, p.t("语言", "Language"),
                listOf(system, "简体中文", "English"),
                prefs[language] ?: 0
            ) { model.setting(language, it) }
        }

        SettingsGroup(p.t("更新与安装", "Updates & installation")) {
            SettingsToggle(
                p.t("自动检查更新", "Check for updates automatically"),
                p.t("按设定间隔联网检查订阅。", "Check subscriptions online at the selected interval."),
                automaticEnabled(prefs)
            ) { model.setting(automatic, it) }
            SettingsToggle(
                p.t("进入时自动同步", "Sync on open"),
                p.t("打开或回到 MycStore 时检查订阅更新，刚查过就跳过。关闭后仍可手动刷新，不影响定时检查。",
                    "Check subscriptions when you open or return to MycStore unless a check just ran. Turning this off leaves manual and scheduled checks available."),
                refreshOnOpenEnabled(prefs)
            ) { model.setting(refreshOnOpen, it) }
            PrereleaseSettings(model, prefs)
            SettingsDivider()
            SettingChoice(11, p.t("检查间隔", "Check interval"),
                intervalHours.map { p.t("$it 小时", "$it h") },
                intervalHours.indexOf(intervalHours(prefs[checkInterval]))) {
                model.setting(checkInterval, intervalHours[it])
            }
            SettingsContent {
                if (automaticEnabled(prefs) && !notifications && !dismissed) {
                    Column(Modifier.fillMaxWidth().panel(18, p.tint).padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextLine(p.t("还不能发送更新提醒", "Update alerts are blocked"), 16, p.tintInk, true)
                        Hint(p.t("自动检查已开启，但系统没有允许 MycStore 发送通知。允许后，发现新版本时会在通知栏提醒你。",
                            "Automatic checks are on. Allow MycStore to send notifications to hear about new releases."))
                        SettingsActions {
                            Button(p.t("暂不", "Not now")) { model.notificationDismissed.value = true }
                            Button(p.t("允许通知", "Allow notifications"), active = true) {
                                if (needsPermission() && model.notificationRequested.compareAndSet(false, true)) {
                                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    runCatching { context.startActivity(intent) }.onFailure { model.message.value = "service" }
                                }
                            }
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                SettingsDivider()
                SettingsContent {
                    SettingTitle(12, p.t("下载通知", "Download notifications"))
                    Hint(p.t("在通知栏查看下载进度，也可以回到下载页查看。", "See progress in notifications or return to Downloads."))
                    Button(p.t("允许通知", "Allow notifications"), tint = true) {
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
            SettingsDivider()
            val owner = LocalLifecycleOwner.current
            val status by produceState(ShizukuStatus.Offline, owner) {
                owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    while (true) {
                        value = shizukuStatus()
                        kotlinx.coroutines.delay(2000)
                    }
                }
            }
            SettingChoice(13, p.t("安装方式", "Installer"),
                listOf(p.t("自动 · 优先 Shizuku", "Auto · prefer Shizuku"), p.t("系统安装器", "System only")),
                if (prefs[installer] == "system") 1 else 0
            ) { model.setting(installer, if (it == 0) "auto" else "system") }
            SettingsContent {
                Chip("Shizuku · " + when (status) {
                    ShizukuStatus.Authorized -> p.t("运行并已授权", "Running and authorized")
                    ShizukuStatus.Unauthorized -> p.t("运行但未授权", "Running without permission")
                    ShizukuStatus.Offline -> p.t("未运行", "Offline")
                }, if (status == ShizukuStatus.Authorized) Tone.Ok else Tone.Mute)
                Hint(p.t("只有你点按确认后才安装，不会后台安装。", "Installation requires your tap. No unattended installs."))
                if (status == ShizukuStatus.Unauthorized) Button(p.t("授权 Shizuku", "Authorize Shizuku"), tint = true) {
                    runCatching { rikka.shizuku.Shizuku.requestPermission(410) }
                        .onFailure { model.message.value = "service" }
                }
            }
        }

        SettingsGroup(p.t("下载", "Downloads")) {
            SettingsContent {
                SettingTitle(13, p.t("每个文件的连接数", "Connections per file"))
                val limits = listOf(0, 1, 2, 4, 8)
                Segments(listOf(p.t("自动", "Auto"), "1", "2", "4", "8"),
                    limits.indexOf(prefs[fileConnections] ?: 0).coerceAtLeast(0)) {
                    model.setting(fileConnections, limits[it])
                }
                Hint(p.t("按文件大小自动分段，所选数字为上限。", "File size determines the number of segments, up to the selected limit."))
            }
            SettingsDivider()
            SettingsContent {
                SettingTitle(16, p.t("同时下载", "Simultaneous downloads"))
                Segments(listOf("1", "2", "3", "4"), (prefs[simultaneousDownloads] ?: 2).coerceIn(1, 4) - 1) {
                    model.setting(simultaneousDownloads, it + 1)
                }
                Hint(p.t("新任务生效，所有下载共用最多 12 条连接。", "Applies to new downloads. All downloads share up to 12 connections."))
            }
        }

        SettingsGroup(p.t("来源凭据", "Source credentials")) {
            GitHubSettings(model, prefs, vault.first)
            SettingsDivider()
            WebDavSettings(model, vault.second)
        }
        SettingsGroup(p.t("备份与恢复", "Backup & restore")) {
            SettingsContent {
                SettingTitle(4, p.t("本地文件", "Local file"))
                TextLine(p.t("导出的文件未加密", "Exported files are unencrypted"), 13, p.danger, true)
                Hint(p.t(
                    "明文 JSON 包含私有仓库名称、来源地址和忽略项，不含凭据和信任记录。恢复只新增来源。",
                    "Plain JSON includes private repository names, source addresses and ignored tags, but no credentials or trust records. Restore only adds sources."
                ))
                SettingsActions {
                    Button(p.t("导出文件", "Export file")) { create.launch("MycStore.json") }
                    Button(p.t("导入文件", "Import file")) { open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                }
            }
            pending?.let { rows ->
                SettingsDivider()
                SettingsContent {
                    TextLine(p.t("核对恢复内容", "Review sources to restore"), bold = true)
                    Hint(p.t("${rows.size} 个来源待确认。启用自动检查后，MycStore 会访问这些来源。",
                        "Review ${rows.size} sources. If automatic checks are enabled, MycStore will contact them."))
                    if (rows.isNotEmpty()) SelectionContainer {
                        Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(14.dp))
                            .background(p.paper).verticalScroll(rememberScrollState()).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (source in rows) Hint(source.key)
                        }
                    }
                    SettingsActions {
                        Button(p.t("确认合并", "Confirm merge"), active = true) { model.merge(rows) }
                        Button(p.t("取消", "Cancel")) { model.pending.value = null }
                    }
                }
            }
        }

        SettingsGroup(p.t("关于", "About")) {
            SettingsContent {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Tile("MycStore", 40, logo = true)
                    Column {
                        TextLine("MycStore", bold = true)
                        Hint("${BuildConfig.VERSION_NAME} · AGPL-3.0-only")
                    }
                }
            }
        }
    }
}

@Composable
private fun GitHubSettings(model: StoreModel, prefs: Preferences, configured: Boolean) {
    val p = colors.current
    var editing by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var token by remember { mutableStateOf("") }
    var clearing by remember(configured) { mutableStateOf(false) }
    SettingsContent {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            SettingTitle(15, "GitHub")
            Chip(if (configured) p.t("已加密保存", "Encrypted") else p.t("未配置", "Not configured"),
                if (configured) Tone.Ok else Tone.Mute)
        }
        Hint(p.t("令牌可以不勾选任何权限，只用来提高 GitHub 的请求限额（未登录每小时 60 次）。只有订阅私有仓库时才需要仅限目标仓库的 Contents 只读权限。令牌只发给 api.github.com，用 Android Keystore 加密保存。",
            "A token needs no permissions to raise the GitHub request limit (60 per hour when signed out). For private repositories, grant read-only Contents access only to the target repositories. Tokens are sent only to api.github.com and encrypted with Android Keystore."))
        Hint(p.t("剩余额度", "Remaining requests") + " · ${prefs[quota] ?: "—"}" +
            (prefs[resetAt]?.takeIf { it > 0 }?.let { " · ${p.t("重置", "Resets")} ${date(it)}" } ?: ""))
        if (editing) {
            Button(p.t("去 GitHub 生成令牌", "Generate a token on GitHub"), tint = true) {
                val url = android.net.Uri.parse("https://github.com/settings/personal-access-tokens/new")
                try {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, url))
                } catch (_: android.content.ActivityNotFoundException) {
                    model.message.value = p.t("未找到浏览器", "No browser available")
                }
            }
            Field(p.t("只读令牌 · 仅发给 api.github.com", "Read-only token · api.github.com only"), token, true) { token = it }
            SettingsActions {
                if (token.isNotBlank()) Button(p.t("加密保存", "Encrypt & save"), active = true) {
                    model.token(token.trim())
                    token = ""
                }
                Button(p.t("收起", "Close")) { token = ""; editing = false }
            }
        } else {
            SettingsActions {
                Button(if (configured) p.t("更换令牌", "Replace token") else p.t("添加令牌", "Add token")) {
                    clearing = false
                    editing = true
                }
                if (configured) Button(if (clearing) p.t("确认清除", "Confirm clear") else p.t("清除令牌", "Clear token"), danger = clearing) {
                    if (clearing) model.token("")
                    clearing = !clearing
                }
                if (clearing) Button(p.t("保留令牌", "Keep token")) { clearing = false }
            }
        }
    }
}

@Composable
private fun WebDavSettings(model: StoreModel, endpoint: String) {
    val p = colors.current
    var editing by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var confirmUpload by remember(endpoint) { mutableStateOf(false) }
    var confirmClear by remember(endpoint) { mutableStateOf(false) }
    val configured = endpoint.isNotEmpty()
    SettingsContent {
        SettingTitle(1, "WebDAV")
        Hint(if (configured) p.t("已保存地址", "Saved address") else p.t("未配置远程备份", "Remote backup not configured"))
        if (configured) SelectionContainer { Hint(endpoint) }
        if (editing) {
            Field(p.t("HTTPS 文件地址", "HTTPS file URL"), url) { url = it }
            Field(p.t("用户名", "Username"), user) { user = it }
            Field(p.t("应用密码", "App password"), pass, true) { pass = it }
            SettingsActions {
                if (url.isNotBlank()) Button(p.t("加密保存", "Encrypt & save"), active = true) {
                    model.server(url.trim(), user, pass)
                    url = ""; user = ""; pass = ""
                }
                Button(p.t("收起", "Close")) { url = ""; user = ""; pass = ""; editing = false }
            }
        } else {
            SettingsActions {
                Button(if (configured) p.t("编辑连接", "Edit connection") else p.t("添加连接", "Add connection")) {
                    confirmUpload = false
                    confirmClear = false
                    editing = true
                }
                if (configured && !confirmUpload && !confirmClear) {
                    Button(p.t("上传备份", "Upload backup")) { confirmUpload = true }
                    Button(p.t("恢复备份", "Restore backup")) { model.transfer(false) }
                    Button(p.t("清除连接", "Clear connection")) { confirmClear = true }
                }
            }
            if (confirmUpload) {
                TextLine(p.t("上传明文备份会覆盖远端文件。", "Uploading the plain backup replaces the remote file."), 14, p.danger)
                SettingsActions {
                    Button(p.t("确认上传并覆盖", "Confirm upload & replace"), danger = true) {
                        model.transfer(true)
                        confirmUpload = false
                    }
                    Button(p.t("取消", "Cancel")) { confirmUpload = false }
                }
            }
            if (confirmClear) {
                Hint(p.t("只清除本机保存的连接，不删除远端文件。", "This clears the saved connection on this device, not the remote file."))
                SettingsActions {
                    Button(p.t("确认清除连接", "Confirm clear connection"), danger = true) {
                        model.server("", "", "")
                        confirmClear = false
                    }
                    Button(p.t("取消", "Cancel")) { confirmClear = false }
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    val p = colors.current
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        BasicText(title, Modifier.padding(start = 4.dp).semantics { heading() },
            style = TextStyle(color = p.tintInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold))
        Column(Modifier.fillMaxWidth().panel(23), content = content)
    }
}

@Composable
private fun SettingsContent(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp), content = content)
}

@Composable
private fun SettingsDivider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(colors.current.hairline))
}

@Composable
private fun SettingsActions(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
private fun SettingTitle(icon: Int, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        IconBlock(icon)
        TextLine(title, 15, bold = true)
    }
}

@Composable
private fun SettingChoice(icon: Int, title: String, choices: List<String>, value: Int, onChange: (Int) -> Unit) {
    SettingsContent {
        SettingTitle(icon, title)
        Segments(choices, value.takeIf { it in choices.indices } ?: 0, onChange)
    }
}

@Composable
internal fun SettingsToggle(title: String, description: String, enabled: Boolean, change: (Boolean) -> Unit) {
    val p = colors.current
    val position by animateFloatAsState(if (enabled) 1f else 0f, tween(170), label = "setting knob")
    val fill by animateColorAsState(if (enabled) p.accent else p.track, tween(170), label = "setting switch")
    Row(
        Modifier.fillMaxWidth().toggleable(enabled, role = Role.Switch, onValueChange = change)
            .heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        IconBlock(11)
        Column(Modifier.weight(1f)) {
            TextLine(title, bold = true)
            Hint(description)
        }
        Canvas(Modifier.size(48.dp, 28.dp).background(fill, RoundedCornerShape(14.dp))) {
            val radius = 10.dp.toPx()
            val margin = 4.dp.toPx()
            val start = margin + radius
            val center = Offset(start + (size.width - 2 * start) * position.coerceIn(0f, 1f), size.height / 2)
            drawCircle(Color.White, radius = radius, center = center)
        }
    }
}
