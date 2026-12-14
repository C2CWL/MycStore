package com.c2cwl.mycstore

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.Locale

private const val RESULTS_PER_PAGE = 12
private val curatedPackages = listOf(
    "de.danoeh.antennapod", "net.osmand.plus", "com.aurora.store", "com.kunzisoft.keepass.libre",
    "org.schabi.newpipe", "org.tasks", "at.bitfire.davdroid", "io.github.muntashirakon.AppManager"
)

private data class CatalogGroup(val packageName: String, val sources: List<FdroidApp>)

@Composable
internal fun FdroidDiscovery(
    model: StoreModel,
    onOpenSource: (String) -> Unit,
    onDownloads: () -> Unit
) {
    val p = colors.current
    val state by model.fdState.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.loadFdroid() }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var repoId by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var showRepos by rememberSaveable { mutableStateOf(false) }
    var pickedPackage by rememberSaveable { mutableStateOf("") }

    val categories by produceState(emptyList<Pair<String, Int>>(), state.apps, repoId) {
        value = withContext(Dispatchers.Default) {
            val counts = mutableMapOf<String, Int>()
            state.apps.asSequence().filter { repoId.isEmpty() || it.repo.id == repoId }
                .groupBy { it.packageName }.values.forEach { variants ->
                    variants.flatMap { it.categories }.distinct().filter(String::isNotBlank).forEach {
                        counts[it] = (counts[it] ?: 0) + 1
                    }
                }
            counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key to it.value }
        }
    }
    val grouped by produceState<List<CatalogGroup>?>(null, state.apps, repoId, category, query) {
        value = null
        value = withContext(Dispatchers.Default) {
            val terms = fdroidSearchTerms(query)
            state.apps.asSequence()
                .filter { repoId.isEmpty() || it.repo.id == repoId }
                .filter { category.isEmpty() || category in it.categories }
                .filter { matchesFdroidTerms(listOf(it.packageName, it.name, it.summary) + it.categories, terms) }
                .groupBy { it.packageName }.map { (pkg, entries) -> CatalogGroup(pkg, entries) }
                .sortedWith(compareBy<CatalogGroup> { it.sources.first().name.lowercase(Locale.ROOT) }.thenBy { it.packageName })
        }
    }
    val apps = grouped.orEmpty()
    val packagesByName = remember(apps) { apps.associateBy { it.packageName } }
    val isOverview = query.isBlank() && category.isEmpty() && repoId.isEmpty()
    val showCurated = if (isOverview) curatedPackages.mapNotNull(packagesByName::get).take(5) else emptyList()
    val totalPages = fdroidPageCount(apps.size, RESULTS_PER_PAGE)
    val visiblePage = page.coerceIn(0, totalPages - 1)

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (showCurated.isNotEmpty()) {
            Spotlight(p.t("编辑精选", "Featured"), showCurated.map { it.lead(state.selected) }, false) {
                pickedPackage = it.packageName
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Field(p.t("搜索名称、包名或关键词", "Search name, package or keywords"), query, search = true) { query = it.take(160); page = 0 }
            Hint(p.t("只搜索本机缓存，不会向仓库发送搜索内容。", "Searches run locally and are never sent to repositories."))
            if (state.syncing.isNotEmpty()) Hint(p.t("正在同步仓库，可继续浏览已有结果。", "Syncing repositories. Cached results remain available."))
            if (state.errors.isNotEmpty()) Hint(p.t("有仓库同步失败，已缓存的目录仍可浏览。", "Some repositories failed to sync. Existing catalogs are still available."))
            if (repoId.isNotEmpty() || category.isNotEmpty() || query.isNotBlank()) {
                Button(p.t("清除筛选", "Clear filters")) { query = ""; category = ""; repoId = ""; page = 0 }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LazyRow(Modifier.weight(1f).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    StoreFilter(p.t("全部仓库", "All repositories"), repoId.isEmpty(), 2) {
                        repoId = ""; category = ""; page = 0
                    }
                }
                items(state.repos.size, key = { state.repos[it].id }) { index ->
                    val repo = state.repos[index]
                    StoreFilter(repo.name, repoId == repo.id, 14) { repoId = repo.id; category = ""; page = 0 }
                }
            }
            Button(p.t("管理仓库", "Manage repositories"), tint = true, icon = 3) { showRepos = true }
        }
        if (categories.isNotEmpty()) {
            Heading(p.t("分类", "Categories"))
            LazyRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                item { StoreFilter(p.t("全部分类", "All categories"), category.isEmpty(), 2) { category = ""; page = 0 } }
                items(categories.size, key = { categories[it].first }) { index ->
                    val (name, count) = categories[index]
                    StoreFilter("${categoryName(name)} · $count", category == name, categoryIcon(name)) { category = name; page = 0 }
                }
            }
        }
        Heading(if (isOverview) p.t("所有应用", "All apps") else p.t("搜索结果", "Results"))
        when {
            !state.initialized || grouped == null -> Card { Hint(p.t("正在读取本机目录…", "Reading local catalogs…")) }
            state.apps.isEmpty() -> Card {
                if (state.syncing.isNotEmpty()) Hint(p.t("首次目录同步还没完成。", "The first catalog sync is still running."))
                else {
                    Hint(p.t("暂无缓存。选择官方 F-Droid、IzzyOnDroid 或自定义仓库，手动同步后即可离线浏览。",
                        "No cached catalog yet. Sync official F-Droid, IzzyOnDroid or a custom repository to browse offline."))
                    for (repo in state.repos.filter { it.builtIn }) {
                        Row(Modifier.fillMaxWidth().background(p.surface2, RoundedCornerShape(18.dp)).padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            IconBlock(9)
                            Column(Modifier.weight(1f)) {
                                TextLine(repo.name, 15, bold = true)
                                Caption(p.t("内置指纹", "Built-in pin"))
                            }
                            Button(p.t("同步", "Sync"), active = true, icon = 11) { model.syncFdroid(repo) }
                        }
                    }
                    Button(p.t("选择仓库", "Choose repositories")) { showRepos = true }
                }
            }
            apps.isEmpty() -> Card { Hint(p.t("没有符合当前筛选的应用。", "No apps match these filters.")) }
            else -> {
                val from = visiblePage * RESULTS_PER_PAGE
                val to = minOf(from + RESULTS_PER_PAGE, apps.size)
                Hint(p.t("${apps.size} 个应用 · ${from + 1}–$to", "${apps.size} apps · ${from + 1}–$to"))
                ResultPager(visiblePage, totalPages) { page = it }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val columns = when {
                        maxWidth >= 720.dp -> 4
                        maxWidth >= 510.dp -> 3
                        maxWidth >= 270.dp -> 2
                        else -> 1
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (row in apps.subList(from, to).chunked(columns)) {
                            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                for (group in row) key(group.packageName) {
                                    val lead = group.lead(state.selected)
                                    Column(Modifier.weight(1f).fillMaxHeight().press({ pickedPackage = group.packageName },
                                        p.t("来源与版本", "Sources & versions")).panel(24).padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        CatalogIcon(lead)
                                        CompactText(lead.name, 16, 2)
                                        if (lead.summary.isNotBlank()) CompactText(lead.summary, 13, 2)
                                        Spacer(Modifier.weight(1f))
                                        Badge(lead.repo.name)
                                        if (group.sources.size > 1) Caption(p.t("${group.sources.size} 个来源",
                                            "${group.sources.size} sources"), p.tintInk)
                                    }
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                ResultPager(visiblePage, totalPages) { page = it }
            }
        }
    }

    if (showRepos) RepositoryDialog(
        state = state,
        sync = model::syncFdroid,
        add = { model.addFdroidRepo(it.name, it.url, it.fingerprint) },
        remove = { repo ->
            model.removeFdroidRepo(repo)
            if (repoId == repo.id) { repoId = ""; category = ""; page = 0 }
        },
        close = { showRepos = false }
    )
    CatalogSelection(model, state, pickedPackage, { pickedPackage = "" }, onOpenSource, onDownloads)
}

@Composable
internal fun CatalogSelection(
    model: StoreModel, state: FdroidUiState, pickedPackage: String, close: () -> Unit,
    onOpenSource: (String) -> Unit, onDownloads: () -> Unit
) {
    if (pickedPackage.isNotEmpty()) {
        val allSources = remember(state.apps, pickedPackage) { state.apps.filter { it.packageName == pickedPackage } }
        CatalogAppDialog(
            model = model,
            packageName = pickedPackage,
            sources = allSources,
            selected = state.selected[pickedPackage],
            close = close,
            open = { app, version ->
                close()
                if (version == null && state.selected[app.packageName] == fdroidSourceKey(app.repo.id, app.packageName)) {
                    onOpenSource(fdroidSourceKey(app.repo.id, app.packageName))
                } else {
                    model.selectFdroid(app, version, download = version != null) { key ->
                        if (version == null) onOpenSource(key) else onDownloads()
                    }
                }
            }
        )
    }
}

@Composable
internal fun RepositoryDialog(
    state: FdroidUiState,
    sync: (FdroidRepo) -> Unit,
    add: (FdroidRepoInput) -> Unit,
    remove: (FdroidRepo) -> Unit,
    close: () -> Unit
) {
    val p = colors.current
    var editing by remember { mutableStateOf(false) }
    var showRecommended by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var recommendation by remember { mutableStateOf<RecommendedRepo?>(null) }
    val addedUrls = remember(state.repos) { AddedRepoUrls(state.repos) }
    var removeId by remember { mutableStateOf("") }
    val removeRepo = state.repos.firstOrNull { it.id == removeId && !it.builtIn }
    if (editing) {
        CatalogDialog({ editing = false }) {
            item { RepositoryForm(add, close = { editing = false }) }
        }
        return
    }
    CatalogDialog(close) {
        if (removeRepo == null) item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Heading(p.t("管理 F-Droid 仓库", "Manage F-Droid repositories"))
                Segments(listOf(p.t("我的仓库", "My repositories"), p.t("推荐仓库", "Recommended")),
                    if (showRecommended) 1 else 0) { showRecommended = it == 1 }
            }
        }
        when {
            removeRepo != null -> item {
                Card {
                    Heading(p.t("移除该仓库？", "Remove this repository?"))
                    Hint(removeRepo.name)
                    Hint(p.t("移除后会清除目录缓存，不会卸载应用。仍有订阅时需先移除该仓库的订阅。",
                        "Removing clears the catalog cache, not installed apps. Remove subscriptions to this repository first if any are still active."))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(p.t("确认移除", "Confirm remove"), danger = true) { remove(removeRepo); removeId = "" }
                        Button(p.t("保留", "Keep")) { removeId = "" }
                    }
                }
            }
            showRecommended -> {
                val term = query.trim()
                val matches = recommendedRepos.filter { it.name.contains(term, ignoreCase = true) }
                item {
                    Hint(p.t("仓库由各项目或社区维护。添加后，请到「我的仓库」手动同步目录。",
                        "Projects and communities maintain these repositories. After adding one, sync it in My repositories."))
                }
                item {
                    Field(p.t("按仓库名称搜索", "Search by repository name"), query, search = true) { query = it.take(100) }
                }
                if (matches.isEmpty()) item { Hint(p.t("没有匹配的仓库。", "No matching repositories.")) }
                items(matches.size, key = { matches[it].url }) { index ->
                    val repo = matches[index]
                    RecommendedRepoCard(repo, repo.url in addedUrls) { recommendation = repo }
                }
            }
            else -> {
                item {
                    Hint(p.t("官方 F-Droid 和 IzzyOnDroid 已内置签名指纹。需要时手动同步，离线时保留目录。",
                        "Official F-Droid and IzzyOnDroid have built-in signing pins. Sync manually; catalogs remain available offline."))
                }
                item {
                    Button(p.t("添加自定义仓库", "Add custom repository"), tint = true, icon = 7) { editing = true }
                }
                items(state.repos.size, key = { state.repos[it].id }) { index ->
                    val repo = state.repos[index]
                    Column(Modifier.fillMaxWidth().background(p.surface2, RoundedCornerShape(20.dp)).padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        TextLine(repo.name, 17, bold = true)
                        if (repo.builtIn) Chip(p.t("内置指纹", "Built-in pin"), Tone.Ok)
                        SelectionContainer { Hint(repo.url) }
                        val timestamp = state.timestamps[repo.id]
                        if (timestamp != null && timestamp > 0) Hint(p.t("上次成功同步", "Last successful sync") + " · " + date(timestamp))
                        else Hint(p.t("尚未同步", "Not synced yet"))
                        if (repo.id in state.syncing) Chip(p.t("正在同步", "Syncing"), Tone.Warn)
                        state.errors[repo.id]?.let { error -> TextLine(catalogError(error), 14, p.danger) }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (repo.id !in state.syncing) Button(p.t("同步目录", "Sync catalog"), tint = true, icon = 11) { sync(repo) }
                            if (!repo.builtIn && repo.id !in state.syncing) Button(p.t("移除仓库", "Remove repository"), danger = true) { removeId = repo.id }
                        }
                    }
                }
            }
        }
        item { Button(p.t("关闭", "Close"), Modifier.fillMaxWidth(), click = close) }
    }
    recommendation?.let { repo ->
        val cancel = { recommendation = null }
        CatalogDialog(cancel) {
            item { RepositoryForm(add, cancel, repo) }
        }
    }
}

