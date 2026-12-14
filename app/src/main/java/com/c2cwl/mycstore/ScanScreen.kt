package com.c2cwl.mycstore

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun ScanScreen(model: StoreModel, catalog: FdroidUiState, close: () -> Unit) {
    val p = colors.current
    val context = LocalContext.current.applicationContext
    var includeSystem by rememberSaveable { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().background(p.paper).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(48.dp).press(close).panel(16)
                .semantics { contentDescription = p.t("返回", "Back") }, contentAlignment = Alignment.Center) {
                StoreIcon(10, p.ink, Modifier.size(22.dp))
            }
            Box(Modifier.semantics { heading() }) { TextLine(p.t("扫描本机应用", "Scan installed apps"), 20, bold = true) }
        }
        key(includeSystem, revision) {
            var result by remember { mutableStateOf<ScanResult?>(null) }
            var error by remember { mutableStateOf("") }
            LaunchedEffect(Unit) {
                try { result = scanInstalled(context, includeSystem) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.reason() }
            }
            val scan = result
            if (scan == null) Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (error.isEmpty()) {
                    Hint(p.t("正在离线核对包名和签名…", "Checking packages and signers offline…"))
                    Button(p.t("取消", "Cancel"), click = close)
                } else {
                    TextLine(p.label(error), color = p.danger)
                    Button(p.t("重试", "Retry")) { revision++ }
                }
            } else ScanResults(model, scan, includeSystem, { includeSystem = it }, { managing = true }, { revision++ })
        }
    }
    if (managing) RepositoryDialog(catalog, model::syncFdroid,
        { model.addFdroidRepo(it.name, it.url, it.fingerprint) }, model::removeFdroidRepo,
        { managing = false; revision++ })
}

