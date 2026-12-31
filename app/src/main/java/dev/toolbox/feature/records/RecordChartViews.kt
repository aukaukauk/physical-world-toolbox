package dev.toolbox.feature.records

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.tr
import dev.toolbox.feature.datasource.WideFrame
import dev.toolbox.ui.components.ChartEnds
import dev.toolbox.ui.components.ChartHold
import dev.toolbox.ui.components.ChartLine
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ChartTime
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.ReadingChart
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.fullPanelSource
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.theme.ToolboxTheme

/** 详情页的曲线：选了哪几列、横屏大图开没开、看哪一段。竖着的卡片和横屏大图共用。 */
@Stable
internal class RecordCurve(
    val choices: List<ChartChoice>,
    private val columns: List<dev.toolbox.core.record.RecordColumn>,
    val preview: RecordPreview?,
    durationMillis: Long?,
    /** 还没有曲线时图上写的话。 */
    val status: String,
    selected: MutableState<Int>,
    val full: FullPanel,
) {
    var selected: Int by selected

    val choice: ChartChoice? get() = choices.getOrNull(selected.coerceIn(0, choices.lastIndex.coerceAtLeast(0)))

    /** 整段。 */
    val whole: TimeWindow = TimeWindow(0, preview?.let { RecordChart.wholeMillis(it, choices, durationMillis) } ?: 1)

    val unit: String? get() = choice?.columns?.firstOrNull()?.let { columns[it].unit }?.takeIf { it.isNotBlank() }

    /** 选中这几列完整的名称，读屏用。 */
    val fullName: String get() = choice?.columns.orEmpty().joinToString(tr("、", ", ")) { columns[it].label }
}

@Composable
internal fun rememberRecordCurve(detail: RecordDetail, preview: PreviewState): RecordCurve {
    val selected = rememberSaveable(detail.id) { mutableIntStateOf(0) }
    val full = rememberFullPanel(detail.id)
    val status = when (preview) {
        PreviewState.Waiting -> stringResource(R.string.records_recording_note)
        PreviewState.Failed -> stringResource(R.string.records_chart_failed)
        PreviewState.Idle, PreviewState.Loading -> stringResource(R.string.records_chart_loading)
        is PreviewState.Ready -> stringResource(R.string.records_chart_empty)
    }
    val ready = (preview as? PreviewState.Ready)?.preview
    return remember(detail.columns, detail.origin, detail.onChange, detail.gaps, detail.durationMillis, ready, status) {
        val choices = RecordChart.choices(detail.columns, detail.sources, detail.gaps, detail.onChange::contains, detail.tools) {
            ready != null && ready.range(it) == null
        }
        RecordCurve(choices, detail.columns, ready, detail.durationMillis, status, selected, full)
    }
}

/** 曲线卡：上面选看哪一条，下面整段曲线。按住读那一刻的数，点一下横屏全屏看。 */
@Composable
internal fun CurveCard(curve: RecordCurve) {
    Column(
        Modifier
            .fullPanelSource(curve.full, ToolboxTheme.shapes.tile, ToolboxTheme.colors.card)
            .fillMaxWidth()
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.tile)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ChoiceRow(curve)
        Curve(curve, curve.whole, Modifier.fillMaxWidth().height(300.dp), wide = false, onClick = curve.full::open)
    }
}

/** 横屏大图：两指张合放大一段、拖动换一段，一只手指照样读数。 */
@Composable
internal fun WideCurve(curve: RecordCurve, title: String) {
    var window by remember(curve.whole) { mutableStateOf(curve.whole) }
    // 收回以后，下次打开还是从整段看起
    LaunchedEffect(curve.full.covered) { if (!curve.full.covered) window = curve.whole }
    WideFrame(
        full = curve.full,
        ready = curve.preview != null,
        title = title,
        controls = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (window != curve.whole) SmallPillButton(stringResource(R.string.records_chart_whole), { window = curve.whole })
                Box(Modifier.widthIn(max = 380.dp)) { ChoiceRow(curve) }
            }
        },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(curve.whole) {
                    // 图表两边是刻度和读数，不是曲线
                    val left = 44.dp.toPx()
                    val plot = (size.width - left - 110.dp.toPx()).coerceAtLeast(1f)
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            // 比图表自己的读数手势先看到：两根手指时归放大，移动不再传下去
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                val focus = event.calculateCentroid(useCurrent = false)
                                if (focus != Offset.Unspecified && (zoom != 1f || pan.x != 0f)) {
                                    window = window.zoomed(curve.whole.end, zoom, (focus.x - left) / plot, pan.x / plot)
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
        ) {
            Curve(curve, window, Modifier.fillMaxSize(), wide = true)
        }
    }
}