@Composable
private fun RecommendedRepoCard(repo: RecommendedRepo, added: Boolean, add: () -> Unit) {
    val p = colors.current
    val context = LocalContext.current.applicationContext
    val bitmap by produceState<Bitmap?>(null, repo.icon) {
        value = repo.icon?.let { StoreImages.load(context, it) }
    }
    Row(Modifier.fillMaxWidth().background(p.surface2, RoundedCornerShape(20.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val loaded = bitmap
        if (loaded == null) Tile(repo.name, 48)
        else Image(loaded.asImageBitmap(), contentDescription = null,
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(p.surface).padding(2.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TextLine(repo.name, 16, bold = true)
            Hint(p.t(repo.descriptionZh, repo.descriptionEn))
        }
        if (added) Chip(p.t("已添加", "Added"), Tone.Ok)
        else Button(p.t("添加", "Add"), tint = true, click = add)
    }
}

@Composable
internal fun RepositoryForm(
    add: (FdroidRepoInput) -> Unit, close: () -> Unit, recommendation: RecommendedRepo? = null
) {
    val p = colors.current
    var name by remember { mutableStateOf(recommendation?.name.orEmpty()) }
    var address by remember { mutableStateOf(recommendation?.url.orEmpty()) }
    var fingerprint by remember { mutableStateOf(recommendation?.fingerprint.orEmpty()) }
    var review by remember {
        mutableStateOf(recommendation?.let { reviewFdroidRepo(it.name, it.url, it.fingerprint) })
    }
    var invalid by remember { mutableStateOf(recommendation != null && review == null) }
    val pending = review
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (pending != null) {
            Heading(p.t("核对仓库签名指纹", "Review repository fingerprint"))
            Hint(p.t("请从仓库维护者的可信渠道独立核对 SHA-256 指纹。确认后只添加此仓库，不会自动同步。",
                "Verify this SHA-256 fingerprint independently with the repository maintainer. Confirming adds the repository without syncing it."))
            Card {
                TextLine(pending.name, 17, bold = true)
                SelectionContainer { Hint(pending.url + "\n\n" + pending.fingerprint) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(p.t("确认指纹并添加", "Confirm fingerprint & add"), active = true) {
                        add(pending)
                        close()
                    }
                    if (recommendation == null) Button(p.t("返回修改", "Edit")) { review = null }
                    else Button(p.t("取消", "Cancel"), click = close)
                }
            }
        } else {
            Field(p.t("仓库名称", "Repository name"), name) { name = it.take(100); invalid = false }
            Field(p.t("HTTPS 仓库地址", "HTTPS repository URL"), address) { address = it.take(2048); invalid = false }
            Field(p.t("仓库签名证书 SHA-256 指纹", "Repository signing certificate SHA-256 fingerprint"), fingerprint) {
                fingerprint = it.take(192); invalid = false
            }
            if (invalid) TextLine(p.t("请填写名称、无凭据或参数的 HTTPS 地址，以及完整的 SHA-256 指纹。",
                "Enter a name, an HTTPS URL with no credentials or parameters, and a full SHA-256 fingerprint."), 14, p.danger)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(p.t("核对指纹", "Review fingerprint"), active = true) {
                    review = reviewFdroidRepo(name, address, fingerprint)
                    invalid = review == null
                }
                Button(p.t("取消", "Cancel")) { close() }
            }
        }
    }
}

private data class VersionKey(val code: Long, val path: String, val sha256: String)

@Composable
private fun CatalogAppDialog(
    model: StoreModel,
    packageName: String,
    sources: List<FdroidApp>,
    selected: String?,
    close: () -> Unit,
    open: (FdroidApp, FdroidVersion?) -> Unit
) {
    val p = colors.current
    var repoId by remember(packageName) { mutableStateOf("") }
    var pendingSource by remember(packageName) { mutableStateOf(false) }
    var pendingVersion by remember(packageName) { mutableStateOf<VersionKey?>(null) }
    var visibleVersions by remember(packageName, repoId) { mutableIntStateOf(12) }
    val chosen = sources.firstOrNull { it.repo.id == repoId }
    val prefs by model.prefs.collectAsStateWithLifecycle(androidx.datastore.preferences.core.emptyPreferences())
    val subscriptions by model.sources.collectAsStateWithLifecycle(emptyList())
    val sourceKey = chosen?.let { fdroidSourceKey(it.repo.id, packageName) }
    val policy = sourceKey?.let { key -> prefs.policyFor(key, subscriptions.firstOrNull { it.key == key }) }
    val versions = remember(chosen?.versions, policy) {
        chosen?.versions.orEmpty().filter { policy?.visible(it.preview) == true }
            .sortedWith(compareByDescending<FdroidVersion> { it.code }.thenBy { it.path })
    }
    val pending = pendingVersion?.let { key ->
        versions.find { it.code == key.code && it.path == key.path && it.sha256 == key.sha256 }
    }
    val back: () -> Unit = {
        when {
            pendingSource || pendingVersion != null -> { pendingSource = false; pendingVersion = null }
            repoId.isNotEmpty() -> repoId = ""
            else -> close()
        }
    }
    CatalogDialog(back) {
        item {
            val app = chosen ?: sources.firstOrNull { fdroidSourceKey(it.repo.id, packageName) == selected }
                ?: sources.firstOrNull()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (app != null) CatalogIcon(app, 68)
                Column(Modifier.weight(1f)) {
                    Heading(app?.name ?: packageName)
                    if (app?.name != packageName) Hint(packageName)
                    app?.author?.let { Hint(it) }
                }
            }
        }
        if (sources.isEmpty()) item { Hint(p.t("该应用已不在目录中。", "This app is no longer in the catalog.")) }
        else if (chosen == null) {
            if (selected != null && sources.none { fdroidSourceKey(it.repo.id, it.packageName) == selected }) {
                item { Hint(p.t("当前使用的来源不在此目录中。只有确认后才会切换来源。",
                    "The current source is outside this catalog. It changes only after you confirm.")) }
            }
            items(sources.size, key = { sources[it].repo.id }) { index ->
                val app = sources[index]
                Card {
                    TextLine(app.repo.name, 17, bold = true)
                    if (selected == fdroidSourceKey(app.repo.id, app.packageName)) {
                        StoreStatus(p.t("当前来源", "Current source"), danger = false)
                    }
                    if (app.summary.isNotBlank()) CompactText(app.summary, 14, 3)
                    Button(p.t("查看此来源的版本", "View versions from this source")) { repoId = app.repo.id }
                }
            }
        } else if (pendingSource || pendingVersion != null) {
            item {
                Card {
                    val versionRequested = pendingVersion != null
                    Heading(if (versionRequested) p.t("确认版本和来源", "Confirm version & source") else p.t("确认来源", "Confirm source"))
                    TextLine(chosen.repo.name, bold = true)
                    Hint(p.t("原来源的订阅不会被删除。切换前请核对来源及签名；不兼容或签名不符的安装包会被阻止。",
                        "Your old subscription is kept. Check the source and signer; incompatible or mismatched APKs are blocked."))
                    if (pending != null) {
                        TextLine(pending.name + " · " + pending.code, bold = true)
                        SelectionContainer {
                            Hint(p.t("安装包 SHA-256", "APK SHA-256") + "\n" + pending.sha256 + "\n\n" +
                                p.t("签名证书 SHA-256", "Signing certificate SHA-256") + "\n" + pending.signers.joinToString("\n"))
                        }
                    }
                    if (versionRequested && (pending == null || !fdroidCompatible(pending))) {
                        Hint(p.t("此版本已不可用或不兼容。请返回重新选择。",
                            "This version is no longer available or compatible. Go back to choose again."))
                    } else {
                        Button(if (versionRequested) p.t("选择此来源并下载", "Use source & download") else p.t("确认使用此来源", "Confirm source"), active = true) {
                            open(chosen, pending)
                        }
                    }
                }
            }
        } else {
            item {
                Card {
                    TextLine(chosen.repo.name, 17, bold = true)
                    if (selected == fdroidSourceKey(chosen.repo.id, chosen.packageName)) {
                        StoreStatus(p.t("当前来源", "Current source"), danger = false)
                        Button(p.t("查看订阅详情", "Open subscription")) { open(chosen, null) }
                    } else Button(p.t("使用此来源", "Use this source")) { pendingSource = true }
                    Hint(p.t("选择具体版本可预览并确认下载。", "Choose a specific version to review and confirm its download."))
                }
            }
            if (chosen.artwork.screenshots.isNotEmpty()) item { ScreenshotGallery(chosen.artwork.screenshots) }
            if (versions.isEmpty()) item { Hint(p.t("此来源没有可展示的安装包版本。", "This source has no APK versions to show.")) }
            items(minOf(visibleVersions, versions.size)) { index ->
                val version = versions[index]
                val compatible = fdroidCompatible(version)
                val context = LocalContext.current
                Card {
                    if (version.preview) Chip(p.t("预发布", "Preview"), Tone.Warn)
                    TextLine(version.name.ifBlank { version.code.toString() }, 17, bold = true)
                    Hint(p.t("版本号", "Version code") + " ${version.code} · " + Formatter.formatFileSize(context, version.size))
                    if (version.minSdk > 0) Hint("Android API ${version.minSdk}" + (version.maxSdk?.let { "–$it" } ?: "+"))
                    else version.maxSdk?.let { Hint("Android API ≤ $it") }
                    if (version.abis.isNotEmpty()) Hint(version.abis.joinToString(", "))
                    if (version.notes.isNotBlank()) CompactText(version.notes.take(400), 14, 3)
                    if (!compatible) TextLine(p.t("与此设备不兼容", "Not compatible with this device"), 14, p.danger)
                    else Button(p.t("选择此版本", "Choose version")) {
                        pendingVersion = VersionKey(version.code, version.path, version.sha256)
                    }
                }
            }
            if (visibleVersions < versions.size) item {
                Button(p.t("显示更多版本", "Show more versions")) { visibleVersions += 12 }
            }
        }
        item { Button(if (repoId.isNotEmpty()) p.t("返回", "Back") else p.t("关闭", "Close"), Modifier.fillMaxWidth(), click = back) }
    }
}