@Composable
private fun ScanResults(
    model: StoreModel, scan: ScanResult, includeSystem: Boolean, toggleSystem: (Boolean) -> Unit,
    manage: () -> Unit, rescan: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val p = colors.current
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf(scan.rows) }
    val groups = remember(rows) { rows.groupBy { it.group } }
    val signed = groups[ScanGroup.Signed].orEmpty()
    val missing = groups[ScanGroup.Missing].orEmpty()
    val reviewCount = rows.size - signed.size - missing.size
    val searched = remember { mutableStateMapOf<String, Boolean>() }
    val next = nextGithubBatch(missing, searched.keys)
    val checked = remember { mutableStateMapOf<String, Boolean>().apply {
        signed.forEach { put(it.local.pkg, true) }
    } }
    val outcomes = remember { mutableStateMapOf<String, String>() }
    val selection = rows.filter { checked[it.local.pkg] == true && it.key?.let { key -> outcomes[key] } != "" }
        .distinctBy { it.key }
    var confirm by remember { mutableStateOf<List<ScanRow>?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var feedback by remember { mutableStateOf("") }
    val busy = job != null

    fun search() {
        if (job != null || next.isEmpty()) return
        job = scope.launch {
            var count = 0
            try {
                for (row in next) {
                    feedback = "GitHub · $count / ${next.size} · ${row.local.name}"
                    val path = searchScanGithub(context, row.local)
                    searched[row.local.pkg] = true
                    if (path != null) rows = rows.map {
                        if (it.local.pkg == row.local.pkg) row.copy(group = ScanGroup.Github, github = path) else it
                    }
                    count++
                }
                feedback = p.t("GitHub 已查找 $count 个应用", "Searched GitHub for $count apps")
            } catch (e: CancellationException) {
                feedback = p.t("已取消", "Cancelled")
                throw e
            } catch (e: Exception) {
                val reason = if (e.reason() == "limit") p.t("已暂停，为更新检查预留额度，请稍后重试",
                    "Paused to reserve quota for updates. Try again later.") else p.label(e.reason())
                feedback = "GitHub · $count / ${next.size} · $reason"
            } finally { job = null }
        }
    }

    fun subscribe(batch: List<ScanRow>) {
        if (job != null || confirm == null) return
        confirm = null
        job = scope.launch {
            var done = 0
            var failed = 0
            feedback = p.t("订阅中", "Subscribing") + " · 0 / ${batch.size}"
            try {
                model.subscribeScanned(batch) { row, error ->
                    done++
                    if (error != null) failed++
                    outcomes[requireNotNull(row.key)] = error.orEmpty()
                    feedback = p.t("订阅中", "Subscribing") + " · $done / ${batch.size} · ${row.local.name}"
                }
                feedback = p.t("成功 ${done - failed} 个，失败 $failed 个", "${done - failed} subscribed · $failed failed")
            } catch (e: CancellationException) {
                feedback = p.t("已取消", "Cancelled")
                throw e
            } finally { job = null }
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(16.dp, 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Card {
                    TextLine(p.t("共 ${rows.size} 个 · 推荐 ${signed.size} · 待核对 $reviewCount · 没找到 ${missing.size}",
                        "${rows.size} apps · ${signed.size} recommended · $reviewCount to review · ${missing.size} not found"), 16, bold = true)
                    Hint(p.t("只能看到系统允许看到的应用。已排除本应用和已有订阅。", "Only apps visible to MycStore are shown. MycStore and subscribed apps are excluded."))
                    if (scan.missingRepos > 0) Chip(p.t("有 ${scan.missingRepos} 个仓库还没同步",
                        "${scan.missingRepos} repositories not yet synced"), Tone.Warn)
                    if (scan.unreadableRepos > 0) Hint(p.t("${scan.unreadableRepos} 个仓库缓存无法读取",
                        "${scan.unreadableRepos} unreadable repository caches"))
                    Hint(p.t("启用更多推荐仓库并手动同步后，能找到更多。", "Add more recommended repositories and sync manually to find more apps."))
                    if (!busy) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(p.t("管理 F-Droid 仓库", "Manage F-Droid repositories"), tint = true, click = manage)
                            Button(p.t("重新扫描", "Rescan"), icon = 11, click = rescan)
                        }
                        SettingsToggle(p.t("包含系统应用", "Include system apps"),
                            p.t("跳过未更新的特权应用", "Skip protected apps unless updated"), includeSystem, toggleSystem)
                    }
                }
            }
            if (next.isNotEmpty() && !busy) item {
                Card {
                    Hint(p.t("仅在点击后联网，向 GitHub 逐个发送未找到应用的包名末段或应用名。每次最多 20 个，结果缓存 7 天。",
                        "Tap to send the last package segment or name of each unmatched app to GitHub. Up to 20 per batch, cached for 7 days."))
                    Button(p.t("在 GitHub 上再找找", "Search GitHub") + " · ${next.size}",
                        Modifier.fillMaxWidth(), tint = true, icon = 8) { search() }
                }
            }
            for (group in ScanGroup.entries) {
                val apps = groups[group].orEmpty()
                if (apps.isEmpty()) continue
                item(key = group.name) {
                    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        val title = when (group) {
                            ScanGroup.Signed -> p.t("签名匹配（推荐）", "Matching signer (recommended)")
                            ScanGroup.Review -> p.t("包名匹配但签名不同", "Different or missing signer")
                            ScanGroup.Github -> p.t("GitHub 猜测", "GitHub guesses")
                            ScanGroup.Missing -> p.t("没找到", "Not found")
                        }
                        Box(Modifier.semantics { heading() }) { TextLine("$title · ${apps.size}", 17, bold = true) }
                        when (group) {
                            ScanGroup.Review -> Hint(p.t("签名不同的应用不能直接覆盖安装。签名不同或缺失的同包名来源仅供查看。包名相近的来源会订阅另一个应用。",
                                "A different signer prevents in-place updates. Exact packages with different or missing signers are shown for reference. Similar packages are separate apps."))
                            ScanGroup.Github -> Hint(p.t("仅名称匹配，未验证。请先核对仓库。", "Name match only, unverified. Check the repository first."))
                            else -> Unit
                        }
                    }
                }
                items(apps, key = { it.local.pkg }) { row ->
                    val pkg = row.local.pkg
                    val outcome = row.key?.let { outcomes[it] }
                    ScanItem(row, checked[pkg] == true && outcome != "", outcome, !busy) { checked[pkg] = it }
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(p.surface).padding(14.dp, 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (feedback.isNotEmpty()) Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                if (busy) Caption(feedback) else Hint(feedback)
            }
            if (busy) Button(p.t("取消", "Cancel"), Modifier.fillMaxWidth()) {
                feedback = p.t("正在取消…", "Cancelling…")
                job?.cancel()
            }
            else if (selection.isNotEmpty()) Button(p.t("一键订阅选中", "Subscribe to selected") + " · ${selection.size}",
                Modifier.fillMaxWidth(), active = true) { confirm = selection }
            else Hint(p.t("没有选中可订阅的来源", "No sources selected"))
        }
    }
    confirm?.let { batch ->
        CatalogDialog({ confirm = null }) {
            item {
                TextLine(p.t("确认订阅 ${batch.size} 个来源？", "Subscribe to ${batch.size} sources?"), 20, bold = true)
                Hint(p.t("只保存订阅，不会同步、下载或安装。", "Saves subscriptions only. No sync, downloads or installation."))
            }
            val counts = batch.groupingBy { it.candidate?.repo?.name ?: "GitHub" }.eachCount()
            item { TextLine(counts.entries.joinToString(" · ") { "${it.key} × ${it.value}" }, 15, p.tintInk, true) }
            items(batch.filter { !it.selectedByDefault }) { row ->
                if (row.github != null) Hint(p.t("仅名称匹配，未验证，不绑定包名", "Unverified name match, no package binding") + " · ${row.github}")
                else Hint(p.t("订阅不同包名", "Subscribe to a different package") + " · ${row.local.pkg} → ${row.candidate?.pkg}")
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(p.t("取消", "Cancel"), Modifier.weight(1f)) { confirm = null }
                    Button(p.t("确认订阅", "Confirm"), Modifier.weight(1f), active = true) { subscribe(batch) }
                }
            }
        }
    }
}

