package com.c2cwl.mycstore

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.*
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import java.text.DateFormat
import java.util.Date

fun date(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

@Composable
fun Library(model: StoreModel, shortcut: String?, request: Intent? = null, consumed: () -> Unit = {}) {
    val prefs by model.prefs.collectAsStateWithLifecycle(emptyPreferences())
    val loadedSources: List<Source>? by model.sources.collectAsStateWithLifecycle(initialValue = null)
    val sources = loadedSources.orEmpty()
    val preferred = remember(prefs) { preferredSources(prefs) }
    val activeSources = remember(sources, preferred) { preferredRows(sources, preferred) }
    val checkedSources = remember(activeSources, preferred) { activeSources.filter { it.allowedUpdate(preferred) } }
    val context = LocalContext.current
    val epoch by model.epoch.collectAsStateWithLifecycle()
    val inspected by model.inspected.collectAsStateWithLifecycle(emptyList())
    val inspectedBySource = remember(inspected) {
        inspected.groupBy { it.source }.mapNotNull { (key, rows) ->
            rows.map { it.pkg }.filter(String::isNotBlank).distinct().singleOrNull()?.let { key to it }
        }.toMap()
    }
    val activity by produceState(HomeActivity(), checkedSources, inspected, epoch) {
        value = withContext(Dispatchers.IO) {
            val locals = mutableMapOf<String, Identity>()
            val rows = homeGroups(checkedSources, inspected) { pkg ->
                runCatching { installed(context, pkg) }.getOrNull()?.also { locals[pkg] = it }?.code
            }
            HomeActivity(rows, locals)
        }
    }
    val groups = activity.groups
    val hints = HomeGroup.entries.flatMap { groups[it].orEmpty() }
    val tasks by model.tasks.collectAsStateWithLifecycle(emptyList())
    val sourceByKey = remember(sources) { sources.associateBy { it.key } }
    val message by model.message.collectAsStateWithLifecycle()
    val dark = when (prefs[theme]) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val zh = when (prefs[language]) { 1 -> true; 2 -> false; else -> LocalConfiguration.current.locales[0].language == "zh" }
    val p = remember(dark, zh) { Palette(dark, zh) }
    val labels = if (zh) listOf("首页", "发现", "应用", "设置", "下载") else listOf("Home", "Discover", "Apps", "Settings", "Downloads")
    val catalog by model.fdState.collectAsStateWithLifecycle()
    val lookup by model.lookup.collectAsStateWithLifecycle()
    val entries = remember(catalog.apps, sources, lookup?.first) {
        val wanted = sources.mapNotNull { fdroidPackage(it.key) }.toMutableSet()
        lookup?.first?.let { fdroidPackage(it) }?.let { wanted.add(it) }
        buildMap {
            if (wanted.isNotEmpty()) for (app in catalog.apps) {
                if (app.packageName !in wanted) continue
                put(fdroidSourceKey(app.repo.id, app.packageName), app)
                if (app.repo.id == "fdroid") put("F-Droid|0|${app.packageName}", app)
            }
        }
    }
    val recent by produceState(emptyList<FdroidApp>(), catalog.apps, catalog.selected) {
        value = withContext(Dispatchers.Default) { recentlyUpdated(catalog.apps, catalog.selected) }
    }
    var homePackage by rememberSaveable { mutableStateOf("") }
    var adding by rememberSaveable { mutableStateOf(false) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    val scanSelection = remember { mutableStateOf(ScanSelection()) }
    var editedScanIds by remember { mutableStateOf<Set<String>?>(null) }
    val scanIds = editedScanIds ?: prefs[scanSourcesKey]
    val scanSources = remember(catalog.repos, catalog.timestamps, scanIds) { catalog.scanSources(scanIds) }
    LaunchedEffect(catalog.initialized, scanIds, scanSources) {
        if (catalog.initialized && scanIds != null && scanIds != scanSources.ids) editedScanIds = scanSources.ids
    }
    // Keep writes ordered across rapid taps and closing the picker.
    LaunchedEffect(model) {
        snapshotFlow { editedScanIds }.filterNotNull().collect { model.setting(scanSourcesKey, it).join() }
    }
    var search by rememberSaveable { mutableStateOf("") }
    var route by rememberSaveable(stateSaver = listSaver<StoreRoute, Any>(
        save = { listOf(it.tab, it.detailKey, it.origin) },
        restore = { StoreRoute(it[0] as Int, it[1] as String, it[2] as Int) }
    )) {
        mutableStateOf(StoreRoute(when (shortcut) {
            "com.c2cwl.mycstore.DISCOVER" -> 1
            "com.c2cwl.mycstore.APPS" -> 2
            else -> 0
        }))
    }
    var pendingDetail by rememberSaveable { mutableStateOf("") }
    var downloadFilter by rememberSaveable { mutableIntStateOf(0) }
    val pageState = rememberSaveableStateHolder()
    LaunchedEffect(model) { model.loadFdroid() }
    fun go(tab: Int) {
        homePackage = ""
        pendingDetail = ""
        route = StoreRoute(tab)
    }
    LaunchedEffect(request, loadedSources != null) {
        if (request == null) return@LaunchedEffect
        adding = false
        scanning = false
        if (request.action == SHOW_DOWNLOADS) {
            downloadFilter = 0
            go(4)
        } else {
            if (loadedSources == null) return@LaunchedEffect
            go(0)
            pendingDetail = detailTarget(request.action, request.getStringExtra("key"), sourceByKey.keys).orEmpty()
        }
        consumed()
    }
    LaunchedEffect(pendingDetail, sourceByKey) {
        if (pendingDetail.isNotEmpty() && pendingDetail in sourceByKey) {
            route = route.openDetail(pendingDetail)
            pendingDetail = ""
        }
    }
    LaunchedEffect(route.detailKey, loadedSources) {
        if (route.detailKey.isNotEmpty() && loadedSources != null && route.detailKey !in sourceByKey) {
            pageState.removeState("detail:${route.detailKey}")
            route = if (route.showingDetail) route.back() else StoreRoute(route.tab)
        }
    }
    BackHandler(route.tab != 0) {
        pendingDetail = ""
        route = route.back()
    }
    LifecycleResumeEffect(model) {
        model.epoch.value++
        onPauseOrDispose { }
    }
    LaunchedEffect(message) {
        if (message == "fallback") {
            android.widget.Toast.makeText(context, p.label(message), android.widget.Toast.LENGTH_SHORT).show()
        }
        if (message.isNotEmpty()) { delay(6500); model.message.compareAndSet(message, "") }
    }
    val window = LocalActivity.current?.window
    SideEffect {
        if (window != null) {
            val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            bars.isAppearanceLightStatusBars = !dark
            bars.isAppearanceLightNavigationBars = !dark
        }
    }
    CompositionLocalProvider(colors provides p, catalogApps provides entries,
        inspectedPackages provides inspectedBySource, iconEpoch provides epoch) {
        if (scanning) {
            ScanScreen(model, catalog, scanSelection, scanSources, { editedScanIds = it }) { scanning = false }
            return@CompositionLocalProvider
        }
        if (route.tab == 0) CatalogSelection(model, catalog, homePackage, { homePackage = "" }, { key ->
            if (key in sourceByKey) route = route.openDetail(key) else pendingDetail = key
        }, { downloadFilter = 0; go(4) })
        if (adding) AddSheet(model, sources, { adding = false }) { key ->
            adding = false
            if (key in sourceByKey) route = route.openDetail(key) else pendingDetail = key
        }
        Box(Modifier.fillMaxSize().background(p.paper).safeDrawingPadding().imePadding()) {
            Box(Modifier.fillMaxSize()) {
                AnimatedContent(
                    targetState = route,
                    modifier = Modifier.fillMaxSize().clipToBounds(),
                    transitionSpec = {
                        val transform = when {
                            targetState.showingDetail && !initialState.showingDetail ->
                                (fadeIn(tween(150)) + slideInHorizontally(tween(220)) { it / 6 })
                                    .togetherWith(ExitTransition.KeepUntilTransitionsFinished)
                            initialState.showingDetail && !targetState.showingDetail ->
                                EnterTransition.None.togetherWith(fadeOut(tween(155)) +
                                    slideOutHorizontally(tween(195)) { it / 6 }).apply { targetContentZIndex = -1f }
                            else -> fadeIn(tween(145)).togetherWith(ExitTransition.KeepUntilTransitionsFinished)
                        }
                        transform.using(null)
                    },
                    label = "Store page",
                    contentKey = { it.visualKey }
                ) { destination ->
                    val page = destination.tab
                    val outgoing = if (destination.visualKey == route.visualKey) Modifier else Modifier
                        .clearAndSetSemantics { hideFromAccessibility() }
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    pageState.SaveableStateProvider(destination.visualKey) {
                        if (destination.showingDetail) {
                            Column(outgoing.fillMaxSize().background(p.paper)) {
                                DetailBar { route = route.back() }
                                val source = sourceByKey[destination.detailKey]
                                LazyColumn(Modifier.fillMaxWidth().weight(1f),
                                    contentPadding = PaddingValues(start = 18.dp, top = 12.dp, end = 18.dp, bottom = 106.dp)) {
                                    item {
                                        if (source == null) Hint(p.t("正在读取订阅…", "Reading subscription…"))
                                        else AppDetailContent(model, source, { key ->
                                            if (key in sourceByKey) route = route.openDetail(key) else pendingDetail = key
                                        }) {
                                            downloadFilter = 0
                                            route = route.downloadsFromDetail()
                                        }
                                    }
                                }
                            }
                        } else {
                            LazyColumn(outgoing.fillMaxSize().background(p.paper), contentPadding = PaddingValues(18.dp, 16.dp, 18.dp, 106.dp),
                                verticalArrangement = Arrangement.spacedBy(11.dp)) {
                                item {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        if (page == 0) Tile("MycStore", 40, logo = true)
                                        Box(Modifier.weight(1f)) {
                                            StoreHeading(when (page) {
                                                0 -> "MycStore"
                                                1 -> p.t("发现应用", "Discover")
                                                2 -> p.t("我的订阅", "My subscriptions")
                                                else -> labels[page]
                                            }, when (page) {
                                                0 -> p.t("应用更新与订阅", "Your apps and updates")
                                                1 -> p.t("从可信来源发现应用", "Find apps from sources you trust")
                                                2 -> p.t("管理订阅与安装包", "Manage subscriptions and APKs")
                                                3 -> p.t("外观、检查与安装偏好", "Appearance, checks and installation")
                                                else -> p.t("下载进度与安装包", "Transfers and APKs")
                                            })
                                        }
                                        if (page < 2) Box(Modifier.size(48.dp).press({ adding = true })
                                            .semantics { contentDescription = p.t("添加", "Add") }.panel(24, p.tint),
                                            contentAlignment = Alignment.Center) { StoreIcon(7, p.tintInk, Modifier.size(24.dp)) }
                                        if (page == 2) Chip(p.t("${activeSources.size} 个订阅", "${activeSources.size} sources"))
                                    }
                                }
                                when (page) {
                                    0 -> {
                                        item {
                                            val pending = tasks.count { it.state != "ready" }
                                            Overview(sources, hints, prefs[fullRound] ?: 0L, groups[HomeGroup.Error].orEmpty().size,
                                                { go(1) }, { model.check(sources, all = true) }, { model.batch() })
                                            Spacer(Modifier.height(12.dp))
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                                StoreStat(sources.size, p.t("订阅", "Subscriptions"), 2, Modifier.weight(1f)) { search = ""; go(2) }
                                                StoreStat(pending, p.t("未完成", "Pending"), 4, Modifier.weight(1f)) { downloadFilter = 1; go(4) }
                                                StoreStat(tasks.count { it.state == "ready" }, p.t("已校验", "Verified"), 9, Modifier.weight(1f)) { downloadFilter = 2; go(4) }
                                            }
                                        }
                                        item {
                                            Row(Modifier.fillMaxWidth().press({ scanning = true }).panel(22, p.tint).padding(16.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                StoreIcon(8, p.tintInk, Modifier.size(28.dp))
                                                Column(Modifier.weight(1f)) {
                                                    TextLine(p.t("扫描本机应用", "Scan installed apps"), 17, p.tintInk, true)
                                                    Hint(p.t("先选应用和搜索来源，再查找匹配项", "Choose apps and sources to search"))
                                                }
                                                TextLine("›", 24, p.tintInk)
                                            }
                                        }
                                        if (recent.isNotEmpty()) item {
                                            Spotlight(p.t("最近更新", "Recently updated"), recent, true) { homePackage = it.packageName }
                                        }
                                        for (group in HomeGroup.entries) {
                                            val rows = groups[group].orEmpty()
                                            if (rows.isEmpty()) continue
                                            item {
                                                Column(Modifier.padding(top = 10.dp)) {
                                                    val title = when (group) {
                                                        HomeGroup.Upgrade -> p.t("可升级", "Upgrades available")
                                                        HomeGroup.Release -> p.t("新发布", "New releases")
                                                        HomeGroup.Error -> p.t("检查出错", "Check errors")
                                                    }
                                                    Box(Modifier.semantics { heading() }) { TextLine(title, 17, bold = true) }
                                                    if (group == HomeGroup.Release) Hint(p.t("未安装，或无法和本机版本比较，只作提示。",
                                                        "Not installed or unable to compare versions. For information only."))
                                                }
                                            }
                                            items(rows, key = { it.key }) {
                                                val row = it
                                                val local = if (group == HomeGroup.Upgrade)
                                                    (row.updatePackage() ?: inspectedBySource[row.key])?.let { activity.locals[it] } else null
                                                val open = { route = route.openDetail(row.key) }
                                                SubscriptionRow(row, preferredSourceLabel(row.key, catalog.repos), true, local, {
                                                    val latest = row.latest()
                                                    val file = latest?.let { row.quickAsset(it, local) }
                                                    if (latest == null || file == null || row.pkg.isEmpty()) open()
                                                    else {
                                                        model.queue(row, latest, file)
                                                        downloadFilter = 0
                                                        go(4)
                                                    }
                                                }, open)
                                            }
                                        }
                                    }
                                    1 -> item {
                                        DiscoverProviders(model, sources, openSource = { key ->
                                            if (key in sourceByKey) route = route.openDetail(key) else pendingDetail = key
                                        }, openDownloads = {
                                            downloadFilter = 0
                                            go(4)
                                        })
                                    }
                                    2 -> {
                                        item { Field(p.t("搜索来源或包名", "Search sources or packages"), search, search = true) { search = it } }
                                        val rows = activeSources.filter { it.key.contains(search, true) || it.pkg.contains(search, true) ||
                                            entries[it.key]?.name?.contains(search, true) == true }
                                        if (rows.isEmpty()) item { Hint(p.t("暂无匹配，去发现页添加来源。", "No matches. Add a source in Discover.")) }
                                        items(rows, key = { it.key }) { row ->
                                            SubscriptionRow(row, preferredSourceLabel(row.key, catalog.repos), false) { route = route.openDetail(row.key) }
                                        }
                                    }
                                    3 -> item { SettingsPage(model, prefs) }
                                    4 -> {
                                        item {
                                            Segments(listOf(p.t("全部", "All"), p.t("未完成", "Pending"), p.t("已校验", "Verified")),
                                                downloadFilter) { downloadFilter = it }
                                        }
                                        val visible = tasks.filter { task ->
                                            task.source in sourceByKey && when (downloadFilter) {
                                                1 -> task.state != "ready"
                                                2 -> task.state == "ready"
                                                else -> true
                                            }
                                        }
                                        if (visible.isEmpty()) item {
                                            Card {
                                                StoreIcon(4, p.accent, Modifier.size(28.dp))
                                                TextLine(p.t("暂无${if (downloadFilter == 2) "已校验的安装包" else "下载任务"}",
                                                    if (downloadFilter == 2) "No verified APKs" else "No downloads here"), 20, bold = true)
                                                Hint(p.t("在应用详情选择安装包后，下载进度会显示在这里。", "Choose an APK from an app’s details to track it here."))
                                                Button(p.t("查看应用", "View apps")) { search = ""; go(2) }
                                            }
                                        }
                                        items(visible, key = { it.id }) { task ->
                                            TaskCard(model, task, sourceByKey.getValue(task.source), prefs[installer] != "system")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                AnimatedContent(
                    targetState = message,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 92.dp),
                    contentAlignment = Alignment.BottomCenter,
                    transitionSpec = { fadeIn(tween(140)).togetherWith(fadeOut(tween(110))).using(null) },
                    label = "Store feedback"
                ) { entry ->
                    if (entry.isNotEmpty()) {
                        val shape = RoundedCornerShape(17.dp)
                        Box(Modifier.fillMaxWidth().clip(shape).background(p.surface)
                            .border(1.dp, p.hairline, shape)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .clickable { model.message.compareAndSet(entry, "") }
                            .heightIn(min = 48.dp).padding(horizontal = 15.dp, vertical = 11.dp)) {
                            TextLine(p.label(entry), 15, p.accent)
                        }
                    }
                }
            }
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(100.dp)
                .background(Brush.verticalGradient(listOf(p.paper.copy(alpha = 0f), p.paper))))
            Box(Modifier.align(Alignment.BottomCenter)) {
                StoreNavigation(labels, route.tab) {
                    if (it == 4) downloadFilter = 0
                    go(it)
                }
            }
        }
    }
}

@Composable
private fun DiscoverProviders(model: StoreModel, sources: List<Source>, openSource: (String) -> Unit, openDownloads: () -> Unit) {
    val p = colors.current
    var catalogue by rememberSaveable { mutableStateOf(true) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Segments(listOf(p.t("应用仓库", "App repositories"), p.t("项目直连", "Project sources")),
            if (catalogue) 0 else 1) { catalogue = it == 0 }
        if (catalogue) FdroidDiscovery(model, openSource, openDownloads)
        else Discover(model, sources, openSource)
    }
}

@Composable
private fun Discover(model: StoreModel, sources: List<Source>, apps: (String) -> Unit, quick: Boolean = false) {
    val p = colors.current
    var kind by rememberSaveable { mutableStateOf("GitHub") }
    var input by rememberSaveable { mutableStateOf("") }
    var preview by rememberSaveable { mutableStateOf(false) }
    val loading by model.loading.collectAsStateWithLifecycle()
    val result by model.lookup.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var choices by remember { mutableStateOf(emptyList<LinkChoice>()) }
    if (choices.isNotEmpty()) LinkSheet(choices, { choices = emptyList() }) { choice ->
        choices = emptyList()
        if (choice.fingerprint.isNotEmpty()) {
            model.lookup.value = null
            model.addFdroidRepo(java.net.URI(choice.input).host.take(96), choice.input, choice.fingerprint)
        } else {
            kind = choice.kind
            if (kind != FDROID_REPO_KIND) input = choice.input
            model.discover(kind, choice.input, preview)
        }
    }
    var manual by rememberSaveable { mutableStateOf(false) }
    fun accept(text: String, detect: Boolean) {
        input = text.take(1024)
        if (kind == FDROID_REPO_KIND) kind = "GitHub"
        if (detect) kind = providers.firstOrNull { runCatching { sourceKey(it, input, false) }.isSuccess } ?: kind
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { scan ->
        scan.contents?.let { manual = false; accept(it, true) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card {
            Hint(p.t("选择来源类型", "Choose a provider"))
            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                providers.forEach { StoreFilter(it, it == kind, 14) { kind = it; manual = true } }
            }
            Field(when {
                quick && !manual -> p.t("项目网址、owner/repo、包名或 JSON 网址", "URL, owner/repo, package or JSON URL")
                kind == FDROID_REPO_KIND -> "IzzyOnDroid"
                kind == "JSON" -> "https://example.org/release.json"
                kind == "F-Droid" -> "org.fdroid.fdroid"
                else -> "$kind · owner/repo"
            }, input) { accept(it, quick && !manual) }
            if (quick) Button(p.t("从剪贴板粘贴", "Paste from clipboard")) {
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
                if (!text.isNullOrBlank()) accept(text.toString(), !manual)
                else model.message.value = p.t("剪贴板中没有文本", "No text on clipboard")
            }
            if (kind == "GitHub" || kind == "Codeberg") {
                if (quick) SettingsToggle(p.t("含预发布", "Include previews"), kind, preview) { preview = it }
                else Segments(listOf(p.t("仅正式版", "Stable only"), p.t("含预发布", "Include previews")),
                    if (preview) 1 else 0) { preview = it == 1 }
            }
            Hint(p.t("确认后才会向来源发出查询。", "Only a lookup sends a request to the source."))
            if (loading) Hint(p.t("正在查询…", "Looking up…")) else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(p.t("查询", "Look up"), Modifier.weight(1.25f), active = true, icon = 8) {
                    choices = linkChoices(input)
                    if (choices.isEmpty()) model.discover(kind, input, preview)
                }
                Button(p.t("扫描二维码", "Scan QR"), Modifier.weight(1f), tint = true, icon = 16) {
                    scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false)
                        .setPrompt(p.t("扫描来源地址", "Scan a source URL")))
                }
            }
        }
        val lookupInput = remember(kind, input) {
            if (kind == FDROID_REPO_KIND) linkChoices(input).firstOrNull { it.kind == kind }?.input.orEmpty() else input
        }
        result?.takeIf { !quick || it.first == runCatching { sourceKey(kind, lookupInput, preview) }.getOrNull() }?.let { (key, release) -> Card {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SourceIcon(sources.firstOrNull { it.key == key } ?: Source(key))
                Column(Modifier.weight(1f)) {
                    TextLine(key.address(), bold = true)
                    Badge(if (fdroidRepoId(key) == "izzy") "IzzyOnDroid" else key.substringBefore('|'))
                }
                if (release != null) Box(Modifier.widthIn(max = 110.dp)) { Chip(release.tag) }
            }
            if (release == null) Hint(p.t("当前策略下没有适用版本，可订阅后调整。", "No eligible release. Subscribe to adjust the policy."))
            else Details(release)
            release?.files?.forEach { Hint(it.name) }
            Button(if (sources.any { it.key == key }) p.t("刷新订阅", "Refresh subscription") else p.t("订阅并选择安装包", "Subscribe & choose APK"), Modifier.fillMaxWidth(), active = true) {
                model.subscribe(key, release); apps(key)
            }
        } }
    }
}

@Composable
private fun Details(release: Release) {
    val p = colors.current
    if (release.preview) Chip(p.t("预发布", "Preview"), Tone.Warn)
    if (release.files.isEmpty()) Hint(p.t("没有匹配设备的单 APK", "No matching standalone APK"))
    if (release.notes.isNotBlank()) {
        var translated by remember(release, p.zh) { mutableStateOf("") }
        var working by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        TextLine(p.t("更新日志", "Release notes"), 14, bold = true)
        SelectionContainer { Hint(translated.ifEmpty { release.notes }) }
        if (working) Hint(p.t("准备离线模型并翻译…", "Preparing model & translating…"))
        else Button(if (translated.isEmpty()) p.t("英译中 · 首次下载模型", "Chinese → English · downloads model") else p.t("显示原文", "Original")) {
            if (translated.isNotEmpty()) translated = "" else scope.launch {
                working = true
                try { translated = translate(release.notes, p.zh) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { translated = p.t("翻译失败，请检查网络或模型支持", "Translation failed · check network or model support") }
                finally { working = false }
            }
        }
    }
}

@Composable
private fun DetailBar(back: () -> Unit) {
    val p = colors.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(48.dp).press(back).semantics { contentDescription = p.t("返回", "Back") }.panel(16),
            contentAlignment = Alignment.Center) { StoreIcon(10, p.ink, Modifier.size(22.dp)) }
        Box(Modifier.semantics { heading() }) { TextLine(p.t("应用详情", "App details"), 18, bold = true) }
    }
}

@Composable
private fun TaskCard(model: StoreModel, task: Transfer, source: Source, privileged: Boolean) {
    val offline by offlineStatus.collectAsStateWithLifecycle()
    val p = colors.current
    val ctx = LocalContext.current
    val activity = LocalActivity.current
    val epoch by model.epoch.collectAsStateWithLifecycle()
    val busy by model.installing.collectAsStateWithLifecycle()
    val asset = remember(task.file) { task.asset() }
    val percent = task.percent.coerceIn(0, 100)
    val fraction = animateFloatAsState(percent / 100f, tween(140, easing = LinearEasing), label = "download progress")
    Card {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SourceIcon(source, 44)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TextLine(source.displayName(), 17, bold = true)
                Hint("${fdroidPackage(task.source) ?: task.source.address()} · ${task.tag}")
                Hint(asset.name)
            }
            Column(Modifier.widthIn(max = 104.dp), horizontalAlignment = Alignment.End) {
                if (task.state != "ready") StoreTransferIcon({ fraction.value }, false)
                val waiting = offline == true && (task.state == "queued" || canExpediteDownload(task.state, task.error))
                Chip(if (waiting) p.t("等待网络", "Waiting for network") else p.label(task.state), when (task.state) {
                    "failed" -> Tone.Bad
                    "ready" -> Tone.Ok
                    "paused", "retry" -> Tone.Warn
                    else -> Tone.Accent
                })
            }
        }
        if (task.state == "retry" && task.error == "limit") {
            Hint(p.t("服务器限流，等待后将自动继续下载。", "Rate limited. The download will resume automatically."))
        } else if (task.error.isNotEmpty() && !canExpediteDownload(task.state, task.error)) TextLine(p.label(task.error), 14, p.danger)
        if (task.state == "ready") {
            val status by produceState("", epoch, source, task) {
                value = withContext(Dispatchers.IO) {
                    try { checkIdentity(source, task.tag, asset, Identity(task.pkg, task.code, task.signer), installed(ctx, task.pkg)) }
                    catch (e: Exception) { e.reason() }
                }
            }
            val allowed = status in listOf("upgrade", "absent", "unknown", "current")
            InstallSteps(source.pkg.isNotEmpty() && allowed, status == "current")
            TextLine("${task.pkg}\n${task.version} · versionCode ${task.code}", bold = true)
            if (status.isNotEmpty()) TextLine(p.label(status), color = if (allowed) p.accent else p.danger)
            SelectionContainer { Mono((if (asset.digest != null) p.t("摘要匹配", "Digest matched") else p.t("无来源摘要，仅本地计算", "Local hash only")) +
                " · SHA-256\n${task.sha}\n" + p.t("签名证书", "Signer") + " · SHA-256\n${task.signer}") }
            if (busy) Hint(p.t("重新校验中…", "Checking…"))
            else if (source.ignored == task.tag) Hint(p.label("ignored"))
            else if (allowed) {
                if (source.pkg.isEmpty()) Button(p.t("确认包名、变体并信任此证书", "Bind package & variant, trust certificate"), Modifier.fillMaxWidth(), active = true) { model.confirm(task, null) }
                else if (status == "current" && activity != null) Button(p.t("重新安装", "Reinstall"), Modifier.fillMaxWidth()) {
                    model.confirm(task, activity, reinstall = true)
                }
                else if (activity != null) {
                    Button(p.t("安装", "Install"), Modifier.fillMaxWidth(), active = true) {
                        model.confirm(task, activity, privileged)
                    }
                    if (privileged) {
                        Hint(p.t("优先通过已授权的 Shizuku 直接安装，未就绪时使用系统安装器。",
                            "Uses authorized Shizuku for direct installation when available, otherwise the system installer."))
                        Button(p.t("用系统安装器", "Use system installer"), Modifier.fillMaxWidth()) {
                            model.confirm(task, activity)
                        }
                    }
                }
            }
        } else {
            val count = task.segmentCount.coerceIn(1, 8)
            val parts = task.fractions.split(',').mapNotNull { it.toFloatOrNull() }
            Row(Modifier.fillMaxWidth().height(8.dp)
                .semantics { progressBarRangeInfo = ProgressBarRangeInfo(percent / 100f, 0f..1f) },
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(count) { i ->
                    val filled = parts.getOrNull(i) ?: if (count == 1) percent / 100f else 0f
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(p.surface2)) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(filled.coerceIn(0f, 1f)).background(p.accent))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                fun size(n: Long) = android.text.format.Formatter.formatShortFileSize(ctx, n)
                val detail = buildString {
                    if (task.total > 0) append("${size(task.received)} / ${size(task.total)} · ")
                    append("$percent%")
                    if (task.state == "running" && task.total > task.received) append(" · ${size(task.speed)}/s")
                }
                Box(Modifier.weight(1f)) { TextLine(detail, 12, p.muted) }
                if (task.segmentCount > 0) TextLine(if (count == 1) p.t("单连接", "Single connection")
                    else p.t("$count 段并行", "$count segments"), 12, p.tintInk, true)
            }
        }
        if (!busy) {
            var confirmCancel by remember(task.id, task.state) { mutableStateOf(false) }
            if (confirmCancel) Hint(p.t("清理后将删除下载文件和已保留的进度。",
                "Clearing removes the file and any saved progress."))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                when (task.state) {
                    "queued", "running", "retry" -> Button(p.t("暂停", "Pause")) { model.pause(task) }
                    "paused" -> Button(p.t("继续下载", "Resume"), active = true) { model.retry(task) }
                    "failed" -> Button(p.t("重试", "Retry"), active = true) { model.retry(task) }
                }
                Button(if (confirmCancel) p.t("确认删除", "Confirm delete") else if (task.state == "ready" || task.state == "failed")
                    p.t("清理文件", "Clear file") else p.t("取消下载", "Cancel download"), danger = confirmCancel) {
                    if (confirmCancel) model.cancel(task) else confirmCancel = true
                }
                if (confirmCancel) Button(p.t("保留", "Keep")) { confirmCancel = false }
            }
        }
    }
}

