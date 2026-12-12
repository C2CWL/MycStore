package com.c2cwl.mycstore

import androidx.compose.foundation.*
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

class Palette(dark: Boolean, val zh: Boolean) {
    val paper = if (dark) Color(0xFF101114) else Color(0xFFF3F4F8)
    val surface = if (dark) Color(0xFF1D1F24) else Color.White
    val ink = if (dark) Color.White else Color(0xFF17191F)
    val accent = if (dark) Color(0xFF98BCFF) else Color(0xFF134DAF)
    val muted = ink.copy(alpha = .73f)
    val track = if (dark) Color(0xFF363942) else Color(0xFFE6E9F0)
    val hairline = if (dark) Color(0xFF343740) else Color(0xFFE2E5EC)
    val danger = if (dark) Color(0xFFFFAAA9) else Color(0xFFAA2330)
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
    BasicText(text, style = TextStyle(color = color, fontSize = size.sp, lineHeight = (size + 7).sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal))
}
@Composable fun Hint(text: String) = TextLine(text, 14, colors.current.muted)
@Composable fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(colors.current.surface)
        .padding(17.dp), verticalArrangement = Arrangement.spacedBy(9.dp), content = content)
}
@Composable fun Button(label: String, modifier: Modifier = Modifier, danger: Boolean = false,
                       active: Boolean = false, click: () -> Unit) {
    val p = colors.current
    val color = if (danger) p.danger else p.accent
    Box(modifier.clip(RoundedCornerShape(17.dp)).background(color.copy(alpha = if (active) .21f else .08f))
        .semantics { selected = active }.clickable(role = Role.Button, onClick = click)
        .heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
        BasicText(label, style = TextStyle(fontSize = 15.sp, color = color, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center))
    }
}
@Composable fun Field(label: String, value: String, secret: Boolean = false, change: (String) -> Unit) {
    val p = colors.current
    Hint(label)
    BasicTextField(value, change, Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(p.paper)
        .semantics { contentDescription = label }.heightIn(min = 48.dp).padding(13.dp),
        singleLine = true, textStyle = TextStyle(color = p.ink, fontSize = 16.sp), cursorBrush = SolidColor(p.accent),
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}
