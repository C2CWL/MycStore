package com.c2cwl.mycstore

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class Palette(val dark: Boolean, val zh: Boolean) {
    val paper = if (dark) Color(0xFF0D1112) else Color(0xFFF4F3EE)
    val surface = if (dark) Color(0xFF171C1E) else Color(0xFFFFFFFF)
    val surface2 = if (dark) Color(0xFF1F2527) else Color(0xFFF0EFE9)
    val ink = if (dark) Color(0xFFEDF1F0) else Color(0xFF15181C)
    val muted = if (dark) Color(0xFFA3ADAD) else Color(0xFF5C6470)
    val faint = if (dark) Color(0xFF76807F) else Color(0xFF8A919B)
    val hairline = if (dark) Color(0xFF262D2F) else Color(0xFFE6E4DC)
    val accent = if (dark) Color(0xFF5FD6C0) else Color(0xFF0B7A6E)
    val accent2 = if (dark) Color(0xFF38B8A3) else Color(0xFF14A38F)
    val tint = if (dark) Color(0xFF16332F) else Color(0xFFDDF1EC)
    val tintInk = if (dark) Color(0xFF8FE8D6) else Color(0xFF075C53)
    val warn = if (dark) Color(0xFFF0B656) else Color(0xFFB7791F)
    val warnBg = if (dark) Color(0xFF352A12) else Color(0xFFFBEFD5)
    val danger = if (dark) Color(0xFFFF8F86) else Color(0xFFC0392F)
    val dangerBg = if (dark) Color(0xFF3A1E1C) else Color(0xFFFBE4E1)
    val ok = if (dark) Color(0xFF6FDBA3) else Color(0xFF1E8E5A)
    val okBg = if (dark) Color(0xFF143324) else Color(0xFFDDF3E7)
    val hero1 = if (dark) Color(0xFF0F3A3A) else Color(0xFF0C2B2D)
    val hero2 = if (dark) Color(0xFF1B7A6C) else Color(0xFF0F5A52)
    val btnInk = if (dark) Color(0xFF06312B) else Color(0xFFFFFFFF)
    val track = hairline
    fun t(cn: String, en: String) = if (zh) cn else en
    fun label(key: String) = when (key) {
        "saved" -> t("已保存", "Saved")
        "checking" -> t("已安排检查，联网后执行", "Scheduled · waiting for network if offline")
        "busy" -> t("已有任务、版本被忽略或变体不符", "Active task, ignored tag or variant mismatch")
        "none" -> t("没有可排队的已绑定变体", "No eligible bound variants")
        "queued" -> t("已排队，联网后下载", "Queued · requires network")
        "running" -> t("下载与校验", "Downloading & verifying")
        "retry" -> t("等待自动重试", "Retry scheduled")
        "paused" -> t("已暂停", "Paused")
        "failed" -> t("失败", "Failed")
        "ready" -> t("已校验", "Checked")
        "upgrade" -> t("可升级", "Update available")
        "absent" -> t("未安装", "Not installed")
        "unknown" -> t("安装状态未知（包可见性受限）", "Unknown · visibility restricted")
        "current" -> t("已安装相同版本号", "Same version code installed")
        "permission" -> t("请授权后再点安装", "Grant permission and tap install again")
        "fallback" -> t("Shizuku 未就绪，已改用系统安装器", "Shizuku unavailable · using system installer")
        "service" -> t("Shizuku 未就绪", "Shizuku unavailable")
        "install" -> t("安装失败", "Installation failed")
        "ignored" -> t("已忽略", "Ignored")
        "network" -> t("网络或文件读写失败", "Network or file error")
        "limit" -> t("请求限流，稍后重试", "Rate limited · try later")
        "vault" -> t("凭据不可用，请重新保存", "Credential unavailable · save again")
        "redirect" -> t("未信任的重定向", "Untrusted redirect")
        "range" -> t("服务器返回的分段无效", "Invalid byte range")
        "size" -> t("大小未知、超限或不匹配", "Unknown, excessive or mismatched length")
        "repo_missing" -> t("仓库未配置，请重新添加并验证指纹", "Repository not configured · add it with a verified fingerprint")
        "repo_app" -> t("签名目录中未找到此应用", "App not found in the verified catalogue")
        "repo_variant" -> t("没有匹配此设备和签名的版本", "No compatible APK for this device and signing key")
        "repo_changed" -> t("仓库目录已变化，请重新选择版本", "Catalogue changed · select the version again")
        "repo_in_use" -> t("此仓库仍有订阅，先在应用详情移除对应订阅", "Remove subscriptions from this repository before deleting it")
        "repo_update_first" -> t("先检查更新，获取已签名的安装包信息", "Check for updates to load signed APK metadata")
        "repo_added" -> t("仓库已保存，同步后才能使用", "Repository saved · sync it before use")
        "repo_synced" -> t("签名目录已同步", "Verified catalogue synced")
        "source_selected" -> t("已选定更新来源", "Update source selected")
        "inactive_source" -> t("先在详情中选择这个更新来源", "Choose this update source in app details first")
        "space" -> t("可用空间不足", "Not enough storage")
        "hash" -> t("摘要不符，已阻止", "Digest mismatch · blocked")
        "package" -> t("包名或变体不符，已阻止", "Package or variant mismatch · blocked")
        "signer" -> t("证书缺失或不符，已阻止", "Missing or different signer · blocked")
        "downgrade" -> t("已阻止降级", "Downgrade blocked")
        "invalid" -> t("无法处理，请核对输入、发布记录或文件", "Check input, release or file")
        else -> key
    }
}
val colors = staticCompositionLocalOf<Palette> { error("No palette") }
@Composable fun TextLine(text: String, size: Int = 16, color: Color = colors.current.ink, bold: Boolean = false) {
    BasicText(text, style = TextStyle(color = color, fontSize = size.sp, lineHeight = (size + 5).sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
}
@Composable fun Hint(text: String) = TextLine(text, 13, colors.current.muted)

@Composable
internal fun Modifier.panel(radius: Int = 22, fill: Color = colors.current.surface): Modifier {
    val shape = RoundedCornerShape(radius.dp)
    return shadow(4.dp, shape).background(fill, shape)
}

@Composable
internal fun Modifier.press(click: () -> Unit, label: String? = null, enabled: Boolean = true): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .975f else 1f, label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(source, LocalIndication.current, enabled = enabled, role = Role.Button, onClickLabel = label, onClick = click)
}

@Composable fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().panel().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp), content = content)
}

