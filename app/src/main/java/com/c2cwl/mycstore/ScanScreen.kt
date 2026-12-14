package com.c2cwl.mycstore

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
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

private data class ScanRequest(val apps: List<LocalApp>, val sources: ScanSources)

@Composable
internal fun ScanScreen(
    model: StoreModel, catalog: FdroidUiState, selection: MutableState<ScanSelection>,
    sources: ScanSources, changeSources: (Set<String>) -> Unit, close: () -> Unit
) {
    val p = colors.current
    val context = LocalContext.current.applicationContext
    var includeSystem by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var request by remember { mutableStateOf<ScanRequest?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val requested = request
    val finding = requested != null
    val back: () -> Unit = { if (finding) request = null else close() }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(p.paper).safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(48.dp).press(back).panel(16)
                .semantics { contentDescription = if (finding) p.t("返回选应用", "Back to app selection") else p.t("返回", "Back") },
                contentAlignment = Alignment.Center) {
                StoreIcon(10, p.ink, Modifier.size(22.dp))
            }
            Box(Modifier.semantics { heading() }) {
                TextLine(if (finding) p.t("查找来源", "Find sources") else p.t("选应用", "Choose apps"), 20, bold = true)
            }
        }
        // Refresh the picker on resume without interrupting an in-progress search or subscription.
        val pickerEpoch = if (finding) null else iconEpoch.current
        key(includeSystem, revision, finding, pickerEpoch) {
            var available by remember { mutableStateOf<List<LocalApp>?>(null) }
            var result by remember { mutableStateOf<ScanResult?>(null) }
            var error by remember { mutableStateOf("") }
            LaunchedEffect(Unit) {
                try {
                    if (requested != null) {
                        val scan = scanInstalled(context, includeSystem, requested.apps, requested.sources)
                        if (scan.rows.isEmpty()) request = null else result = scan
                    } else {
                        val apps = listScanApps(context, includeSystem)
                        selection.value = selection.value.retainAvailable(apps)
                        available = apps
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.reason() }
            }
            val apps = available
            val scan = result
            when {
                apps != null -> ScanPicker(apps, selection, query, { query = it }, includeSystem, { includeSystem = it },
                    catalog, sources, changeSources, { managing = true }) {
                    request = ScanRequest(selection.value.selectedApps(apps), sources)
                }
                scan != null && requested != null -> ScanResults(model, scan, requested.sources, back,
                    { request = null; managing = true }, { revision++ })
                else -> Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (error.isEmpty()) {
                        Hint(when {
                            requested == null -> p.t("正在读取应用列表…", "Loading apps…")
                            requested.sources.offline.isEmpty() -> p.t("正在准备 GitHub 搜索…", "Preparing GitHub search…")
                            else -> p.t("正在离线核对包名和签名…", "Checking packages and signers offline…")
                        })
                        Button(p.t("取消", "Cancel"), click = back)
                    } else {
                        TextLine(p.label(error), color = p.danger)
                        Button(p.t("重试", "Retry")) { revision++ }
                    }
                }
            }
        }
    }
    if (managing) RepositoryDialog(catalog, model::syncFdroid,
        { model.addFdroidRepo(it.name, it.url, it.fingerprint) }, model::removeFdroidRepo,
        { managing = false })
}

