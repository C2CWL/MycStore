package com.c2cwl.mycstore

import android.os.Build
import android.text.format.Formatter
import androidx.compose.foundation.background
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
import java.net.URI
import java.util.Locale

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
    val installation by produceState(DetailInstall(source.pkg.isNotEmpty()), source.pkg, epoch, context) {
        value = DetailInstall(source.pkg.isNotEmpty())
        value = if (source.pkg.isEmpty()) DetailInstall(false) else withContext(Dispatchers.IO) {
            runCatching { DetailInstall(false, installed(context, source.pkg)) }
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
    val releaseStatus = when {
        release == null -> p.t("尚未获取版本", "No release fetched")
        ignored -> p.t("已忽略这个版本", "Release ignored")
        wrongSigner -> p.t("本机签名与绑定不符", "Installed signer mismatch")
        !candidateVerified || local == null -> p.t("以 APK 校验结果为准", "Verify the APK to compare versions")
        source.verifiedCode > local.code -> p.t("已确认有更新", "Verified update available")
        source.verifiedCode == local.code -> p.t("与已安装版本一致", "Same as installed")
        else -> p.t("此版本低于已安装版本", "Older than installed")
    }
    val installLabel = when {
        installation.loading -> p.t("正在读取…", "Checking…")
        source.pkg.isEmpty() -> p.t("尚未绑定包名", "Package not bound")
        local != null -> local.name.ifBlank { p.t("已安装", "Installed") }
        installation.unavailable || Build.VERSION.SDK_INT >= 30 -> p.t("无法确认", "Unknown")
        else -> p.t("未安装", "Not installed")
    }
    val heroTitle = remember(source.key) {
        if (provider == "JSON") runCatching { URI(address).host }.getOrNull()?.ifBlank { provider } ?: provider
        else address.trimEnd('/').substringAfterLast('/').ifBlank { address }
    }
    val initials = remember(heroTitle) {
        heroTitle.filter { it.isLetterOrDigit() }.take(2).uppercase(Locale.ROOT).ifEmpty { "APK" }
    }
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
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(17.dp)) {
        Card {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                Box(Modifier.size(58.dp).background(p.accent.copy(alpha = .15f), RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center) { TextLine(initials, 23, p.accent, bold = true) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Box(Modifier.semantics { heading() }) { TextLine(heroTitle, 26, bold = true) }
                    Hint(address)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StoreStatus(provider, danger = false)
                if (provider == "GitHub" || provider == "Codeberg") StoreStatus(
                    if (source.key.contains("|1|")) p.t("含预发布", "Includes previews") else p.t("正式渠道", "Stable channel"),
                    danger = false
                )
            }
            DetailDivider()
            DetailValue(p.t("本机版本", "Installed version"), installLabel,
                local?.let { p.t("版本号", "Version code") + " " + it.code })
            DetailValue(p.t("来源最新", "Latest from source"), release?.tag ?: "—", releaseStatus, danger = wrongSigner)
            if (source.checked > 0) Hint(p.t("上次检查", "Last checked") + " · " + date(source.checked))
            if (source.error.isNotEmpty()) TextLine(p.label(source.error), 14, p.danger)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (active) Button(p.t("检查更新", "Check for updates"), active = true) { model.check(listOf(source)) }
                if (pending) Button(p.t("查看下载", "View downloads"), click = openDownloads)
            }
        }
        UpdateSourcePanel(model, source, openSource)
        DetailSection(p.t("安装包", "APK variants"), p.t("选择适合此设备的单 APK", "Choose a standalone APK for this device")) {
            when {
                release == null -> Hint(p.t("检查更新后，这里会显示该来源的安装包。", "Check for updates to load APKs from this source."))
                release.files.isEmpty() -> Hint(p.t("没有匹配设备的单 APK。", "No matching standalone APKs."))
                ignored -> Hint(p.t("这个版本已被忽略。取消忽略后可以下载。", "This release is ignored. Unignore it to download."))
                else -> {
                    for ((index, file) in visibleFiles.withIndex()) {
                        if (index > 0) DetailDivider()
                        val matches = source.pkg.isEmpty() || variant(file.name, release.tag) == source.variant
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            TextLine(file.name, 15, bold = true)
                            val size = if (file.size > 0) Formatter.formatFileSize(context, file.size) else p.t("大小待获取", "Size not reported")
                            Hint(size + " · " + if (file.digest != null) p.t("来源提供 SHA-256", "Source SHA-256 available")
                                else p.t("下载后本地校验", "Checked locally after download"))
                            if (!matches) Hint(p.t("与已绑定的变体不匹配", "Does not match the bound variant"))
                            else if (!pending && active) Button(p.t("下载此安装包", "Download this APK"), active = true) {
                                model.queue(source, release, file)
                                openDownloads()
                            }
                        }
                    }
                    if (visibleFiles.size < release.files.size) Button(p.t("显示更多安装包", "Show more APKs")) {
                        fileLimit += 8
                    }
                }
            }
            if (pending) Hint(p.t("已有任务。去下载页查看、继续或清理。", "A task already exists. Open Downloads to track, resume, or clear it."))
        }
        if (release != null) DetailSection(p.t("更新日志", "What’s new"),
            release.tag + if (release.preview) p.t(" · 预发布", " · Preview") else "") {
            if (release.notes.isBlank()) Hint(p.t("该来源没有提供更新日志。", "No release notes were provided."))
            else DetailNotes(release)
        }
        DetailSection(p.t("签名与来源", "Trust & source"), null) {
            StoreStatus(if (trusted) p.t("已绑定证书", "Certificate bound") else p.t("尚未绑定证书", "Certificate not bound"), wrongSigner)
            if (trusted) {
                DetailValue(p.t("绑定包名", "Bound package"), source.pkg)
                if (source.variant.isNotEmpty()) DetailValue(p.t("绑定变体", "Bound variant"), source.variant)
                SelectionContainer { Hint(p.t("签名证书 SHA-256", "Signing certificate SHA-256") + "\n" + source.signer) }
            } else Hint(p.t("首次下载校验后，需手动核对包名、变体和证书，再建立信任。",
                "After the first download is checked, confirm the package, variant, and certificate before trusting the source."))
            if (wrongSigner) TextLine(p.t("本机应用证书与已绑定证书不一致，安装时会阻止不匹配的更新。",
                "The installed certificate differs from the bound certificate. Mismatched updates are blocked."), 14, p.danger)
        }
        if (history.isNotEmpty()) DetailSection(p.t("版本记录", "Release history"), null) {
            for ((index, rev) in history.withIndex()) {
                if (index > 0) DetailDivider()
                val checked = listOfNotNull(rev.pkg.takeIf(String::isNotBlank),
                    rev.code?.let { p.t("版本号", "Version code") + " " + it }).joinToString(" · ")
                DetailValue(rev.tag, date(rev.seen), checked.takeIf(String::isNotBlank))
            }
        }
        DetailSection(p.t("管理订阅", "Subscription"), null) {
            if (release != null) Button(if (ignored) p.t("取消忽略", "Unignore release") else p.t("忽略此版本", "Ignore this release")) {
                model.ignore(source, if (ignored) "" else release.tag)
            }
            Button(p.t("移除订阅", "Remove subscription"), danger = true) { removeConfirmation = true }
        }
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
            Box(Modifier.semantics { heading() }) { TextLine(title, 20, bold = true) }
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