@Composable
internal fun CatalogDialog(back: () -> Unit, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    val p = colors.current
    val maxHeight = (LocalConfiguration.current.screenHeightDp * .84f).coerceAtLeast(200f).dp
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.matchParentSize().clickable(onClick = back).clearAndSetSemantics { })
            val entrance = remember { Animatable(0f) }
            LaunchedEffect(Unit) { entrance.animateTo(1f, tween(210)) }
            Column(Modifier.graphicsLayer { translationY = size.height * (1f - entrance.value) }
                .widthIn(max = 600.dp).fillMaxWidth().heightIn(max = maxHeight)
                .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).background(p.surface)
                .navigationBarsPadding().padding(horizontal = 18.dp)) {
                Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp)
                    .size(42.dp, 5.dp).background(p.hairline, RoundedCornerShape(3.dp)))
                LazyColumn(contentPadding = PaddingValues(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
            }
        }
    }
}

@Composable
private fun ResultPager(page: Int, pages: Int, go: (Int) -> Unit) {
    if (pages <= 1) return
    val p = colors.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically) {
        if (page > 0) Button(p.t("上一页", "Previous")) { go(page - 1) }
        Hint("${page + 1} / $pages")
        if (page + 1 < pages) Button(p.t("下一页", "Next")) { go(page + 1) }
    }
}