/** 只有一条时不显示。几条短的平分一排，长的、多的横着滑。 */
@Composable
private fun ChoiceRow(curve: RecordCurve) {
    if (curve.choices.size < 2) return
    val labels = curve.choices.map { choiceText(it.label) }
    val selected = curve.selected.coerceIn(0, labels.lastIndex)
    if (labels.size <= 4 && labels.all { it.length <= 2 }) {
        OptionGroup(labels, selected, { curve.selected = it })
    } else {
        ScrollingOptionGroup(labels, selected, { curve.selected = it })
    }
}

@Composable
internal fun choiceText(label: ChoiceLabel): String = when (label) {
    ChoiceLabel.All -> stringResource(R.string.records_chart_all)
    is ChoiceLabel.Text -> label.text
    is ChoiceLabel.Tool -> stringResource(ToolCatalog[label.id].name)
    is ChoiceLabel.Source -> label.key.builtinId?.let { stringResource(it.shortTitle) } ?: sourceNameText(label.key)
}

@Composable
private fun Curve(curve: RecordCurve, window: TimeWindow, modifier: Modifier, wide: Boolean, onClick: (() -> Unit)? = null) {
    val preview = curve.preview
    val choice = curve.choice
    val columns = choice?.columns.orEmpty()
    val range = remember(preview, choice) { preview?.let { RecordChart.range(it, columns) } }
    val empty = remember { TimeSeriesBuffer(2) }
    val buffer = remember(preview, choice, window) {
        if (preview == null || choice == null || range == null) empty else RecordChart.buffer(preview, choice, window)
    }
    val hold = remember { ChartHold() }
    val names = if (columns.size == 3) AXIS_NAMES else List(columns.size) { "" }
    val held by rememberUpdatedState { line: Int, at: Int ->
        buffer.valueAt(line, at).takeIf { it.isFinite() }?.let { RecordDetails.axisNumber(it.toDouble()) }
    }
    val missing = stringResource(R.string.value_missing)
    // 一行都没有的记录没有时间可标
    val ticks = remember(preview, window, wide) {
        if (preview == null || preview.rows == 0L) emptyList() else RecordChart.ticks(window, if (wide) 5 else 3)
    }
    ReadingChart(
        data = buffer,
        lines = lines(choice, curve.choices),
        time = ChartTime(window.length, ticks) { ago ->
            val time = RecordChart.clock(window.end - ago, window.length / 100)
            // 竖着的卡片右边没有地方写读数，跟在时间后面
            val at = hold.index
            if (wide || at !in 0 until buffer.size) {
                time
            } else {
                (listOf(time) + names.indices.map { i -> "${names[i]} ${held(i, at) ?: missing}".trim() }).joinToString("   ")
            }
        },
        range = remember(range) { range?.let { RecordChart.axis(it) } ?: ChartRange.Auto() },
        contentDescription = range?.let {
            stringResource(R.string.records_chart_description, curve.fullName, RecordDetails.axisNumber(it.first), RecordDetails.axisNumber(it.second))
        } ?: curve.status,
        modifier = modifier,
        unit = curve.unit,
        hold = hold,
        ends = if (wide) {
            remember(buffer, names) {
                ChartEnds(names) { line -> held(line, hold.index.takeIf { it in 0 until buffer.size } ?: (buffer.size - 1)) ?: missing }
            }
        } else {
            null
        },
        emptyText = curve.status,
        onClick = onClick.takeIf { range != null },
    )
}

/** X / Y / Z 各用自己的颜色，单看一条时也一样；其余的用主线。 */
@Composable
private fun lines(choice: ChartChoice?, choices: List<ChartChoice>): List<ChartLine> {
    val axes = listOf(ChartLines.x, ChartLines.y, ChartLines.z)
    if (choice?.columns?.size == 3) return axes
    val all = choices.firstOrNull { it.label == ChoiceLabel.All }?.columns.orEmpty()
    val axis = all.indexOf(choice?.columns?.firstOrNull())
    return listOf(axes.getOrNull(axis) ?: ChartLines.primary.copy(width = 2.dp))
}

private val AXIS_NAMES = listOf("X", "Y", "Z")
