package com.c2cwl.mycstore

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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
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
import java.text.DateFormat
import java.util.Date

fun date(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

@Composable
fun Library(model: StoreModel, shortcut: String?, openDownloadsRequest: Any? = null) {
    val prefs by model.prefs.collectAsStateWithLifecycle(emptyPreferences())
    val loadedSources: List<Source>? by model.sources.collectAsStateWithLifecycle(initialValue = null)
    val sources = loadedSources.orEmpty()
    val activeSources = remember(sources, prefs) { preferredRows(sources, preferredSources(prefs)) }
    val hints = remember(activeSources) { activeSources.filter { source ->
        source.error.isNotEmpty() || source.latest()?.let { candidate(source, it) } == true
    } }
    val tasks by model.tasks.collectAsStateWithLifecycle(emptyList())
    val sourceByKey = remember(sources) { sources.associateBy { it.key } }
    val message by model.message.collectAsStateWithLifecycle()
    val dark = when (prefs[theme]) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val zh = when (prefs[language]) { 1 -> true; 2 -> false; else -> LocalConfiguration.current.locales[0].language == "zh" }
    val p = remember(dark, zh) { Palette(dark, zh) }
    val labels = if (zh) listOf("首页", "发现", "应用", "设置", "下载") else listOf("Home", "Discover", "Apps", "Settings", "Downloads")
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
        pendingDetail = ""
        route = StoreRoute(tab)
    }
    LaunchedEffect(openDownloadsRequest) {
        if (openDownloadsRequest != null) {
            downloadFilter = 0
            go(4)
        }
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
        if (message.isNotEmpty()) { delay(6500); model.message.compareAndSet(message, "") }
    }
    CompositionLocalProvider(colors provides p) {
        Column(Modifier.fillMaxSize().background(p.paper).safeDrawingPadding().imePadding()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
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
                                    contentPadding = PaddingValues(start = 18.dp, top = 12.dp, end = 18.dp, bottom = 22.dp)) {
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
                            LazyColumn(outgoing.fillMaxSize().background(p.paper), contentPadding = PaddingValues(18.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                item {
                                    StoreHeading(if (page == 0) "MycStore" else labels[page], when (page) {
                                        0 -> p.t("应用更新与订阅", "Your apps and updates")
                                        1 -> p.t("从可信来源发现应用", "Find apps from sources you trust")
                                        2 -> p.t("管理订阅与安装包", "Manage subscriptions and APKs")
                                        3 -> p.t("外观、检查与安装偏好", "Appearance, checks and installation")
                                        else -> p.t("下载进度与安装包", "Transfers and APKs")
                                    })
                                }
                                when (page) {
                                    0 -> {
                                        item {
                                            val pending = tasks.count { it.state != "ready" }
                                            Card {
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    StoreStat(sources.size, p.t("订阅", "Subscriptions"), Modifier.weight(1f)) { search = ""; go(2) }
                                                    StoreStat(pending, p.t("未完成", "Pending"), Modifier.weight(1f)) { downloadFilter = 1; go(4) }
                                                    StoreStat(tasks.count { it.state == "ready" }, p.t("已校验", "Verified"), Modifier.weight(1f)) { downloadFilter = 2; go(4) }
                                                }
                                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    if (sources.isEmpty()) Button(p.t("发现应用", "Find apps"), active = true) { go(1) }
                                                    else {
                                                        Button(p.t("检查全部", "Check all"), active = true) { model.check(sources) }
                                                        Button(p.t("下载已绑定更新", "Queue bound updates")) { model.batch() }
                                                    }
                                                    Button(labels[4]) { downloadFilter = 0; go(4) }
                                                }
                                            }
                                        }
                                        if (hints.isNotEmpty()) item { TextLine(p.t("更新动态", "Updates"), 20, bold = true) }
                                        items(hints, key = { it.key }) {
                                            Card {
                                                TextLine(fdroidPackage(it.key) ?: it.key.address(), bold = true)
                                                if (it.error.isNotEmpty()) TextLine(p.label(it.error), color = p.danger)
                                                else Hint(p.t("发布线索", "Release hint") + " · ${it.latest()?.tag}")
                                                Button(p.t("查看详情", "View details")) { route = route.openDetail(it.key) }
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
                                        item { Field(p.t("搜索来源或包名", "Search sources or packages"), search) { search = it } }
                                        val rows = activeSources.filter { it.key.contains(search, true) || it.pkg.contains(search, true) }
                                        if (rows.isEmpty()) item { Hint(p.t("暂无匹配，去发现页添加来源。", "No matches. Add a source in Discover.")) }
                                        items(rows, key = { it.key }) { row ->
                                            SubscriptionRow(row) { route = route.openDetail(row.key) }
                                        }
                                    }
                                    3 -> item { SettingsPage(model, prefs) }
                                    4 -> {
                                        item {
                                            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                listOf(p.t("全部", "All"), p.t("未完成", "Pending"), p.t("已校验", "Verified")).forEachIndexed { index, label ->
                                                    StoreFilter(label, downloadFilter == index) { downloadFilter = index }
                                                }
                                            }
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
                                            TaskCard(model, task, sourceByKey.getValue(task.source), prefs[shizuku] == true)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                AnimatedContent(
                    targetState = message,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 10.dp),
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
                            .padding(horizontal = 15.dp, vertical = 11.dp)) {
                            TextLine(p.label(entry), 15, p.accent)
                        }
                    }
                }
            }
            StoreNavigation(labels, route.tab, ::go)
        }
    }
}