@Composable
private fun Heading(title: String) {
    Box(Modifier.semantics { heading() }) { TextLine(title, 17, bold = true) }
}

@Composable
private fun CompactText(text: String, size: Int, lines: Int) {
    val p = colors.current
    BasicText(text, maxLines = lines, overflow = TextOverflow.Ellipsis,
        style = TextStyle(color = if (size >= 16) p.ink else p.muted, fontSize = size.sp, lineHeight = (size + 6).sp,
            fontWeight = if (size >= 16) FontWeight.Bold else FontWeight.Normal))
}

@Composable
private fun categoryName(name: String): String {
    val p = colors.current
    return when (name.lowercase(Locale.ROOT)) {
        "connectivity" -> p.t("网络连接", name)
        "development" -> p.t("开发", name)
        "games" -> p.t("游戏", name)
        "graphics" -> p.t("图形", name)
        "internet" -> p.t("互联网", name)
        "money" -> p.t("财务", name)
        "multimedia" -> p.t("多媒体", name)
        "navigation" -> p.t("导航", name)
        "phone & sms" -> p.t("电话与短信", name)
        "reading" -> p.t("阅读", name)
        "science & education" -> p.t("科学与教育", name)
        "security" -> p.t("安全", name)
        "sports & health" -> p.t("运动与健康", name)
        "system" -> p.t("系统", name)
        "theming" -> p.t("主题", name)
        "time" -> p.t("时间管理", name)
        "writing" -> p.t("写作", name)
        else -> name
    }
}

