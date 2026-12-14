package com.c2cwl.mycstore

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

internal data class InfoLinks(val website: String? = null, val issues: String? = null)

internal fun infoLinks(kind: String, address: String, website: String?, issueTracker: String?): InfoLinks {
    fun safe(url: String?) = url?.takeIf { it.length <= 1024 }?.let { runCatching { secureUrl(it).toString() }.getOrNull() }
    return when (kind) {
        "GitHub", "GitLab", "Codeberg" -> {
            val path = runCatching { sourceKey(kind, address, false).address() }.getOrNull() ?: return InfoLinks()
            val host = if (kind == "Codeberg") "codeberg.org" else "${kind.lowercase()}.com"
            val repo = "https://$host/$path"
            InfoLinks(repo, repo + if (kind == "GitLab") "/-/issues" else "/issues")
        }
        "F-Droid", FDROID_REPO_KIND, "IzzyOnDroid" -> InfoLinks(safe(website), safe(issueTracker))
        else -> InfoLinks()
    }
}

@Composable
internal fun DetailInfo(
    model: StoreModel, source: Source, app: FdroidApp?, trusted: Boolean, wrongSigner: Boolean,
    installed: Boolean, changelog: (() -> Unit)?
) {
    val p = colors.current
    val context = LocalContext.current
    val kind = source.key.substringBefore('|')
    val links = remember(source.key, app) { infoLinks(kind, source.key.address(), app?.webSite, app?.issueTracker) }
    var certificate by remember(source.key) { mutableStateOf(false) }
    fun open(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(secureUrl(url).toString())))
        } catch (_: Exception) {
            model.message.value = p.t("无法打开链接，请检查浏览器。", "Couldn't open link. Check your browser.")
        }
    }
    if (app != null && app.summary.isNotBlank()) Card {
        TextLine(p.t("应用介绍", "About this app"), 17, bold = true)
        TextLine(app.summary, 15)
    }
    if (links.website == null && links.issues == null && changelog == null && !trusted) return
    Column(Modifier.fillMaxWidth().panel().padding(horizontal = 15.dp, vertical = 5.dp)) {
        links.website?.let { url ->
            InfoRow(14, p.t("网站", "Website"), url.removePrefix("https://"), external = true) { open(url) }
        }
        links.issues?.let { url ->
            if (links.website != null) InfoDivider()
            InfoRow(12, p.t("问题追踪器", "Issue tracker"), url.removePrefix("https://"), external = true) { open(url) }
        }
        val hasLinks = links.website != null || links.issues != null
        if (changelog != null) {
            if (hasLinks) InfoDivider()
            InfoRow(11, p.t("更新日志", "Changelog"), p.t("在应用内查看，可翻译", "Read and translate in the app"), click = changelog)
        }
        if (trusted) {
            if (hasLinks || changelog != null) InfoDivider()
            InfoRow(9, p.t("签名证书", "Signing certificate"), when {
                wrongSigner -> p.t("不匹配：已安装的应用使用其他证书签名", "Mismatch · installed app uses another certificate")
                installed -> p.t("匹配：已安装的应用使用此证书签名", "Match · installed app uses this certificate")
                else -> p.t("安装后将与应用比对", "Will compare after installation")
            }, danger = wrongSigner) { certificate = true }
        }
    }
    if (certificate) CatalogDialog({ certificate = false }) {
        item { TextLine(p.t("签名证书", "Signing certificate") + " SHA-256", 19, bold = true) }
        item { SelectionContainer { Mono(source.signer) } }
        item { Button(p.t("关闭", "Close"), Modifier.fillMaxWidth()) { certificate = false } }
    }
}

@Composable
private fun InfoDivider() {
    Box(Modifier.fillMaxWidth().padding(start = 44.dp).height(1.dp).background(colors.current.hairline))
}

@Composable
private fun InfoRow(icon: Int, title: String, subtitle: String, external: Boolean = false,
                    danger: Boolean = false, click: (() -> Unit)?) {
    val p = colors.current
    Row(Modifier.fillMaxWidth().then(if (click == null) Modifier else Modifier.press(click))
        .heightIn(min = 60.dp).padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        IconBlock(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            TextLine(title, 15, bold = true)
            if (external) Caption(subtitle) else TextLine(subtitle, 13, if (danger) p.danger else p.muted)
        }
        if (click != null) TextLine(if (external) "↗" else "›", 20, p.faint)
    }
}