@Composable
private fun DiscoverProviders(model: StoreModel, sources: List<Source>, openSource: (String) -> Unit, openDownloads: () -> Unit) {
    val p = colors.current
    var catalogue by rememberSaveable { mutableStateOf(true) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StoreFilter(p.t("应用仓库", "App repositories"), catalogue) { catalogue = true }
            StoreFilter(p.t("项目直连", "Project sources"), !catalogue) { catalogue = false }
        }
        if (catalogue) FdroidDiscovery(model, openSource, openDownloads)
        else Discover(model, sources, openSource)
    }
}

@Composable
private fun Discover(model: StoreModel, sources: List<Source>, apps: (String) -> Unit) {
    val p = colors.current
    var kind by rememberSaveable { mutableStateOf("GitHub") }
    var input by rememberSaveable { mutableStateOf("") }
    var preview by rememberSaveable { mutableStateOf(false) }
    val loading by model.loading.collectAsStateWithLifecycle()
    val result by model.lookup.collectAsStateWithLifecycle()
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { text ->
            input = text.take(1024)
            kind = providers.firstOrNull { runCatching { sourceKey(it, input, false) }.isSuccess } ?: kind
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Card {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                providers.forEach { Button(it, active = it == kind) { kind = it } }
            }
            Field(when (kind) {
                "JSON" -> "https://example.org/release.json"
                "F-Droid" -> "org.fdroid.fdroid"
                else -> "$kind · owner/repo"
            }, input) { input = it }
            if (kind == "GitHub" || kind == "Codeberg") Button(if (preview) p.t("含预发布", "Include previews") else p.t("仅正式版", "Stable only"), active = preview) { preview = !preview }
            if (loading) Hint(p.t("正在查询…", "Looking up…")) else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(p.t("查询", "Look up")) { model.discover(kind, input, preview) }
                Button(p.t("扫描二维码", "Scan QR")) {
                    scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false)
                        .setPrompt(p.t("扫描来源地址", "Scan a source URL")))
                }
            }
        }
        result?.let { (key, release) -> Card {
            TextLine(key, bold = true)
            Details(release)
            release.files.forEach { Hint(it.name) }
            Button(if (sources.any { it.key == key }) p.t("刷新订阅", "Refresh subscription") else p.t("订阅并选择安装包", "Subscribe & choose APK")) {
                model.subscribe(key, release); apps(key)
            }
        } }
    }
}