@Composable
private fun catalogError(code: String): String {
    val p = colors.current
    return when (code) {
        "signer", "signature", "untrusted", "pin" -> p.t("仓库签名不匹配，未更新目录。", "Repository signature mismatch. Catalog was not updated.")
        "hash" -> p.t("目录摘要不符，未更新缓存。", "Catalog digest mismatch. Cache was not updated.")
        "network" -> p.t("网络连接失败。", "Network connection failed.")
        "space", "size", "invalid", "redirect", "limit" -> p.label(code)
        else -> p.t("同步失败，未替换现有目录。", "Sync failed. The saved catalog was not replaced.")
    }
}

private fun CatalogGroup.lead(selected: Map<String, String>) =
    sources.firstOrNull { fdroidSourceKey(it.repo.id, packageName) == selected[packageName] } ?: sources.first()

private fun categoryIcon(name: String) = when (name.lowercase(Locale.ROOT)) {
    "internet", "connectivity" -> 14
    "graphics", "multimedia", "theming" -> 17
    "navigation" -> 1
    "security" -> 9
    "time" -> 18
    "system", "development" -> 3
    "sports & health", "games" -> 13
    else -> 2
}

@Composable
internal fun Spotlight(title: String, apps: List<FdroidApp>, dated: Boolean, open: (FdroidApp) -> Unit) {
    if (apps.isEmpty()) return
    val p = colors.current
    val pager = rememberPagerState { apps.size }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Heading(title)
            if (apps.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(apps.size) { index ->
                    val on = index == pager.currentPage
                    Box(Modifier.size(if (on) 16.dp else 5.dp, 5.dp)
                        .background(if (on) p.accent else p.faint.copy(alpha = .45f), RoundedCornerShape(4.dp)))
                }
            }
        }
        HorizontalPager(state = pager, pageSpacing = 12.dp, key = { apps[it].packageName },
            contentPadding = PaddingValues(end = if (apps.size == 1) 0.dp else 28.dp)) { index ->
            val app = apps[index]
            val shades = tileColors(app.packageName)
            Column(Modifier.fillMaxWidth()
                .press({ open(app) }, p.t("查看来源与版本", "View sources and versions"))
                .clip(RoundedCornerShape(26.dp))
                .background(Brush.linearGradient(listOf(p.hero1, shades.last())))
                .drawBehind {
                    drawCircle(Color.White.copy(alpha = .06f), size.height * .8f, Offset(size.width, 0f))
                    drawCircle(Color.White.copy(alpha = .06f), size.height * .46f, Offset(size.width * .88f, size.height * .27f))
                }.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    CatalogIcon(app, 68)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        BasicText(app.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = TextStyle(color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold))
                        Caption(app.repo.name, Color.White.copy(alpha = .85f))
                    }
                }
                if (app.summary.isNotBlank()) BasicText(app.summary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = Color.White, fontSize = 14.sp, lineHeight = 20.sp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (dated) app.lastUpdated?.let {
                        Caption(formatReleaseTime(it, ZoneId.systemDefault(), true), Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    TextLine(p.t("查看应用  ›", "View app  ›"), 13, Color.White, true)
                }
            }
        }
    }
}
