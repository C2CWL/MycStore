package com.c2cwl.mycstore

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.collectLatest

internal val catalogApps = compositionLocalOf<Map<String, FdroidApp>> { emptyMap() }
internal val inspectedPackages = compositionLocalOf<Map<String, String>> { emptyMap() }
internal val iconEpoch = compositionLocalOf { 0 }

@Composable
internal fun SourceIcon(source: Source, side: Int = 48, app: FdroidApp? = catalogApps.current[source.key]) {
    val pkg = source.updatePackage() ?: inspectedPackages.current[source.key]
    AppIcon(app?.name ?: source.fallbackName(), pkg, source, app, side)
}

@Composable
internal fun CatalogIcon(app: FdroidApp, side: Int = 56) {
    AppIcon(app.name, app.packageName, Source(fdroidSourceKey(app.repo.id, app.packageName)), app, side)
}

@Composable
private fun AppIcon(name: String, pkg: String?, source: Source, app: FdroidApp?, side: Int) {
    val context = LocalContext.current.applicationContext
    val epoch = iconEpoch.current
    key(source.key, source.signer, pkg, app?.artwork?.icon, app?.versions?.firstOrNull()?.signers) {
        val bitmap by produceState<Bitmap?>(null, epoch, source.release) {
            StoreImages.iconUpdates(source.key).collectLatest {
                value = StoreImages.icon(context, source, pkg, app)
            }
        }
        val loaded = bitmap
        if (loaded == null) Tile(name, side, seed = pkg ?: name)
        else Image(loaded.asImageBitmap(), contentDescription = null,
            modifier = Modifier.size(side.dp).clip(RoundedCornerShape((side * .25f).dp))
                .background(colors.current.surface).padding((side * .04f).dp))
    }
}

@Composable
internal fun ScreenshotGallery(shots: List<RepoImage>) {
    if (shots.isEmpty()) return
    val p = colors.current
    var selected by rememberSaveable(shots) { mutableIntStateOf(-1) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.semantics { heading() }) { TextLine(p.t("应用截图", "Screenshots"), 17, bold = true) }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(shots.size) { index ->
                Screenshot(shots[index], index, false, Modifier.height(236.dp)
                    .press({ selected = index }, p.t("查看大图", "View full screen"))
                    .clip(RoundedCornerShape(18.dp)).background(p.surface2))
            }
        }
    }
    if (selected in shots.indices) Dialog(
        onDismissRequest = { selected = -1 },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val pager = rememberPagerState(initialPage = selected) { shots.size }
        Column(Modifier.fillMaxSize().background(p.paper).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Button(p.t("关闭", "Close"), icon = 10) { selected = -1 }
                TextLine("${pager.currentPage + 1} / ${shots.size}", 15, p.muted, true)
            }
            HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth().weight(1f)) { page ->
                Screenshot(shots[page], page, true, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun Screenshot(image: RepoImage, index: Int, full: Boolean, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val p = colors.current
    key(image, full) {
        var failed by remember { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        val bitmap by produceState<Bitmap?>(null, retry) {
            failed = false
            value = StoreImages.load(context, image, full)
            failed = value == null
        }
        val loaded = bitmap
        val ratio = if (loaded == null) .5f else (loaded.width.toFloat() / loaded.height).coerceIn(.4f, 1.8f)
        Box(if (full) modifier else modifier.width((236 * ratio).dp), contentAlignment = Alignment.Center) {
            if (loaded != null) Image(loaded.asImageBitmap(),
                p.t("截图 ${index + 1}", "Screenshot ${index + 1}"), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            else if (failed) Button(p.t("重试", "Retry"), icon = 11) { retry++ }
            else StoreIcon(17, p.faint, Modifier.size(32.dp))
        }
    }
}