@Composable
private fun ScanPicker(
    apps: List<LocalApp>, selection: MutableState<ScanSelection>, query: String, search: (String) -> Unit,
    includeSystem: Boolean, toggleSystem: (Boolean) -> Unit, catalog: FdroidUiState,
    sources: ScanSources, changeSources: (Set<String>) -> Unit, manage: () -> Unit, find: () -> Unit
) {
    val p = colors.current
    var selected by selection
    val filtered = remember(apps, query) { filterScanApps(apps, query) }
    val count = selected.count
    val hidden = if (query.isBlank()) 0 else count - filtered.count { it.pkg in selected.packages }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Leave room for matches above the keyboard, with the system switch still reachable by scrolling up.
    LaunchedEffect(query) { listState.scrollToItem(if (query.isBlank()) 0 else 1) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().padding(16.dp, 6.dp)) {
            Field(p.t("搜索应用名称或包名", "Search by name or package"), query, search = true, change = search)
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = listState, contentPadding = PaddingValues(16.dp, 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScanSourcePicker(catalog, sources, changeSources, manage)
                    Box(Modifier.panel(18)) {
                        SettingsToggle(p.t("包含系统应用", "Include system apps"),
                            p.t("跳过未更新的特权应用", "Skip protected apps unless updated"), includeSystem, toggleSystem)
                    }
                    Hint(p.t("只列出系统允许看到的应用，已排除本应用和已有订阅。",
                        "Only visible apps are listed. MycStore and subscribed apps are excluded."))
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(p.t("全选", "Select all"), Modifier.weight(1f), tint = true, enabled = filtered.isNotEmpty()) {
                            selected = selected.change(filtered, true)
                        }
                        Button(p.t("全不选", "Deselect all"), Modifier.weight(1f), enabled = filtered.isNotEmpty()) {
                            selected = selected.change(filtered, false)
                        }
                    }
                    Hint(p.t("全选和全不选只影响当前搜索结果（${filtered.size} 个）",
                        "Both buttons affect only the current results (${filtered.size})."))
                }
            }
            if (filtered.isEmpty()) item {
                TextLine(if (apps.isEmpty()) p.t("暂无可选应用", "No apps available")
                    else p.t("没有匹配的应用", "No matching apps"), 15, p.muted)
            }
            items(filtered, key = { it.pkg }) { app ->
                ScanAppRow(app, app.pkg in selected.packages, toggle = { checked ->
                    selected = selected.change(listOf(app), checked)
                })
            }
        }
        Column(Modifier.fillMaxWidth().background(p.surface).padding(14.dp, 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val offline = sources.offline.size
            val summary = when {
                sources.ids.isEmpty() -> p.t("请选择搜索来源", "Choose sources")
                offline == 0 -> p.t("仅 GitHub（联网）", "GitHub only (online)")
                else -> p.t("$offline 个离线仓库", "$offline offline repositories") +
                    if (sources.github) p.t(" + GitHub（联网）", " + GitHub (online)") else ""
            }
            Row(Modifier.fillMaxWidth().press({ scope.launch { listState.scrollToItem(0) } }).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Hint(if (hidden > 0) p.t("已选 $count 个应用，其中 $hidden 个不在当前搜索结果中",
                        "$count selected, including $hidden outside these results")
                        else p.t("已选 $count 个应用", "$count selected"))
                    TextLine(summary, 14, p.tintInk, true)
                }
                TextLine(p.t("选来源 ↑", "Sources ↑"), 14, p.tintInk, true)
            }
            Button(p.t("查找来源（$count）", "Find sources ($count)"), Modifier.fillMaxWidth(),
                active = true, enabled = selected.canFind(sources), click = find)
        }
    }
}

@Composable
private fun ScanSourcePicker(
    catalog: FdroidUiState, sources: ScanSources, change: (Set<String>) -> Unit, manage: () -> Unit
) {
    val p = colors.current
    fun toggle(id: String, checked: Boolean) {
        change(if (checked) sources.ids + id else sources.ids - id)
    }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).semantics { heading() }) {
                TextLine(p.t("搜索来源（可多选）", "Sources to search"), 16, bold = true)
            }
            Button(p.t("管理仓库", "Manage"), tint = true, click = manage)
        }
        if (!catalog.initialized) Hint(p.t("正在读取仓库目录…", "Loading local catalogs…"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (repo in catalog.repos) {
                val enabled = catalog.hasScanCache(repo)
                val label = repo.name + if (enabled) "" else p.t(" · 尚未同步", " · Not synced yet")
                ScanSourceChip(label, repo.id in sources.ids, enabled) { toggle(repo.id, it) }
            }
            ScanSourceChip(p.t("GitHub · 联网、有限速", "GitHub · Online, rate limited"), sources.github, true) {
                toggle(SCAN_GITHUB, it)
            }
        }
        if (sources.github) Hint(p.t("仅对离线没找到的应用向 GitHub 发送包名末段或应用名。只选 GitHub 时直接搜索。每批最多 20 个，可取消。",
            "GitHub receives the last package segment or app name for offline misses, or all selected apps if chosen alone. Up to 20 per batch. Cancel anytime."))
    }
}

