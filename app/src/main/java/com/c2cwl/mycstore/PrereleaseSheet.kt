package com.c2cwl.mycstore

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal fun Palette.policyName(value: PrereleasePolicy) = when (value) {
    PrereleasePolicy.HIDDEN -> t("隐藏", "Hidden")
    PrereleasePolicy.SHOWN -> t("显示", "Shown")
    PrereleasePolicy.BOTH -> t("稳定版和预发布版", "Stable and prerelease")
    PrereleasePolicy.ONLY -> t("仅预发布版本", "Prereleases only")
}

private fun Palette.explanation(value: PrereleasePolicy) = when (value) {
    PrereleasePolicy.HIDDEN -> t("只列出和提供稳定版本。", "List and offer only stable releases.")
    PrereleasePolicy.SHOWN -> t("列出预发布，可手动安装；更新仍只跟稳定版。",
        "List prereleases for manual installation. Updates follow stable releases only.")
    PrereleasePolicy.BOTH -> t("更新到最新版本，无论稳定版还是预发布版。",
        "Update to the highest version, stable or prerelease.")
    PrereleasePolicy.ONLY -> t("只更新到预发布版本（来源只发一种版本时照常提供）。",
        "Follow prereleases only. If the source has just one channel, follow that channel.")
}

@Composable
internal fun ProjectPolicyChip(model: StoreModel, key: String) {
    if (key.substringBefore('|') !in listOf("GitHub", "GitLab", "Codeberg")) return
    val p = colors.current
    val prefs by model.prefs.collectAsStateWithLifecycle(emptyPreferences())
    Chip(p.t("预发布：", "Prereleases · ") + p.policyName(prefs.policy(key)))
}

@Composable
internal fun PrereleaseSheet(name: String, current: PrereleasePolicy, close: () -> Unit, apply: (PrereleasePolicy) -> Unit) {
    val p = colors.current
    var choice by rememberSaveable(current) { mutableStateOf(current) }
    CatalogDialog(close) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconBlock(12)
                Column {
                    TextLine(p.t("预发布版本", "Prereleases"), 21, bold = true)
                    Hint(p.t("只对这个应用生效：", "Only for ") + name)
                }
            }
        }
        item {
            Box(Modifier.fillMaxWidth().background(p.warnBg, RoundedCornerShape(16.dp)).padding(12.dp)) {
                TextLine(p.t("预发布版本是正式发布前推出的测试版本，可能不稳定。",
                    "Prereleases are test versions and may be unstable."), 13, p.warn, true)
            }
        }
        item {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                for (option in PrereleasePolicy.entries) {
                    val selected = choice == option
                    val shape = RoundedCornerShape(20.dp)
                    Row(Modifier.fillMaxWidth().clip(shape).background(if (selected) p.tint else p.surface2)
                        .then(if (selected) Modifier.border(2.dp, p.accent, shape) else Modifier)
                        .selectable(selected, role = Role.RadioButton) { choice = option }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(23.dp).background(if (selected) p.accent else p.surface, CircleShape)
                            .border(2.dp, if (selected) p.accent else p.hairline, CircleShape),
                            contentAlignment = Alignment.Center) {
                            if (selected) StoreIcon(5, p.btnInk, Modifier.size(16.dp))
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            TextLine(p.policyName(option), 16, if (selected) p.tintInk else p.ink, true)
                            TextLine(p.explanation(option), 13, if (selected) p.tintInk else p.muted)
                        }
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(p.t("取消", "Cancel"), Modifier.weight(1f), click = close)
                Button(p.t("应用", "Apply"), Modifier.weight(1f), active = true) { apply(choice) }
            }
        }
    }
}

@Composable
internal fun PrereleaseSettings(model: StoreModel, prefs: Preferences) {
    val p = colors.current
    val current = prefs.defaultPolicy()
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.hairline))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            IconBlock(12)
            Column {
                TextLine(p.t("新订阅默认预发布版本", "Prereleases for new subscriptions"), 15, bold = true)
                Hint(p.t("之后新添加的订阅默认用这个，已有订阅不受影响。",
                    "Applies only to new subscriptions. Existing subscriptions keep their settings."))
            }
        }
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for (option in PrereleasePolicy.entries) StoreFilter(p.policyName(option), current == option) {
                model.setting(defaultPrerelease, option.name)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.hairline))
    }
    SettingsToggle(p.t("自动翻译更新日志", "Auto-translate release notes"),
        p.t("打开更新日志时自动显示译文。", "Show translations when opening the changelog."),
        prefs[autoTranslateNotes] == true) { model.setting(autoTranslateNotes, it) }
}