@Composable fun Button(label: String, modifier: Modifier = Modifier, danger: Boolean = false,
                       active: Boolean = false, tint: Boolean = false, icon: Int? = null,
                       enabled: Boolean = true, click: () -> Unit) {
    val p = colors.current
    val color = when { !enabled -> p.muted; danger -> p.danger; active -> p.btnInk; tint -> p.tintInk; else -> p.ink }
    val fill = when {
        !enabled -> SolidColor(p.surface2)
        danger -> SolidColor(p.dangerBg)
        active -> Brush.linearGradient(listOf(p.accent, p.accent2))
        tint -> SolidColor(p.tint)
        else -> SolidColor(p.surface2)
    }
    Row(modifier.press(click, enabled = enabled).clip(RoundedCornerShape(24.dp)).background(fill)
        .heightIn(min = 48.dp).widthIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) StoreIcon(icon, color, Modifier.size(18.dp))
        BasicText(label, style = TextStyle(fontSize = 14.sp, color = color, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center))
    }
}

@Composable fun Field(label: String, value: String, secret: Boolean = false, search: Boolean = false, change: (String) -> Unit) {
    val p = colors.current
    val shape = RoundedCornerShape(17.dp)
    if (!search && value.isNotEmpty()) Hint(label)
    BasicTextField(value, change, Modifier.fillMaxWidth().clip(shape).background(p.surface).border(1.dp, p.hairline, shape)
        .semantics { contentDescription = label }.heightIn(min = 50.dp).padding(13.dp),
        singleLine = true, textStyle = TextStyle(color = p.ink, fontSize = 15.sp), cursorBrush = SolidColor(p.accent),
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        decorationBox = { inner ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (search) StoreIcon(8, p.faint, Modifier.size(19.dp))
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) TextLine(label, 14, p.muted)
                    inner()
                }
            }
        })
}

