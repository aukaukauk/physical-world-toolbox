package dev.toolbox.feature.blescan

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toolbox.core.export.Exports
import dev.toolbox.core.export.exportFileName
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.feature.blescan.link.BIT_ROWS
import dev.toolbox.feature.blescan.link.ValueKind
import dev.toolbox.feature.blescan.link.ValueView
import dev.toolbox.feature.blescan.link.bitColumns
import dev.toolbox.feature.blescan.link.traceRange
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PasteClearButton
import dev.toolbox.ui.components.PasteClearWidth
import dev.toolbox.ui.components.drawPositionMark
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * 连接页和模拟页共用的部件：主读数区里值的图、特征的一行、卡片里的菜单、输入框和多选。
 */

// ── 主读数区的图 ──

private enum class GraphicKind { NONE, CURVE, BITS }

/**
 * 一个值的图，高度固定：数字有两个以上时画曲线，其余一位画一格，还没有值时空着。
 * 换了种类才过渡，同一种之间直接画新的。
 */
@Composable
internal fun ValueGraphic(value: BleBytes?, trace: List<Float>) {
    val motion = ToolboxTheme.motion
    val kind = when {
        trace.size >= 2 -> GraphicKind.CURVE
        value != null && value.size > 0 -> GraphicKind.BITS
        else -> GraphicKind.NONE
    }
    AnimatedContent(
        targetState = kind,
        transitionSpec = { motion.contentSwap() },
        label = "ble-value",
        modifier = Modifier.fillMaxWidth().height(CountGraphicHeight),
    ) { shown ->
        when (shown) {
            GraphicKind.CURVE -> ValueCurve(trace)
            GraphicKind.BITS -> BitGrid(value)
            GraphicKind.NONE -> Box(Modifier.fillMaxWidth().height(CountGraphicHeight))
        }
    }
}

/** 最近的数值连成的线，最新的一个套着白点。 */
@Composable
private fun ValueCurve(values: List<Float>) {
    val colors = ToolboxTheme.colors
    Canvas(Modifier.fillMaxWidth().height(CountGraphicHeight)) {
        if (values.size < 2) return@Canvas
        val margin = ToolboxDimens.PanelPadding.toPx()
        val top = CURVE_TOP.toPx()
        val w = size.width - 2 * margin
        val h = size.height - margin - 2 * top
        val range = traceRange(values)
        val span = range.endInclusive - range.start
        val points = values.mapIndexed { i, v ->
            Offset(margin + w * i / (values.size - 1), top + h * (1 - (v - range.start) / span))
        }
        drawPath(smoothPath(points), colors.ink, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPositionMark(colors, points.last())
    }
}

/** 过每一个点的平滑曲线（Catmull-Rom 换成三次贝塞尔）；控制点不超出相邻两点的高度，不会鼓出多余的包。 */
private fun smoothPath(p: List<Offset>): Path = Path().apply {
    moveTo(p[0].x, p[0].y)
    for (i in 0 until p.size - 1) {
        val a = p[maxOf(0, i - 1)]
        val b = p[i]
        val c = p[i + 1]
        val d = p[minOf(p.size - 1, i + 2)]
        val lo = minOf(b.y, c.y)
        val hi = maxOf(b.y, c.y)
        cubicTo(
            b.x + (c.x - a.x) / 6,
            (b.y + (c.y - a.y) / 6).coerceIn(lo, hi),
            c.x - (d.x - b.x) / 6,
            (c.y - (d.y - b.y) / 6).coerceIn(lo, hi),
            c.x,
            c.y,
        )
    }
}

private val CURVE_TOP = 12.dp

/** 一位一格，高位在左，1 是深的。一行 8 格，字节多时一行放两个或四个字节。 */
@Composable
private fun BitGrid(value: BleBytes?) {
    val colors = ToolboxTheme.colors
    Canvas(Modifier.fillMaxWidth().height(CountGraphicHeight)) {
        val bytes = value ?: return@Canvas
        val columns = bitColumns(bytes.size)
        val rows = minOf((bytes.size * 8 + columns - 1) / columns, BIT_ROWS)
        if (rows == 0) return@Canvas
        val margin = ToolboxDimens.PanelPadding.toPx()
        val gap = (if (columns == 8) 8.dp else if (columns == 16) 5.dp else 3.dp).toPx()
        val w = (size.width - 2 * margin - (columns - 1) * gap) / columns
        val full = size.height - margin
        // 只有一两行时格子不拉得太高
        val h = minOf((full - (rows - 1) * gap) / rows, w * 1.6f)
        val top = full - rows * h - (rows - 1) * gap
        val radius = CornerRadius(minOf(12.dp.toPx(), minOf(w, h) / 3))
        val off = colors.card.copy(alpha = 0.45f)
        for (i in 0 until minOf(bytes.size * 8, rows * columns)) {
            val on = bytes[i / 8] shr (7 - i % 8) and 1 == 1
            drawRoundRect(
                if (on) colors.ink else off,
                Offset(margin + i % columns * (w + gap), top + i / columns * (h + gap)),
                Size(w, h),
                radius,
            )
        }
    }
}

// ── 列表 ──

/** 特征的一行：左边的条变深表示正在看它，右边是值。 */
@Composable
internal fun ValueRow(
    title: String,
    caption: String,
    view: ValueView?,
    selected: Boolean,
    description: String,
    onClickLabel: String,
    onClick: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = Modifier
            .pressable(onClickLabel = onClickLabel, onClick = onClick)
            .semantics { contentDescription = description }
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(12.dp, 36.dp).clip(ToolboxTheme.shapes.pill).background(if (selected) colors.ink else colors.track))
        Column(Modifier.weight(1f).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = typography.cardTitle, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (view != null) {
            if (view.kind == ValueKind.NUMBER) {
                Row(Modifier.clearAndSetSemantics { }) {
                    NumericText(view.main, Modifier.alignByBaseline(), style = typography.readingStat, color = colors.ink, autoShrink = false)
                    if (!view.unit.isNullOrEmpty()) {
                        Text("\u00A0" + view.unit, Modifier.alignByBaseline(), style = typography.label, color = colors.ink)
                    }
                }
            } else {
                Text(
                    view.main,
                    style = typography.numericLabel,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(max = 132.dp).clearAndSetSemantics { },
                )
            }
        }
    }
}