@Composable
private fun LinkSheet(options: List<LinkChoice>, close: () -> Unit, choose: (LinkChoice) -> Unit) {
    val p = colors.current
    var selectedIndex by rememberSaveable { mutableIntStateOf(0) }
    CatalogDialog(close) {
        item {
            Box(Modifier.semantics { heading() }) { TextLine(p.t("这个链接是什么？", "What is this link?"), 22, bold = true) }
        }
        item { Hint(p.t("有不止一种理解方式，请选一个", "This link has several interpretations. Choose one.")) }
        item {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEachIndexed { index, option ->
                    val label = when (option.kind) {
                        FDROID_REPO_KIND -> p.t("IzzyOnDroid 里的应用", "App in IzzyOnDroid")
                        "F-Droid" -> p.t("F-Droid 里的应用", "App in F-Droid")
                        "JSON" -> p.t("JSON 地址", "JSON URL")
                        "repo" -> p.t("添加为 F-Droid 仓库", "Add as F-Droid repository")
                        else -> p.t("${option.kind} 项目", "${option.kind} project")
                    }
                    val picked = index == selectedIndex
                    Button((if (picked) "◉  " else "○  ") + label,
                        Modifier.fillMaxWidth().semantics { selected = picked; role = Role.RadioButton },
                        tint = picked) { selectedIndex = index }
                    if (option.fingerprint.isNotEmpty()) SelectionContainer {
                        Column {
                            Hint(option.input)
                            Hint(p.t("请核对签名指纹", "Verify the signing fingerprint"))
                            Mono(option.fingerprint.chunked(4).joinToString(" "))
                        }
                    }
                }
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(p.t("取消", "Cancel"), click = close)
                Button(p.t("按所选继续", "Continue with selection"), active = true) { choose(options[selectedIndex]) }
            }
        }
    }
}