@Composable
private fun Details(release: Release) {
    val p = colors.current
    TextLine(release.tag + if (release.preview) p.t(" · 预发布", " · Preview") else "", 18, p.accent)
    if (release.files.isEmpty()) Hint(p.t("没有匹配设备的单 APK", "No matching standalone APK"))
    if (release.notes.isNotBlank()) {
        var translated by remember(release, p.zh) { mutableStateOf("") }
        var working by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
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
    Column(Modifier.fillMaxWidth().background(p.surface)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Button(p.t("‹  返回", "‹  Back"), click = back)
            TextLine(p.t("应用详情", "App details"), 16, bold = true)
            Spacer(Modifier.width(74.dp))
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(p.hairline))
    }
}

@Composable
private fun SubscriptionRow(source: Source, open: () -> Unit) {
    val p = colors.current
    val release = remember(source.release) { source.latest() }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.surface)
            .clickable(role = Role.Button, onClickLabel = p.t("查看应用详情", "View app details"), onClick = open)
            .padding(horizontal = 15.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(Modifier.size(44.dp).background(p.accent.copy(alpha = .12f), RoundedCornerShape(13.dp)),
            contentAlignment = Alignment.Center) { StoreIcon(2, p.accent, Modifier.size(21.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            TextLine(fdroidPackage(source.key) ?: source.key.address(), 17, bold = true)
            Hint((if (fdroidPackage(source.key) != null) "F-Droid" else source.key.substringBefore('|')) + (if (source.key.contains("|1|")) " +β" else "") +
                " · " + (release?.tag ?: p.t("尚无版本", "No release yet")))
            if (source.pkg.isNotEmpty()) Hint(source.pkg)
            if (source.error.isNotEmpty()) TextLine(p.label(source.error), 13, p.danger)
        }
        TextLine("›", 24, p.muted)
    }
}

@Composable
private fun TaskCard(model: StoreModel, task: Transfer, source: Source, privileged: Boolean) {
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
            StoreTransferIcon({ if (task.state == "ready") 1f else fraction.value }, task.state == "ready")
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TextLine(asset.name, 17, bold = true)
                Hint("${fdroidPackage(task.source) ?: task.source.address()} · ${task.tag}")
            }
        }
        StoreStatus(p.label(task.state), danger = task.state == "failed")
        if (task.error.isNotEmpty()) TextLine(p.label(task.error), 14, p.danger)
        if (task.state == "ready") {
            val status by produceState("", epoch, source, task) {
                value = withContext(Dispatchers.IO) {
                    try { checkIdentity(source, task.tag, asset, Identity(task.pkg, task.code, task.signer), installed(ctx, task.pkg)) }
                    catch (e: Exception) { e.reason() }
                }
            }
            TextLine("${task.pkg}\n${task.version} · versionCode ${task.code}", bold = true)
            TextLine(p.label(status), color = p.accent)
            SelectionContainer { Hint((if (asset.digest != null) p.t("摘要匹配", "Digest matched") else p.t("无来源摘要，仅本地计算", "Local hash only")) +
                " · SHA-256\n${task.sha}\n" + p.t("签名证书", "Signer") + " · SHA-256\n${task.signer}") }
            if (busy) Hint(p.t("重新校验中…", "Checking…"))
            else if (source.ignored == task.tag) Hint(p.label("ignored"))
            else if (status in listOf("upgrade", "absent", "unknown", "current")) {
                if (source.pkg.isEmpty()) Button(p.t("确认包名、变体并信任此证书", "Bind package & variant, trust certificate")) { model.confirm(task, null) }
                else if (status != "current" && activity != null) {
                    Button(p.t("交给系统安装", "System installer")) { model.confirm(task, activity) }
                    if (privileged) Button(p.t("确认通过 Shizuku 直接安装", "Confirm direct Shizuku install"), danger = true) { model.confirm(task, activity, true) }
                }
            }
        } else {
            Canvas(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp))
                .semantics { progressBarRangeInfo = ProgressBarRangeInfo(percent / 100f, 0f..1f) }) {
                drawRect(p.track)
                val width = size.width * fraction.value.coerceIn(0f, 1f)
                if (width > 0f) drawRoundRect(p.accent, size = Size(width, size.height),
                    cornerRadius = CornerRadius(size.height / 2))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Hint("$percent%")
                if (asset.size > 0) Hint(android.text.format.Formatter.formatFileSize(ctx, asset.size))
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