@Composable
internal fun Segments(labels: List<String>, selected: Int, choose: (Int) -> Unit) {
    val p = colors.current
    Row(Modifier.fillMaxWidth().background(p.surface2, RoundedCornerShape(16.dp)).padding(4.dp).selectableGroup()) {
        labels.forEachIndexed { index, label ->
            val on = index == selected
            val shape = RoundedCornerShape(12.dp)
            Box(Modifier.weight(1f).then(if (on) Modifier.shadow(3.dp, shape).background(p.surface) else Modifier.clip(shape))
                .selectable(on, role = Role.RadioButton) { choose(index) }.heightIn(min = 48.dp).padding(4.dp),
                contentAlignment = Alignment.Center) {
                BasicText(label, style = TextStyle(color = if (on) p.ink else p.muted,
                    fontSize = 13.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center))
            }
        }
    }
}

internal enum class Tone { Ok, Warn, Bad, Accent, Mute }

@Composable
internal fun Chip(label: String, tone: Tone = Tone.Accent, dot: Color? = null) {
    val p = colors.current
    val (bg, ink) = when (tone) {
        Tone.Ok -> p.okBg to p.ok
        Tone.Warn -> p.warnBg to p.warn
        Tone.Bad -> p.dangerBg to p.danger
        Tone.Accent -> p.tint to p.tintInk
        Tone.Mute -> p.surface2 to p.muted
    }
    Row(Modifier.background(bg, RoundedCornerShape(9.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (dot != null) Box(Modifier.size(6.dp).background(dot, RoundedCornerShape(3.dp)))
        TextLine(label, 12, ink, true)
    }
}

@Composable
internal fun Badge(name: String) {
    Chip(name, Tone.Mute, when (name) {
        "GitHub" -> Color(0xFF6E7781)
        "F-Droid" -> Color(0xFF1976D2)
        "IzzyOnDroid" -> Color(0xFF2E8B57)
        "GitLab" -> Color(0xFFE24329)
        "Codeberg" -> Color(0xFF2185D0)
        "JSON" -> Color(0xFF7956CD)
        else -> colors.current.accent
    })
}

private val gradients = listOf(
    listOf(Color(0xFFC04A36), Color(0xFF962348)), listOf(Color(0xFF3968C5), Color(0xFF343698)),
    listOf(Color(0xFF087D70), Color(0xFF07534C)), listOf(Color(0xFF8650BD), Color(0xFF522BAD)),
    listOf(Color(0xFFA76410), Color(0xFF8D3A1D)), listOf(Color(0xFF197198), Color(0xFF134A87)),
    listOf(Color(0xFFB64176), Color(0xFF8B2459))
)
internal fun tileColors(seed: String) = gradients[avatarIndex(seed, gradients.size)]

@Composable
internal fun Tile(name: String, side: Int = 46, logo: Boolean = false, seed: String = name) {
    val p = colors.current
    val colors = if (logo) listOf(p.accent2, p.accent) else tileColors(seed)
    Box(Modifier.size(side.dp).shadow(3.dp, RoundedCornerShape((side * .3f).dp))
        .background(Brush.linearGradient(colors)).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        if (logo) StoreIcon(6, p.btnInk, Modifier.size(24.dp))
        else TextLine(avatarLetters(name), side * 2 / 5, Color.White, true)
    }
}

@Composable
internal fun Mono(text: String) {
    val p = colors.current
    BasicText(text, Modifier.fillMaxWidth().background(p.surface2, RoundedCornerShape(12.dp)).padding(10.dp),
        style = TextStyle(color = p.muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp))
}

@Composable
internal fun Caption(text: String, color: Color = colors.current.muted) {
    BasicText(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = color, fontSize = 12.sp))
}
