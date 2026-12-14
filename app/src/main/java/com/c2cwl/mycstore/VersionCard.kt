package com.c2cwl.mycstore

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId

@Composable
internal fun DetailVersions(
    model: StoreModel, source: Source, local: Identity?, trusted: Boolean, wrongSigner: Boolean,
    active: Boolean, openDownloads: () -> Unit
) {
    val p = colors.current
    val prefs by model.prefs.collectAsStateWithLifecycle(emptyPreferences())
    val state by model.versions.state.collectAsStateWithLifecycle()
    val policy = prefs.policy(source.key)
    val cached = state.takeIf { it.matches(source) }
    val list = cached?.list
    val app = list?.app
    val canChoose = when (source.key.substringBefore('|')) {
        "JSON" -> false
        "F-Droid", FDROID_REPO_KIND -> app?.versions?.any { it.releaseChannels != null } == true
        else -> true
    }
    LaunchedEffect(source.key, source.checked, source.signer, source.boundVariant()) {
        model.loadVersions(source)
    }
    val entries = remember(list, policy, source.boundVariant()) {
        list?.entries.orEmpty().filter { policy.visible(it.release.preview) && it.fileFor(source) != null }
    }
    val recommended = remember(list, policy, local, source, wrongSigner) {
        if (wrongSigner) null else list?.recommended(policy, local, source)?.takeUnless { it.release.tag == source.ignored }
    }
    var sheet by rememberSaveable(source.key) { mutableStateOf(false) }
    var viewer by rememberSaveable(source.key) { mutableStateOf(false) }
    var limit by rememberSaveable(source.key, policy) { mutableIntStateOf(5) }
    val name = source.displayName()
    val notes = remember(list, policy, source.key, source.release) {
        val signed = fdroidPackage(source.key) != null
        list?.entries.orEmpty().filter { policy.visible(it.release.preview) && it.release.hasNotes(signed) }.ifEmpty {
            listOfNotNull(source.latest()?.takeIf { policy.visible(it.preview) && it.hasNotes(signed) }?.let {
                VersionEntry(it, code = if (signed) it.tag.toLongOrNull() else null)
            })
        }
    }
    DetailInfo(model, source, app ?: catalogApps.current[source.key], trusted, wrongSigner, local != null,
        if (notes.isNotEmpty()) ({ viewer = true }) else null)
    Column(Modifier.fillMaxWidth().panel().clip(RoundedCornerShape(22.dp))) {
        Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(p.accent, p.accent2)))
            .padding(horizontal = 14.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextLine(p.t("版本", "Versions"), 17, p.btnInk, true)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                Box(Modifier.then(if (canChoose) Modifier.press({ sheet = true }) else Modifier)
                    .heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.background(p.btnInk.copy(alpha = .15f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp)) {
                        val title = when {
                            canChoose -> p.t("预发布版本：", "Prereleases · ") + p.policyName(policy) + " ⌄"
                            app == null && fdroidPackage(source.key) != null -> p.t("签名目录", "Signed catalogue")
                            else -> p.t("仓库不区分预发布", "No prerelease channels")
                        }
                        TextLine(title, 13, p.btnInk, true)
                    }
                }
            }
        }
        when {
            cached?.error != null -> Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextLine(p.t("无法获取版本列表 · ", "Couldn't load versions · ") + p.label(cached.error), 14, p.danger)
                Button(p.t("重试", "Retry")) { model.loadVersions(source, retry = true) }
            }
            list == null -> Box(Modifier.padding(16.dp)) { Hint(p.t("正在获取版本…", "Loading versions…")) }
            entries.isEmpty() -> Box(Modifier.padding(16.dp)) {
                Hint(p.t("当前策略下没有匹配的单 APK。", "No matching standalone APKs under this policy."))
            }
            else -> {
                for ((index, entry) in entries.take(limit).withIndex()) {
                    if (index > 0) Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(p.hairline))
                    val file = entry.fileFor(source) ?: continue
                    VersionRow(entry, file, entry == recommended, entry.installedOn(local),
                        active, entry.release.tag == source.ignored) {
                        model.queue(source, entry.release, file, listed = true)
                        openDownloads()
                    }
                }
                val count = entries.size - limit
                if (count > 0) Box(Modifier.fillMaxWidth().press({ limit += 10 }).heightIn(min = 48.dp),
                    contentAlignment = Alignment.Center) {
                    TextLine(p.t("显示更多（还有 $count 个）⌄", "Show more ($count left) ⌄"), 14, p.accent, true)
                }
            }
        }
    }
    if (sheet && canChoose) PrereleaseSheet(name, policy, { sheet = false }) {
        model.setPolicy(source.key, it)
        sheet = false
    }
    if (viewer && notes.isNotEmpty()) {
        ChangelogViewer(name, notes, local, prefs[autoTranslateNotes] == true) { viewer = false }
    }
}

// toRelease includes the catalogue version name even when whatsNew is absent.
internal fun Release.hasNotes(signed: Boolean) = notes.isNotBlank() && (!signed || notes != (versionName ?: tag))

internal fun releaseTime(entry: VersionEntry) = entry.published?.let {
    formatReleaseTime(it, ZoneId.systemDefault(), dateOnly = entry.code != null)
}

@Composable
internal fun VersionHeading(entry: VersionEntry, recommended: Boolean, installed: Boolean) {
    val p = colors.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(3.dp),
        itemVerticalAlignment = Alignment.CenterVertically) {
        TextLine(entry.name, 17, bold = true)
        if (entry.release.preview) Chip(p.t("预发布", "Prerelease"), Tone.Warn)
        if (recommended) Box(Modifier.background(p.accent, RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) {
            TextLine(p.t("建议", "Suggested"), 12, p.btnInk, true)
        }
        if (installed) Chip(p.t("已安装", "Installed"), Tone.Ok)
    }
}

@Composable
private fun VersionRow(entry: VersionEntry, file: Asset, recommended: Boolean, installed: Boolean,
                       active: Boolean, ignored: Boolean, install: () -> Unit) {
    val p = colors.current
    val context = LocalContext.current
    val highlight = if (!recommended) Modifier else Modifier
        .background(Brush.horizontalGradient(listOf(p.tint, p.surface)))
        .drawBehind { drawRect(p.accent, size = Size(4.dp.toPx(), size.height)) }
    Row(Modifier.fillMaxWidth().then(highlight).padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            VersionHeading(entry, recommended, installed)
            BasicText(file.name, style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp,
                fontFamily = FontFamily.Monospace, color = p.muted))
            fun android(api: Int) = androidVersion(api).let { if (it.startsWith("API ")) it else "Android $it" }
            val sdk = listOfNotNull(
                entry.targetSdk?.let { p.t("目标：", "Target ") + android(it) },
                entry.minSdk?.let { p.t("最低：", "Min ") + android(it) }
            )
            if (sdk.isNotEmpty()) TextLine(sdk.joinToString(" | "), 12, p.muted)
        }
        Column(Modifier.widthIn(max = 125.dp), horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            releaseTime(entry)?.let { TextLine(it, 11, p.muted) }
            if (file.size > 0) TextLine(Formatter.formatShortFileSize(context, file.size), 13, bold = true)
            when {
                ignored -> Hint(p.label("ignored"))
                !active -> Hint(p.t("未选定此来源", "Inactive source"))
                else -> Button(when {
                    installed -> p.t("重新安装", "Reinstall")
                    entry.release.preview && !recommended -> p.t("手动安装", "Install manually")
                    else -> p.t("安装", "Install")
                }, tint = !installed, icon = if (installed) null else 4, click = install)
            }
        }
    }
}