@Composable
private fun ScanItem(row: ScanRow, checked: Boolean, outcome: String?, enabled: Boolean, toggle: (Boolean) -> Unit) {
    val p = colors.current
    val context = LocalContext.current.applicationContext
    val icon by produceState<Bitmap?>(null, row.local.pkg) { value = StoreImages.installedIcon(context, row.local.pkg) }
    val selectable = row.selectable && outcome != ""
    val shape = RoundedCornerShape(7.dp)
    val control = if (selectable) Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox,
        onValueChange = toggle) else Modifier
    Row(Modifier.fillMaxWidth().panel(18).then(control).padding(13.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        val bitmap = icon
        if (bitmap == null) Tile(row.local.name, 46, seed = row.local.pkg)
        else Image(bitmap.asImageBitmap(), null, Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TextLine(row.local.name, 16, bold = true)
            Hint(row.local.pkg)
            row.candidate?.let { source ->
                Badge(source.repo.name)
                if (row.similar) Chip(p.t("包名相近", "Similar package") + " · ${source.pkg}", Tone.Warn)
                if (source.signers.isEmpty()) Hint(p.t("目录未提供签名", "No catalogue signer"))
                else if (row.local.signer.isEmpty()) Hint(p.t("无法读取本机签名", "Installed signer unavailable"))
                else if (!row.similar && row.group == ScanGroup.Review) Chip(p.t("签名不同", "Signer mismatch"), Tone.Warn)
                if (row.others > 0) Caption(p.t("另有 ${row.others} 个来源", "${row.others} other sources"))
            }
            row.github?.let {
                Chip("GitHub · $it", Tone.Warn)
                Hint(p.t("仅名称匹配，未验证", "Name match only, unverified"))
            }
            if (outcome == "") Chip(p.t("已订阅", "Subscribed"), Tone.Ok)
            else if (outcome != null) TextLine(p.label("failed") + " · " + p.label(outcome), 13, p.danger)
        }
        if (row.group != ScanGroup.Missing && outcome != "") {
            Box(Modifier.size(24.dp).background(if (checked) p.accent else p.surface, shape)
                .border(2.dp, if (checked) p.accent else if (selectable) p.faint else p.hairline, shape),
                contentAlignment = Alignment.Center) {
                if (checked) StoreIcon(5, p.btnInk, Modifier.size(18.dp))
            }
        }
    }
}
