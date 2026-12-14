package com.c2cwl.mycstore

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun StoreHeading(title: String, subtitle: String) {
    Column(Modifier.semantics { heading() }, verticalArrangement = Arrangement.spacedBy(1.dp)) {
        TextLine(title, 31, bold = true)
        Hint(subtitle)
    }
}

@Composable
internal fun StoreStat(value: Int, label: String, icon: Int, modifier: Modifier, click: () -> Unit) {
    val p = colors.current
    Column(
        modifier.press(click).panel(20).padding(horizontal = 9.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        IconBlock(icon)
        TextLine(value.toString(), 23, bold = true)
        BasicText(label, style = TextStyle(color = p.muted, fontSize = 12.sp, textAlign = TextAlign.Center))
    }
}

@Composable
internal fun StoreNavigation(labels: List<String>, current: Int, select: (Int) -> Unit) {
    val p = colors.current
    Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp).panel(30)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 6.dp).selectableGroup()) {
            for (tab in listOf(0, 1, 2, 4, 3)) {
                val selected = tab == current
                val ink = animateColorAsState(if (selected) p.btnInk else p.muted, label = "Tab ink").value
                val fill = animateColorAsState(if (selected) p.accent else Color.Transparent, label = "Tab background").value
                Column(
                    Modifier.weight(1f).heightIn(min = 54.dp).clip(RoundedCornerShape(24.dp))
                        .background(fill)
                        .selectable(selected, role = Role.Tab) { select(tab) }.padding(vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    StoreIcon(tab, ink, Modifier.size(24.dp))
                    Spacer(Modifier.height(2.dp))
                    BasicText(labels[tab], style = TextStyle(color = ink, fontSize = 11.sp,
                        textAlign = TextAlign.Center, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal))
                }
            }
        }
    }
}

@Composable
internal fun StoreFilter(label: String, selected: Boolean, icon: Int? = null, click: () -> Unit) {
    val p = colors.current
    Row(
        Modifier.clip(RoundedCornerShape(24.dp))
            .border(1.dp, if (selected) p.tint else p.hairline, RoundedCornerShape(24.dp))
            .background(if (selected) p.tint else p.surface)
            .selectable(selected, role = Role.Tab, onClick = click)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val ink = if (selected) p.tintInk else p.muted
        if (icon != null) StoreIcon(if (selected) 5 else icon, ink, Modifier.size(18.dp))
        TextLine(label, 13, ink, bold = selected)
    }
}

@Composable
internal fun StoreStatus(label: String, danger: Boolean) {
    Chip(label, if (danger) Tone.Bad else Tone.Accent)
}

@Composable
internal fun IconBlock(icon: Int) {
    val p = colors.current
    val (bg, ink) = when (icon) {
        4, 12 -> p.warnBg to p.warn
        9, 13 -> p.okBg to p.ok
        1, 14 -> Color(0xFF547AFF).copy(alpha = .15f) to if (p.dark) Color(0xFF9FB6FF) else Color(0xFF3955CA)
        3 -> Color(0xFF985AFF).copy(alpha = .16f) to if (p.dark) Color(0xFFC6A5FF) else Color(0xFF7042CE)
        15 -> p.ink to p.surface
        else -> p.tint to p.tintInk
    }
    Box(Modifier.size(32.dp).background(bg, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
        StoreIcon(icon, ink, Modifier.size(18.dp))
    }
}

@Composable
internal fun StoreTransferIcon(progress: () -> Float, verified: Boolean) {
    val p = colors.current
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val inset = 2.dp.toPx()
            val bounds = Size(size.width - 2 * inset, size.height - 2 * inset)
            val topLeft = Offset(inset, inset)
            val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
            drawArc(p.track, -90f, 360f, false, topLeft, bounds, style = stroke)
            val fraction = progress()
            if (fraction > 0) drawArc(p.accent, -90f, 360f * fraction.coerceIn(0f, 1f), false, topLeft, bounds, style = stroke)
        }
        if (verified) StoreIcon(5, p.accent, Modifier.size(21.dp))
        else TextLine("${Math.round(progress() * 100)}%", 11, p.tintInk, true)
    }
}

