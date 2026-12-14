package com.c2cwl.mycstore

import android.os.Build
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyRow
import java.time.ZoneId
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private data class DetailInstall(val loading: Boolean, val local: Identity? = null, val unavailable: Boolean = false)

@Composable
internal fun AppDetailContent(model: StoreModel, source: Source, openSource: (String) -> Unit, openDownloads: () -> Unit) {
    val p = colors.current
    val context = LocalContext.current
    val catalogue by model.fdState.collectAsStateWithLifecycle()
    val provider = preferredSourceLabel(source.key, catalogue.repos)
    val address = fdroidPackage(source.key) ?: source.key.address()
    val active = source.allowedUpdate(catalogue.selected)
    val release = remember(source.release) { source.latest() }
    val ignored = release != null && release.tag == source.ignored
    val epoch by model.epoch.collectAsStateWithLifecycle()
    val tasks by model.tasks.collectAsStateWithLifecycle(emptyList())
    val pending = remember(tasks, source.key, release?.tag) {
        tasks.any {
            it.source == source.key && (it.state in listOf("queued", "running", "retry", "paused") ||
                (it.state == "ready" && it.tag == release?.tag))
        }
    }
    val history by remember(source.key) { model.dao.history(source.key) }.collectAsStateWithLifecycle(emptyList())
    val packageName = source.updatePackage()
    val installation by produceState(DetailInstall(packageName != null), packageName, epoch, context) {
        value = DetailInstall(packageName != null)
        value = if (packageName == null) DetailInstall(false) else withContext(Dispatchers.IO) {
            runCatching { DetailInstall(false, installed(context, packageName)) }
                .getOrElse { DetailInstall(false, unavailable = true) }
        }
    }
    val local = installation.local
    val trusted = source.pkg.isNotEmpty() && source.signer.isNotEmpty()
    val wrongSigner = local != null && trusted && local.signer != source.signer
    val boundFile = release?.takeIf { trusted }?.let { current ->
        current.files.singleOrNull { variant(it.name, current.tag) == source.variant }
    }
    val checkedFile = remember(source.verifiedAsset) {
        source.verifiedAsset.takeIf(String::isNotBlank)?.let { runCatching { asset(JSONObject(it)) }.getOrNull() }
    }
    val candidateVerified = boundFile != null && source.verifiedTag == release.tag &&
        source.verifiedCode >= 0 && checkedFile == boundFile
    val signedCode = if (fdroidPackage(source.key) != null) release?.tag?.toLongOrNull() else null
    val comparableCode = signedCode ?: source.verifiedCode.takeIf { candidateVerified }
    val releaseStatus = when {
        release == null -> p.t("尚未获取版本", "No release fetched")
        ignored -> p.t("已忽略这个版本", "Release ignored")
        wrongSigner -> p.t("本机签名与绑定不符", "Installed signer mismatch")
        comparableCode == null || local == null -> p.t("以 APK 校验结果为准", "Verify the APK to compare versions")
        signedCode != null && signedCode > local.code -> p.t("可升级", "Upgrade available")
        comparableCode > local.code -> p.t("已确认有更新", "Verified update available")
        comparableCode == local.code -> p.t("与已安装版本一致", "Same as installed")
        else -> p.t("此版本低于已安装版本", "Older than installed")
    }
    val installLabel = when {
        installation.loading -> p.t("正在读取…", "Checking…")
        packageName == null -> p.t("尚未绑定包名", "Package not bound")
        local != null -> local.name.ifBlank { p.t("已安装", "Installed") }
        installation.unavailable || Build.VERSION.SDK_INT >= 30 -> p.t("安装状态未知（包可见性受限）", "Unknown (limited package visibility)")
        else -> p.t("未安装", "Not installed")
    }
    val versionState by model.versions.state.collectAsStateWithLifecycle()
    val list = versionState.takeIf { it.matches(source) }?.list
    val app = list?.app ?: catalogApps.current[source.key]
    val heroTitle = app?.name ?: source.displayName()
    val quick = release?.let { source.quickAsset(it, local) }
    val published = list?.entries?.firstOrNull {
        release != null && it.release.tag == release.tag && it.release.files == release.files
    }?.published
    val canStart = active && !ignored && !wrongSigner && !installation.loading &&
        !installation.unavailable && release != null && source.error.isEmpty() &&
        !source.knownDowngrade(release, local)
    var chooseFile by rememberSaveable(source.key, source.release) { mutableStateOf(false) }
    var removeConfirmation by rememberSaveable(source.key) { mutableStateOf(false) }
    var fileLimit by rememberSaveable(source.key, release?.tag) { mutableIntStateOf(8) }
    val visibleFiles = remember(release, source.pkg, source.variant, fileLimit) {
        release?.let { current ->
            val files = if (source.pkg.isEmpty()) current.files else current.files.sortedBy {
                if (variant(it.name, current.tag) == source.variant) 0 else 1
            }
            files.take(fileLimit)
        }.orEmpty()
    }
    var picked by rememberSaveable(source.key, source.release, source.variant) { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val shades = tileColors(packageName ?: heroTitle)
        Column(Modifier.fillMaxWidth().panel(28)
            .background(Brush.linearGradient(listOf(shades.first().copy(alpha = .21f), p.surface)))
            .padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                SourceIcon(source, 84, app)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.semantics { heading() }) { TextLine(heroTitle, 24, bold = true) }
                    app?.author?.let { TextLine(it, 14, p.tintInk, true) }
                    if (address != heroTitle) Hint(address)
                    ProjectPolicyChip(model, source.key)
                }
            }
            when {
                pending -> Button(p.t("查看下载与安装", "View downloads & install"), Modifier.fillMaxWidth(),
                    active = true, icon = 4, click = openDownloads)
                canStart && release != null && quick != null -> {
                    val action = when {
                        local == null -> p.t("下载安装", "Download & install")
                        comparableCode == local.code -> p.t("重新安装", "Reinstall")
                        comparableCode != null && comparableCode > local.code -> p.t("更新", "Update")
                        else -> p.t("下载并校验", "Download & verify")
                    }
                    Button(action, Modifier.fillMaxWidth().heightIn(min = 54.dp), active = true, icon = 4) {
                        model.queue(source, release, quick)
                        openDownloads()
                    }
                }
                canStart && release != null && release.files.size > 1 && !trusted ->
                    Button(p.t("选择安装包", "Choose APK"), Modifier.fillMaxWidth(), active = true, icon = 19) {
                        chooseFile = true
                    }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                item { QuickFact(14, p.t("来源", "Source"), provider) }
                if (release != null) item { QuickFact(19, p.t("版本", "Version"), release.versionName ?: release.tag) }
                if (quick != null && quick.size > 0) item {
                    QuickFact(4, p.t("大小", "Size"), Formatter.formatShortFileSize(context, quick.size))
                }
                if (published != null) item {
                    QuickFact(18, if (app == null) p.t("发布", "Published") else p.t("收录", "Added"),
                        formatReleaseTime(published, ZoneId.systemDefault(), true))
                }
            }
        }
        ScreenshotGallery(app?.artwork?.screenshots.orEmpty())
        Card {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Hint(p.t("本机版本", "Installed version"))
                    TextLine(installLabel, 21, bold = true)
                    if (local != null) Hint(p.t("版本号", "Version code") + " " + local.code)
                }
                if (release != null) Box(Modifier.size(36.dp).background(p.tint, RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
                    TextLine("→", 20, p.tintInk, true)
                }
                if (release != null) Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    Hint(p.t("来源最新", "Latest from source"))
                    TextLine(release.versionName ?: release.tag, 21, p.accent, true)
                    if (signedCode != null) Hint(p.t("版本号", "Version code") + " " + signedCode)
                    Chip(releaseStatus, when {
                        wrongSigner -> Tone.Bad
                        ignored || comparableCode == null || local == null -> Tone.Mute
                        comparableCode < local.code -> Tone.Warn
                        else -> Tone.Ok
                    })
                }
            }
            if (source.checked > 0 || source.error.isNotEmpty()) DetailDivider()
            if (source.checked > 0) Hint(p.t("上次检查", "Last checked") + " · " + date(source.checked))
            if (source.error.isNotEmpty()) TextLine(p.label(source.error), 14, p.danger)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            if (active) Button(p.t("检查更新", "Check for updates"), Modifier.weight(1.6f), active = true, icon = 11) {
                model.check(listOf(source))
            }
            Button(p.t("查看下载", "View downloads"), Modifier.weight(1f), tint = true, icon = 4, click = openDownloads)
        }
        DetailVersions(model, source, local, trusted, wrongSigner, active, openDownloads)
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.semantics { heading() }) { TextLine(p.t("安装包", "APK variants"), 17, bold = true) }
            Hint(p.t("选择适合此设备的单 APK", "Choose a standalone APK for this device"))
            when {
                release == null -> Hint(p.t("检查更新后，这里会显示该来源的安装包。", "Check for updates to load APKs from this source."))
                release.files.isEmpty() -> Hint(p.t("没有匹配设备的单 APK。", "No matching standalone APKs."))
                ignored -> Hint(p.t("这个版本已被忽略。取消忽略后可以下载。", "This release is ignored. Unignore it to download."))
                else -> {
                    for ((index, file) in visibleFiles.withIndex()) {
                        val matches = source.pkg.isEmpty() || variant(file.name, release.tag) == source.variant
                        val selected = matches && picked == index
                        val shape = RoundedCornerShape(22.dp)
                        Column(Modifier.fillMaxWidth().panel()
                            .then(if (selected) Modifier.border(2.dp, p.accent, shape) else Modifier)
                            .selectable(selected, enabled = matches, role = Role.RadioButton) { picked = index }
                            .padding(15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                val circle = RoundedCornerShape(11.dp)
                                Box(Modifier.size(22.dp).border(2.dp, if (selected) p.accent else p.hairline, circle)
                                    .background(if (selected) p.accent else p.surface, circle), contentAlignment = Alignment.Center) {
                                    if (selected) StoreIcon(5, p.btnInk, Modifier.size(16.dp))
                                }
                                TextLine(file.name, 15, bold = true)
                            }
                            val size = if (file.size > 0) Formatter.formatFileSize(context, file.size) + " · " else ""
                            Hint(size + if (file.digest != null) p.t("来源提供 SHA-256", "Source SHA-256 available")
                                else p.t("下载后本地校验", "Checked locally after download"))
                            if (!matches) TextLine(p.t("与已绑定的变体不匹配", "Does not match the bound variant"), 13, p.warn)
                            else if (selected && !pending && active) Button(p.t("下载此安装包", "Download this APK"), Modifier.fillMaxWidth(), active = true, icon = 4) {
                                model.queue(source, release, file)
                                openDownloads()
                            }
                        }
                    }
                    if (visibleFiles.size < release.files.size) Button(p.t("显示更多安装包", "Show more APKs"), Modifier.fillMaxWidth()) {
                        fileLimit += 8
                    }
                }
            }
            if (pending) Hint(p.t("已有任务。去下载页查看、继续或清理。", "A task already exists. Open Downloads to track, resume, or clear it."))
        }
        if (release != null && release.hasNotes(signedCode != null)) DetailSection(p.t("更新日志", "What’s new"),
            release.tag + if (release.preview) p.t(" · 预发布", " · Preview") else "") {
            DetailNotes(release)
        }
        DetailSection(p.t("签名与来源", "Trust & source"), null) {
            Chip(if (trusted) p.t("已绑定证书", "Certificate bound") else p.t("尚未绑定证书", "Certificate not bound"),
                if (wrongSigner) Tone.Bad else if (trusted) Tone.Ok else Tone.Mute)
            if (trusted) {
                DetailValue(p.t("绑定包名", "Bound package"), source.pkg)
                if (source.variant.isNotEmpty()) DetailValue(p.t("绑定变体", "Bound variant"), source.variant)
                SelectionContainer { Mono(p.t("签名证书 SHA-256", "Signing certificate SHA-256") + "\n" + source.signer) }
            } else Hint(p.t("首次下载校验后，需手动核对包名、变体和证书，再建立信任。",
                "After the first download is checked, confirm the package, variant, and certificate before trusting the source."))
            if (wrongSigner) TextLine(p.t("本机应用证书与已绑定证书不一致，安装时会阻止不匹配的更新。",
                "The installed certificate differs from the bound certificate. Mismatched updates are blocked."), 14, p.danger)
        }
        UpdateSourcePanel(model, source, openSource)
        if (history.isNotEmpty()) DetailSection(p.t("版本记录", "Release history"), null) {
            for ((index, rev) in history.withIndex()) {
                if (index > 0) DetailDivider()
                val checked = listOfNotNull(rev.pkg.takeIf(String::isNotBlank),
                    rev.code?.let { p.t("版本号", "Version code") + " " + it }).joinToString(" · ")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).background(p.accent, RoundedCornerShape(5.dp)))
                    Column(Modifier.weight(1f)) {
                        TextLine(rev.tag, 15, bold = true)
                        if (checked.isNotBlank()) Hint(checked)
                    }
                    Hint(date(rev.seen))
                }
            }
        }
        DetailSection(p.t("管理订阅", "Subscription"), null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (release != null) Button(if (ignored) p.t("取消忽略", "Unignore release") else p.t("忽略此版本", "Ignore this release")) {
                    model.ignore(source, if (ignored) "" else release.tag)
                }
                Button(p.t("移除订阅", "Remove subscription"), danger = true) { removeConfirmation = true }
            }
        }
    }
    if (chooseFile && canStart && !pending && !trusted && release != null) CatalogDialog({ chooseFile = false }) {
        item { TextLine(p.t("选择安装包", "Choose APK"), 20, bold = true) }
        items(release.files.size) { index ->
            val file = release.files[index]
            Button(file.name, Modifier.fillMaxWidth(), tint = true, icon = 4) {
                chooseFile = false
                model.queue(source, release, file)
                openDownloads()
            }
        }
        item { Button(p.t("取消", "Cancel"), Modifier.fillMaxWidth()) { chooseFile = false } }
    }
    if (removeConfirmation) Dialog(onDismissRequest = { removeConfirmation = false }) {
        Card {
            TextLine(p.t("移除这条订阅？", "Remove this subscription?"), 21, bold = true)
            Hint(p.t("此来源的下载任务、文件和信任记录也会清除。不会卸载已经安装的应用。",
                "This also clears downloads, files, and trust records for this source. The installed app will not be uninstalled."))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(p.t("保留订阅", "Keep subscription")) { removeConfirmation = false }
                Button(p.t("确认移除", "Remove"), danger = true) {
                    removeConfirmation = false
                    model.remove(source)
                }
            }
        }
    }
}