@Composable
private fun AddSheet(model: StoreModel, sources: List<Source>, close: () -> Unit, open: (String) -> Unit) {
    val p = colors.current
    var mode by rememberSaveable { mutableIntStateOf(0) }
    val feedback by model.message.collectAsStateWithLifecycle()
    CatalogDialog(close) {
        item {
            Box(Modifier.semantics { heading() }) { TextLine(p.t("添加", "Add"), 22, bold = true) }
        }
        item {
            Segments(listOf(p.t("项目网址", "Project URL"), p.t("F-Droid 仓库", "F-Droid repository")), mode) { mode = it }
        }
        item {
            if (mode == 0) Discover(model, sources, open, quick = true)
            else RepositoryForm({ model.addFdroidRepo(it.name, it.url, it.fingerprint) }, close)
        }
        item {
            if (feedback.isNotEmpty()) Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Hint(p.label(feedback))
            }
        }
        item { Button(p.t("关闭", "Close"), Modifier.fillMaxWidth(), click = close) }
    }
}

private data class HomeActivity(
    val groups: Map<HomeGroup, List<Source>> = emptyMap(), val locals: Map<String, Identity> = emptyMap()
)

@Composable
internal fun Source.displayName(): String {
    catalogApps.current[key]?.let { return it.name }
    val pkg = updatePackage() ?: inspectedPackages.current[key]
    if (pkg != null) {
        val pm = LocalContext.current.packageManager
        val epoch = iconEpoch.current
        val label by androidx.compose.runtime.key(pkg) {
            produceState<String?>(null, epoch) {
                value = withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }
                        .getOrNull()?.takeIf(String::isNotBlank)
                }
            }
        }
        label?.let { return it }
    }
    return fallbackName()
}

