package com.c2cwl.mycstore

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
    Column(Modifier.padding(top = 7.dp, bottom = 1.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        TextLine(title, 34, bold = true)
        Hint(subtitle)
    }
}

@Composable
internal fun StoreStat(value: Int, label: String, modifier: Modifier, click: () -> Unit) {
    val p = colors.current
    Column(
        modifier.clip(RoundedCornerShape(17.dp)).background(p.paper)
            .clickable(role = Role.Button, onClick = click).padding(horizontal = 9.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        TextLine(value.toString(), 23, p.accent, bold = true)
        BasicText(label, style = TextStyle(color = p.muted, fontSize = 12.sp, textAlign = TextAlign.Center))
    }
}

@Composable
internal fun StoreNavigation(labels: List<String>, current: Int, select: (Int) -> Unit) {
    val p = colors.current
    Column(Modifier.fillMaxWidth().background(p.surface)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.hairline))
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 6.dp).selectableGroup()) {
            for (tab in listOf(0, 1, 2, 4, 3)) {
                val selected = tab == current
                val ink = if (selected) p.accent else p.muted
                Column(
                    Modifier.weight(1f).heightIn(min = 49.dp).clip(RoundedCornerShape(15.dp))
                        .selectable(selected, role = Role.Tab) { select(tab) }.padding(vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        Modifier.size(48.dp, 28.dp).background(
                            if (selected) p.accent.copy(alpha = .12f) else Color.Transparent,
                            RoundedCornerShape(15.dp)
                        ),
                        contentAlignment = Alignment.Center
                    ) { StoreIcon(tab, ink, Modifier.size(20.dp)) }
                    BasicText(labels[tab], style = TextStyle(color = ink, fontSize = 11.sp,
                        textAlign = TextAlign.Center, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal))
                }
            }
        }
    }
}

@Composable
internal fun StoreFilter(label: String, selected: Boolean, click: () -> Unit) {
    val p = colors.current
    Box(
        Modifier.clip(RoundedCornerShape(20.dp))
            .background(if (selected) p.accent.copy(alpha = .13f) else p.surface)
            .selectable(selected, role = Role.Tab, onClick = click)
            .heightIn(min = 48.dp).padding(horizontal = 14.dp), contentAlignment = Alignment.Center
    ) { TextLine(label, 14, if (selected) p.accent else p.muted, bold = selected) }
}

@Composable
internal fun StoreStatus(label: String, danger: Boolean) {
    val p = colors.current
    val ink = if (danger) p.danger else p.accent
    Box(Modifier.background(ink.copy(alpha = .12f), RoundedCornerShape(8.dp))
        .padding(horizontal = 9.dp, vertical = 2.dp)) { TextLine(label, 12, ink, bold = true) }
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
        StoreIcon(if (verified) 5 else 4, p.accent, Modifier.size(21.dp))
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
            5 -> line(5 to 12, 10 to 17, 19 to 8)
            else -> {
                line(12 to 3, 12 to 15)
                line(7 to 10, 12 to 15, 17 to 10)
                line(4 to 16, 4 to 20, 20 to 20, 20 to 16)
            }
        }
    }
}