@Composable
private fun DetailSection(title: String, subtitle: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Box(Modifier.semantics { heading() }) { TextLine(title, 17, bold = true) }
            if (!subtitle.isNullOrBlank()) Hint(subtitle)
        }
        Card(content)
    }
}

@Composable
private fun DetailDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.current.hairline))
}

@Composable
private fun DetailValue(label: String, value: String, subline: String? = null, danger: Boolean = false) {
    val p = colors.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Hint(label)
        TextLine(value, 16, bold = true)
        if (!subline.isNullOrBlank()) TextLine(subline, 13, if (danger) p.danger else p.muted)
    }
}

@Composable
private fun DetailNotes(release: Release) {
    val p = colors.current
    var translated by remember(release, p.zh) { mutableStateOf("") }
    var busy by remember(release, p.zh) { mutableStateOf(false) }
    var failed by remember(release, p.zh) { mutableStateOf(false) }
    var expanded by rememberSaveable(release.tag, p.zh) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val notes = translated.ifEmpty { release.notes }
    val short = remember(notes) {
        val upperBound = notes.offsetByCodePoints(0, minOf(440, notes.codePointCount(0, notes.length)))
        val snippet = notes.substring(0, upperBound)
        val fiveLines = snippet.split('\n', limit = 6)
        if (fiveLines.size > 5) fiveLines.take(5).joinToString("\n").trimEnd() + "…"
        else if (upperBound < notes.length) snippet.trimEnd() + "…"
        else notes
    }
    SelectionContainer { TextLine(if (expanded) notes else short, 15) }
    if (failed) TextLine(p.t("翻译失败，请检查网络或模型。", "Translation failed. Check the network or the model."), 14, p.danger)
    if (busy) Hint(p.t("正在准备离线模型并翻译…", "Preparing model and translating…"))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (short != notes) Button(if (expanded) p.t("收起日志", "Show less") else p.t("展开日志", "Show more")) { expanded = !expanded }
        if (!busy) Button(if (translated.isEmpty()) p.t("英译中", "Chinese → English") else p.t("显示原文", "Original")) {
            if (translated.isNotEmpty()) translated = ""
            else scope.launch {
                busy = true
                failed = false
                try { translated = translate(release.notes, p.zh) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed = true }
                finally { busy = false }
            }
        }
    }
    if (translated.isEmpty() && !busy) Hint(p.t("首次翻译需下载离线模型。", "The first translation downloads the offline model."))
}

@Composable
private fun QuickFact(icon: Int, label: String, value: String) {
    val p = colors.current
    Column(Modifier.widthIn(min = 86.dp, max = 180.dp).background(p.surface2, RoundedCornerShape(16.dp))
        .padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            StoreIcon(icon, p.tintInk, Modifier.size(15.dp))
            Caption(label)
        }
        TextLine(value, 14, bold = true)
    }
}