@Composable
internal fun StoreIcon(kind: Int, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        fun at(x: Int, y: Int) = Offset(x * u, y * u)
        val stroke = Stroke(1.75f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun line(vararg points: Pair<Int, Int>, close: Boolean = false) {
            val path = Path()
            points.forEachIndexed { index, (x, y) ->
                if (index == 0) path.moveTo(x * u, y * u) else path.lineTo(x * u, y * u)
            }
            if (close) path.close()
            drawPath(path, color, style = stroke)
        }
        when (kind) {
            0 -> line(3 to 10, 12 to 3, 21 to 10, 20 to 21, 14 to 21, 14 to 15, 10 to 15, 10 to 21, 4 to 21, 3 to 10)
            1 -> {
                drawCircle(color, 9 * u, at(12, 12), style = stroke)
                line(9 to 15, 11 to 10, 15 to 9, 13 to 14, 9 to 15)
            }
            2 -> listOf(3 to 3, 14 to 3, 3 to 14, 14 to 14).forEach { (x, y) ->
                drawRoundRect(color, topLeft = at(x, y), size = Size(7 * u, 7 * u),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.35f * u), style = stroke)
            }
            3 -> {
                listOf(6, 12, 18).zip(listOf(14, 8, 15)).forEach { (y, x) ->
                    drawLine(color, at(3, y), at(x - 2, y), stroke.width, StrokeCap.Round)
                    drawLine(color, at(x + 2, y), at(21, y), stroke.width, StrokeCap.Round)
                    drawCircle(color, 2 * u, at(x, y), style = stroke)
                }
            }
            6 -> line(5 to 18, 5 to 7, 12 to 13, 19 to 7, 19 to 18)
            7 -> {
                line(5 to 12, 19 to 12)
                line(12 to 5, 12 to 19)
            }
            8 -> {
                drawCircle(color, 7 * u, at(10, 10), style = stroke)
                line(15 to 15, 21 to 21)
            }
            9 -> {
                line(12 to 3, 21 to 6, 20 to 15, 17 to 19, 12 to 22, 7 to 19, 4 to 15, 3 to 6, 12 to 3)
                line(8 to 12, 11 to 15, 16 to 10)
            }
            10 -> line(15 to 5, 8 to 12, 15 to 19)
            11 -> {
                drawArc(color, 210f, 135f, false, at(4, 4), Size(16*u, 16*u), style = stroke)
                drawArc(color, 30f, 135f, false, at(4, 4), Size(16*u, 16*u), style = stroke)
                line(20 to 4, 20 to 10, 14 to 10)
                line(4 to 20, 4 to 14, 10 to 14)
            }
            12 -> {
                line(5 to 17, 7 to 13, 7 to 7, 12 to 3, 17 to 7, 17 to 13, 19 to 17, 5 to 17)
                line(10 to 20, 14 to 20)
            }
            13 -> line(13 to 3, 5 to 14, 11 to 14, 10 to 21, 19 to 10, 13 to 10, 13 to 3)
            14 -> {
                drawCircle(color, 9*u, at(12,12), style = stroke)
                line(3 to 12, 21 to 12)
                line(12 to 3, 8 to 12, 12 to 21, 16 to 12, 12 to 3)
            }
            15 -> {
                drawCircle(color, 4*u, at(8,16), style = stroke)
                line(11 to 13, 20 to 4)
                line(16 to 8, 19 to 11)
            }
            16 -> {
                line(3 to 3, 10 to 3, 10 to 10, 3 to 10, 3 to 3)
                line(14 to 3, 21 to 3, 21 to 10, 14 to 10, 14 to 3)
                line(3 to 14, 10 to 14, 10 to 21, 3 to 21, 3 to 14)
                line(14 to 21, 14 to 15, 18 to 15, 18 to 19, 21 to 19)
            }
            17 -> {
                line(3 to 4, 21 to 4, 21 to 20, 3 to 20, 3 to 4)
                drawCircle(color, 2 * u, at(9, 9), style = stroke)
                line(3 to 18, 9 to 13, 12 to 16, 16 to 11, 21 to 16)
            }
            18 -> {
                line(4 to 5, 20 to 5, 20 to 21, 4 to 21, 4 to 5)
                line(4 to 10, 20 to 10)
                line(8 to 3, 8 to 7)
                line(16 to 3, 16 to 7)
            }
            19 -> {
                line(4 to 7, 12 to 3, 20 to 7, 12 to 11, 4 to 7)
                line(4 to 7, 4 to 17, 12 to 21, 20 to 17, 20 to 7)
                line(12 to 11, 12 to 21)
            }
            5 -> line(5 to 12, 10 to 17, 19 to 8)
            else -> {
                line(12 to 3, 12 to 15)
                line(7 to 10, 12 to 15, 17 to 10)
                line(4 to 16, 4 to 20, 20 to 20, 20 to 16)
            }
        }
    }
}