internal fun Source.fallbackName(): String {
    val address = fdroidPackage(key) ?: key.address()
    return if (key.startsWith("JSON|")) runCatching { java.net.URI(address).host }.getOrNull() ?: address
    else address.substringAfterLast('/')
}

@Composable
private fun Overview(sources: List<Source>, hints: List<Source>, last: Long, errors: Int,
                     discover: () -> Unit, check: () -> Unit, batch: () -> Unit) {
    val p = colors.current
    Column(Modifier.fillMaxWidth().panel(28).background(Brush.linearGradient(listOf(p.hero1, p.hero2)))
        .drawBehind {
            drawCircle(Color.White.copy(alpha = .07f), 94.dp.toPx(), androidx.compose.ui.geometry.Offset(size.width * .88f, size.height * .16f))
            drawCircle(Color.White.copy(alpha = .06f), 70.dp.toPx(), androidx.compose.ui.geometry.Offset(size.width * .75f, size.height))
        }.padding(19.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
        Column {
            TextLine(p.t("发布线索", "Release hints"), 12, Color.White.copy(alpha = .8f), true)
            TextLine(when {
                sources.isEmpty() -> p.t("发现并订阅应用", "Find apps to follow")
                hints.isEmpty() -> p.t("暂无新动态", "No new activity")
                else -> p.t("${hints.size} 个应用有新动态", "Activity in ${hints.size} apps")
            }, 27, Color.White, true)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            if (hints.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                hints.take(3).forEach { SourceIcon(it, 38) }
            }
            Column {
                if (last > 0) TextLine(p.t("全部检查 · ${date(last)} 开始", "Full check · Started ${date(last)}"),
                    12, Color.White.copy(alpha = .85f))
                if (errors > 0) TextLine(p.t("$errors 个检查出错", "$errors check errors"), 12, Color.White)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sources.isNotEmpty()) HeroAction(p.t("全部更新", "Update all"), 4, true, batch)
            HeroAction(if (sources.isEmpty()) p.t("发现应用", "Find apps") else p.t("检查全部", "Check all"),
                if (sources.isEmpty()) 1 else 11, sources.isEmpty(), if (sources.isEmpty()) discover else check)
        }
        if (sources.isNotEmpty()) TextLine(p.t("仅排队下载已绑定的候选版本，安装需逐个确认。",
            "Queues bound candidates only. Confirm each install separately."), 12, Color.White.copy(alpha = .85f))
    }
}

@Composable
private fun HeroAction(label: String, icon: Int, primary: Boolean, click: () -> Unit) {
    val ink = if (primary) Color(0xFF0C2B2D) else Color.White
    Row(Modifier.press(click).background(Color.White.copy(alpha = if (primary) 1f else .16f), RoundedCornerShape(24.dp))
        .heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StoreIcon(icon, ink, Modifier.size(18.dp))
        TextLine(label, 14, ink, true)
    }
}

@Composable
private fun SubscriptionRow(source: Source, provider: String, home: Boolean, local: Identity? = null,
                            update: (() -> Unit)? = null, open: () -> Unit) {
    val p = colors.current
    val release = remember(source.release) { source.latest() }
    val name = source.displayName()
    Row(Modifier.fillMaxWidth().press(open, p.t("查看应用详情", "View app details")).panel().padding(13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SourceIcon(source)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            TextLine(name, 16, bold = true)
            if (local != null && release != null) {
                val next = release.versionName ?: release.tag
                val useCodes = fdroidPackage(source.key) != null &&
                    (release.versionName == null || local.name.isBlank() || local.name == next)
                val oldLabel = if (useCodes) local.code.toString() else local.name.ifBlank { local.code.toString() }
                TextLine("$oldLabel → ${if (useCodes) release.tag else next}", 14, p.tintInk, true)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.widthIn(max = 115.dp)) { Badge(provider) }
                if (release?.preview == true) Chip("+β", Tone.Mute)
                when {
                    source.error.isNotEmpty() -> TextLine(p.label(source.error), 12, p.danger)
                    local != null -> Unit
                    home -> release?.let { Caption(it.versionName ?: it.tag) }
                    else -> Caption(source.pkg.ifEmpty { release?.tag ?: p.t("尚无版本", "No release yet") })
                }
            }
        }
        if (local != null && update != null) Button(p.t("更新", "Update"), active = true, click = update)
        else if (home) Chip(p.t("详情 ›", "Details ›"))
        else {
            Box(Modifier.widthIn(max = 100.dp)) {
                when {
                    source.error.isNotEmpty() -> Chip(p.t("出错", "Error"), Tone.Bad)
                    source.ignored == release?.tag -> Chip(p.label("ignored"), Tone.Mute)
                    source.pkg.isEmpty() -> {
                        val pkg = source.updatePackage()
                        val context = LocalContext.current.applicationContext
                        val present by produceState(false, pkg, iconEpoch.current) {
                            value = pkg != null && withContext(Dispatchers.IO) {
                                runCatching { installed(context, pkg) != null }.getOrDefault(false)
                            }
                        }
                        if (present) Chip(p.t("已安装", "Installed"), Tone.Ok)
                        else Chip(p.t("未绑定包名", "Unbound"), Tone.Mute)
                    }
                }
            }
            TextLine("›", 22, p.faint)
        }
    }
}

@Composable
private fun InstallSteps(trusted: Boolean, installed: Boolean) {
    val p = colors.current
    val labels = listOf(p.t("下载", "Download"), p.t("校验", "Verify"), p.t("信任", "Trust"), p.t("安装", "Install"))
    Row(Modifier.fillMaxWidth()) {
        labels.forEachIndexed { index, label ->
            val done = index < 2 || (index == 2 && trusted) || (index == 3 && installed)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f).height(2.dp).background(if (index == 0) Color.Transparent else if (done) p.accent else p.track))
                    Box(Modifier.size(22.dp).background(if (done) p.accent else p.track, RoundedCornerShape(11.dp)),
                        contentAlignment = Alignment.Center) {
                        if (done) StoreIcon(5, p.btnInk, Modifier.size(15.dp))
                    }
                    Spacer(Modifier.weight(1f).height(2.dp).background(if (index == 3) Color.Transparent else if (index == 0 ||
                        index == 1 && trusted || index == 2 && installed) p.accent else p.track))
                }
                val state = if (done) p.t("已完成", "Complete") else p.t("未完成", "Pending")
                Box(Modifier.semantics { stateDescription = state }) { TextLine(label, 12, p.muted) }
            }
        }
    }
}