@Composable
private fun ScanSourceChip(label: String, checked: Boolean, enabled: Boolean, toggle: (Boolean) -> Unit) {
    val p = colors.current
    val shape = RoundedCornerShape(20.dp)
    val ink = when { checked -> p.tintInk; enabled -> p.ink; else -> p.muted }
    Row(Modifier.clip(shape).background(if (checked) p.tint else p.surface2)
        .border(1.dp, if (checked) p.accent else p.hairline, shape)
        .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = toggle)
        .heightIn(min = 48.dp).padding(12.dp, 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (checked) StoreIcon(5, ink, Modifier.size(16.dp))
        TextLine(label, 14, ink, checked)
    }
}

@Composable
private fun ScanResults(
    model: StoreModel, scan: ScanResult, sources: ScanSources, choose: () -> Unit, manage: () -> Unit, rescan: () -> Unit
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
    val next = sources.nextGithubBatch(missing, searched.keys)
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

    // Start just the first batch per request. Cancellation and quota pauses require an explicit retry.
    LaunchedEffect(Unit) { if (sources.github) search() }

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
                    if (scan.missingRepos > 0) Chip(p.t("有 ${scan.missingRepos} 个仓库还没同步",
                        "${scan.missingRepos} repositories not yet synced"), Tone.Warn)
                    if (scan.unreadableRepos > 0) Hint(p.t("${scan.unreadableRepos} 个仓库缓存无法读取",
                        "${scan.unreadableRepos} unreadable repository caches"))
                    if (!busy) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(p.t("改选应用", "Change selection"), icon = 10, click = choose)
                            Button(p.t("管理 F-Droid 仓库", "Manage F-Droid repositories"), tint = true, click = manage)
                            Button(p.t("重新查找", "Find again"), icon = 11, click = rescan)
                        }
                    }
                }
            }
            if (next.isNotEmpty() && !busy) item {
                Card {
                    Hint(p.t("只查找已选且没找到来源的应用。点击后逐个向 GitHub 发送包名末段或应用名，每次最多 20 个，结果缓存 7 天。",
                        "Tap to send the last package segment or name of each selected, unmatched app to GitHub. Up to 20 per batch, cached for 7 days."))
                    Button(p.t("继续在 GitHub 上查找", "Continue GitHub search") + " · ${next.size}",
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
    ScanAppRow(row.local, checked, toggle, enabled, selectable = row.selectable && outcome != "",
        showCheckbox = row.group != ScanGroup.Missing && outcome != "") {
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
}

@Composable
private fun ScanAppRow(
    app: LocalApp, checked: Boolean, toggle: (Boolean) -> Unit, enabled: Boolean = true,
    selectable: Boolean = true, showCheckbox: Boolean = true, details: @Composable () -> Unit = {}
) {
    val p = colors.current
    val context = LocalContext.current.applicationContext
    val icon by produceState<Bitmap?>(null, app.pkg) { value = StoreImages.installedIcon(context, app.pkg) }
    val shape = RoundedCornerShape(7.dp)
    val control = if (selectable) Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox,
        onValueChange = toggle) else Modifier
    Row(Modifier.fillMaxWidth().panel(18).then(control).padding(13.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        val bitmap = icon
        if (bitmap == null) Tile(app.name, 46, seed = app.pkg)
        else Image(bitmap.asImageBitmap(), null, Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TextLine(app.name, 16, bold = true)
            Hint(app.pkg)
            details()
        }
        if (showCheckbox) {
            Box(Modifier.size(24.dp).background(if (checked) p.accent else p.surface, shape)
                .border(2.dp, if (checked) p.accent else if (selectable) p.faint else p.hairline, shape),
                contentAlignment = Alignment.Center) {
                if (checked) StoreIcon(5, p.btnInk, Modifier.size(18.dp))
            }
        }
    }
}