/** 选中的那一行下面的几行小字：左边是什么，右边是内容，长的换行。 */
@Composable
internal fun DetailLines(lines: List<Pair<String, String>>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(
        Modifier.fillMaxWidth().padding(start = 44.dp, end = 18.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        lines.forEach { (name, value) ->
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name, Modifier.alignByBaseline(), style = typography.label, color = colors.inkSecondary)
                Text(value, Modifier.weight(1f).alignByBaseline(), style = typography.numericCaption, color = colors.ink, textAlign = TextAlign.End)
            }
        }
    }
}

/** 白卡片里「名称 — 内容」的一行；[onClick] 不为 null 时整行可以点，[checked] 不为 null 时读屏念开关。 */
@Composable
internal fun FactRow(label: String, value: String, checked: Boolean? = null, onClick: (() -> Unit)? = null) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val state = if (checked == null) {
        Modifier.semantics(mergeDescendants = true) {}
    } else {
        Modifier.semantics(mergeDescendants = true) {
            role = Role.Switch
            toggleableState = ToggleableState(checked)
        }
    }
    Row(
        Modifier
            .then(if (onClick != null) Modifier.pressable(onClick = onClick) else Modifier)
            .then(state)
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f), style = typography.cardTitle, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        NumericText(value, style = typography.numericLabel, color = colors.inkSecondary, autoShrink = false)
    }
}

/** 装 [FactRow]、[MenuRow] 的白卡片。 */
@Composable
internal fun RowsTile(content: @Composable () -> Unit) {
    Column(Modifier.whiteTile().padding(vertical = 6.dp)) { content() }
}

/** 卡片菜单里能点的一项。 */
@Composable
internal fun MenuRow(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    Box(
        Modifier
            .fillMaxWidth()
            .pressable(enabled = enabled, onClick = onClick)
            .heightIn(min = 50.dp)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = if (enabled) colors.ink else colors.inkSecondary)
    }
}

// ── 输入 ──

/** 一个输入框：浅灰底。[lead] 写在框里的左边，说明填的是什么；为空时只有 [name] 念给读屏。 */
@Composable
internal fun SheetField(field: TextFieldState, name: String, lead: String? = null, hint: String = "", keyboardType: KeyboardType = KeyboardType.Ascii) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val focus = LocalFocusManager.current
    Box(Modifier.fillMaxWidth().clip(ToolboxTheme.shapes.card).background(colors.background), contentAlignment = Alignment.CenterStart) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = PasteClearWidth, top = 15.dp, bottom = 15.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (lead != null) {
                Text(lead, Modifier.alignByBaseline().clearAndSetSemantics { }, style = typography.bodyStrong, color = colors.inkSecondary)
            }
            Box(Modifier.weight(1f).alignByBaseline()) {
                if (field.text.isEmpty()) Text(hint, style = typography.bodyStrong, color = colors.inkSecondary)
                BasicTextField(
                    state = field,
                    textStyle = typography.bodyStrong.copy(color = colors.ink),
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                    cursorBrush = SolidColor(colors.ink),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboardType, imeAction = ImeAction.Done),
                    onKeyboardAction = KeyboardActionHandler { focus.clearFocus() },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = name },
                )
            }
        }
        PasteClearButton(field, Modifier.align(Alignment.TopEnd))
    }
}

/** 几格并排，每格自己开关，可以同时选好几格。 */
@Composable
internal fun MultiChoice(labels: List<String>, checked: List<Boolean>, onToggle: (Int) -> Unit) {
    val colors = ToolboxTheme.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { i, label ->
            val on = checked[i]
            Box(
                Modifier
                    .weight(1f)
                    .pressable(onClick = { onToggle(i) })
                    .semantics(mergeDescendants = true) {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(on)
                    }
                    .clip(ToolboxTheme.shapes.card)
                    .background(if (on) colors.inkFill else colors.background)
                    .heightIn(min = ToolboxDimens.MinTouchTarget)
                    .padding(horizontal = 6.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = ToolboxTheme.typography.bodyStrong, color = if (on) colors.onInk else colors.ink)
            }
        }
    }
}

// ── 导出 ──

/** 写成一个文本文件，交给系统分享面板。写不了、没有应用接收时返回 false。 */
internal suspend fun shareTextFile(context: Context, title: String, extension: String, mime: String, chooser: String, text: String): Boolean {
    val app = context.applicationContext
    return try {
        val file = withContext(Dispatchers.IO) {
            Exports.newFile(app, exportFileName(title, extension, System.currentTimeMillis())).also { it.writeText(text, Charsets.UTF_8) }
        }
        context.startActivity(Intent.createChooser(Exports.shareIntent(context, file, mime), chooser))
        true
    } catch (_: IOException) {
        false
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}
