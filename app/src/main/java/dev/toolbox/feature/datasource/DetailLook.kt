package dev.toolbox.feature.datasource

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.core.source.HISTORY_CAPACITY
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.ui.LiveGauge
import dev.toolbox.ui.SourceGauge
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartEnds
import dev.toolbox.ui.components.ChartHold
import dev.toolbox.ui.components.ChartLine
import dev.toolbox.ui.components.ChartLineSwatch
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ChartTime
import dev.toolbox.ui.components.CircleIconButton
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.ImmersiveMode
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingChart
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.rememberPacedText
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.sideways
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.setFrom
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/*
 * 数据源详情页的样子，所有数据源共用，从上到下：
 * 彩色主区（大读数 + 小仪表）→ 各分量的小卡 → 图表 → 图表看多长 → 资料卡 → 用到它的工具，底下是录制和导出。
 * 图表按住看某一刻，点一下横屏全屏看。
 */

/** 图表画什么。[names] 是各条线的名字，只有一条线时是空字符串。 */
@Immutable
internal class ChartLook(
    val lines: List<ChartLine>,
    val names: List<String>,
    val unit: String?,
    val range: ChartRange,
    val number: (Float) -> String?,
)

/** 一页的图表：缓冲、按住的那一刻、看多长、有没有全屏。竖着的卡片和横屏大图用同一份。 */
@Stable
internal class SourceChart(val buffer: TimeSeriesBuffer, val hold: ChartHold, wide: MutableState<Boolean>) {
    /** 缓冲里现在这一屏是哪一段：换一段时跟着数据一起变，不会先用新的刻度画旧的数据。 */
    var shown: HistorySpan by mutableStateOf(HistorySpan.TEN_SECONDS)

    var wide: Boolean by wide

    /** 按着时第 [line] 条线在那一刻的值；没按着、那一刻没有数时为 null。 */
    fun held(line: Int): Float? {
        val i = hold.index
        if (i !in 0 until buffer.size || line >= buffer.lineCount) return null
        return buffer.valueAt(line, i).takeIf { it.isFinite() }
    }

    fun latest(line: Int): Float? {
        buffer.version
        if (buffer.isEmpty || line >= buffer.lineCount) return null
        return buffer.valueAt(line, buffer.size - 1).takeIf { it.isFinite() }
    }
}

/**
 * 收集历史快照，前 [lineCount] 个分量各是一条线。页面不可见时停；手指按着图表时不写，画面停住，松手后补上最新的一份
 * （整屏都是同一个数时历史不再出新的，等不到下一份，见 [recordHeld]）。
 */
@Composable
internal fun rememberSourceChart(history: Flow<HistorySnapshot>, lineCount: Int): SourceChart {
    val wide = rememberSaveable { mutableStateOf(false) }
    val chart = remember(lineCount) { SourceChart(TimeSeriesBuffer(HISTORY_CAPACITY, lineCount.coerceAtLeast(1)), ChartHold(), wide) }
    val axes = remember(lineCount) { List(lineCount.coerceAtLeast(1)) { it } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(history, chart, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var skipped: HistorySnapshot? = null
            fun show(snapshot: HistorySnapshot) {
                skipped = null
                chart.shown = HistorySpan.entries.firstOrNull { it.windowNanos == snapshot.windowNanos } ?: HistorySpan.TEN_SECONDS
                chart.buffer.setFrom(snapshot, axes)
            }
            launch {
                snapshotFlow { chart.hold.active }.collect { held -> if (!held) skipped?.let { show(it) } }
            }
            history.collect { snapshot -> if (chart.hold.active) skipped = snapshot else show(snapshot) }
        }
    }
    return chart
}

/**
 * 详情页的框：标题、右上角的说明卡、底部按钮，图表点开后的横屏大图盖在最上面。
 *
 * @param info 说明卡的几行；空的时候没有右上角的按钮。
 * @param wide 横屏大图的内容（[WideChart]）；没有图表的页面为 null。
 * @param chart 页面上的图表：手指按着它看某一刻时，读数当时就换成那一刻的，不按平常换数字的节奏等。
 */
@Composable
internal fun SourcePage(
    title: String,
    onBack: () -> Unit,
    category: Category,
    info: List<InfoSheetRow>,
    bottomBar: (@Composable () -> Unit)?,
    wide: (@Composable () -> Unit)? = null,
    chart: SourceChart? = null,
    content: @Composable () -> Unit,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val held by rememberStructure(chart) { chart?.hold?.active == true }
    ToolScaffold(
        title = title,
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = if (info.isEmpty()) null else ({ showInfo = true }),
        infoContentDescription = stringResource(R.string.datasource_show_info),
        bottomBar = bottomBar,
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = held,
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.color.container,
                title = title,
                closeContentDescription = stringResource(R.string.datasource_close_info),
                rows = info,
            )
            wide?.invoke()
        },
        content = { content() },
    )
}

/** 说明卡第一行：这个数据源的参照。 */
@Composable
internal fun referenceRow(text: String) = InfoSheetRow(stringResource(R.string.ui_note_reference), text)

/**
 * 彩色主区：左边大读数和单位，右边半透明圆底上的小仪表。
 *
 * @param value 已格式化的读数，没有读数时是「—」。读数来了只更新那几个字，这一块不重组。
 * @param gaugeValues 小仪表用的原始数组，在绘制阶段读。
 */
@Composable
internal fun HeadPanel(
    title: String,
    category: Category,
    gauge: SourceGauge,
    value: () -> String,
    unit: String?,
    gaugeValues: () -> FloatArray?,
) {
    val resources = LocalResources.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 116.dp)
            .background(category.color.container, ToolboxTheme.shapes.panel)
            .padding(start = 26.dp, end = 22.dp, top = 20.dp, bottom = 20.dp)
            .spoken {
                if (unit == null) {
                    resources.getString(R.string.datasource_head_plain, title, value())
                } else {
                    resources.getString(R.string.datasource_head, title, value(), unit)
                }
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HeroReading(
            value = value,
            unit = unit,
            modifier = Modifier.weight(1f),
            style = ToolboxTheme.typography.readingLarge,
            color = ToolboxTheme.colors.ink,
            // 主区有最小高度，数字缩小时不会变矮；缩小的数字仍在竖直正中
            keepHeight = false,
        )
        LiveGauge(gauge, gaugeValues, disc = ToolboxTheme.colors.card.copy(alpha = 0.5f), modifier = Modifier.size(HEAD_GAUGE_DP.dp))
    }
}

/** 一张小卡：名字（带线样时是图上那条线）和值。 */
@Immutable
internal class PartValue(val name: String, val line: ChartLine?, val value: () -> String)

/** 主区下面的一排小卡：X / Y / Z，或者附近设备里的「可连接」「最强」。 */
@Composable
internal fun PartCards(parts: List<PartValue>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        parts.forEach { part ->
            Column(
                modifier = Modifier
                    .weight(1f)
                    .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.card)
                    .padding(12.dp)
                    .semantics(mergeDescendants = true) { },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (part.line != null) ChartLineSwatch(part.line)
                    Text(part.name, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary, maxLines = 1)
                }
                NumericText(rememberPacedText(source = part.value), style = ToolboxTheme.typography.readingStat, color = ToolboxTheme.colors.ink)
            }
        }
    }
}

/** 图表卡片，下面分开放「10 秒 / 1 分钟 / 10 分钟」。点图表开横屏大图，按住看某一刻。 */
@Composable
internal fun ChartSection(
    chart: SourceChart,
    look: ChartLook,
    span: HistorySpan,
    onSpan: (HistorySpan) -> Unit,
    title: String,
    emptyText: String = stringResource(R.string.ui_chart_no_data),
) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.panel)
            .padding(start = 16.dp, end = 18.dp, top = 18.dp, bottom = 16.dp),
    ) {
        ReadingChart(
            data = chart.buffer,
            lines = look.lines,
            time = chartTime(chart.shown, wide = false),
            range = look.range,
            contentDescription = stringResource(R.string.datasource_chart_description, title, spanText(chart.shown)),
            modifier = Modifier
                .fillMaxWidth()
                .height(248.dp),
            unit = look.unit,
            hold = chart.hold,
            emptyText = emptyText,
            onClick = { chart.wide = true },
        )
    }
    SpanToggle(span, onSpan, Modifier.fillMaxWidth())
}

@Composable
private fun SpanToggle(span: HistorySpan, onSpan: (HistorySpan) -> Unit, modifier: Modifier) = SegmentedToggle(
    labels = HistorySpan.entries.map { spanText(it) },
    selectedIndex = span.ordinal,
    onSelect = { onSpan(HistorySpan.entries[it]) },
    modifier = modifier,
)

@Composable
private fun spanText(span: HistorySpan): String = stringResource(
    when (span) {
        HistorySpan.TEN_SECONDS -> R.string.datasource_span_10s
        HistorySpan.ONE_MINUTE -> R.string.datasource_span_1min
        HistorySpan.TEN_MINUTES -> R.string.datasource_span_10min
    },
)

/** 横轴的字：竖着的卡片只标两头和中间，横屏有地方，标得密一些。 */
@Composable
private fun chartTime(span: HistorySpan, wide: Boolean): ChartTime {
    val minutes = span == HistorySpan.TEN_MINUTES
    val start = when (span) {
        HistorySpan.TEN_SECONDS -> 10
        HistorySpan.ONE_MINUTE -> 60
        HistorySpan.TEN_MINUTES -> 10
    }
    val step = if (wide) (if (start == 60) 10 else 2) else start / 2
    val first = stringResource(if (minutes) R.string.datasource_minutes_ago else R.string.datasource_seconds_ago, start.toString())
    val now = stringResource(R.string.datasource_now)
    val seconds = stringResource(R.string.datasource_seconds_ago)
    val minutesSeconds = stringResource(R.string.datasource_minutes_seconds_ago)
    return remember(span, wide, first, now, seconds, minutesSeconds) {
        val between = (start - step downTo step step step).map { it.toString() }
        ChartTime(span.windowNanos / 1_000_000, listOf(first) + between + now) { DetailFormat.ago(it, span, now, seconds, minutesSeconds) }
    }
}

/**
 * 横屏全屏的大图：内容沿屏幕长边排，手机横过来看（见 [sideways]）。左上角返回，右上角换看多长，
 * 每条线的末端写名字和当前值。按住照样能看某一刻，这时末端写的是那一刻的值。
 */
@Composable
internal fun WideChart(chart: SourceChart, look: ChartLook, span: HistorySpan, onSpan: (HistorySpan) -> Unit, title: String) {
    WideFrame(chart.wide, { chart.wide = false }, title, controls = { SpanToggle(span, onSpan, Modifier.widthIn(max = 300.dp)) }) {
        val missing = stringResource(R.string.value_missing)
        val number by rememberUpdatedState(look.number)
        // 线每帧跟着读数走，末端的数和竖着时的小卡一样放慢；按住看某一刻时当场就换
        val held by rememberStructure(chart) { chart.hold.active }
        val values = look.names.indices.map { line ->
            rememberPacedText(if (held) DigitPace.DIRECT else DigitPace.CALM) {
                (chart.held(line) ?: chart.latest(line))?.let { number(it) } ?: missing
            }
        }
        ReadingChart(
            data = chart.buffer,
            lines = look.lines,
            time = chartTime(chart.shown, wide = true),
            range = look.range,
            contentDescription = stringResource(R.string.datasource_chart_description, title, spanText(chart.shown)),
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(),
            unit = look.unit,
            hold = chart.hold,
            ends = remember(look.names, values) { ChartEnds(look.names) { line -> values[line]() } },
        )
    }
}

/** 横屏大图的框：盖满整页，左上角返回和标题，右上角 [controls]，下面一整块白底里是图表。数据源详情和记录详情共用。 */
@Composable
internal fun WideFrame(visible: Boolean, onClose: () -> Unit, title: String, controls: @Composable () -> Unit, chart: @Composable () -> Unit) {
    BackHandler(enabled = visible, onBack = onClose)
    ImmersiveMode(visible)
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visible, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
        val colors = ToolboxTheme.colors
        Box(
            Modifier
                .fillMaxSize()
                .background(colors.background)
                // 下面的页面还在，空白处的点击不能漏下去
                .pointerInput(Unit) { detectTapGestures { } }
                .windowInsetsPadding(WindowInsets.displayCutout),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .sideways()
                    .padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    CircleIconButton(ToolboxIcons.Back, onClose, stringResource(R.string.action_back))
                    Text(
                        title,
                        Modifier
                            .weight(1f)
                            .semantics { heading() },
                        style = ToolboxTheme.typography.pageTitle,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    controls()
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(colors.card, ToolboxTheme.shapes.panel)
                        .padding(start = 14.dp, end = 22.dp, top = 16.dp, bottom = 14.dp),
                ) { chart() }
            }
        }
    }
}

/** 资料卡：一行一项，名字在左、值在右。 */
@Composable
internal fun FactCard(facts: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    if (facts.isEmpty()) return
    Column(
        modifier
            .fillMaxWidth()
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.card)
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        facts.forEach { (name, value) ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 38.dp)
                    .padding(vertical = 6.dp)
                    .semantics(mergeDescendants = true) { },
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(name, style = ToolboxTheme.typography.segment, color = ToolboxTheme.colors.inkSecondary)
                Text(
                    value,
                    Modifier.weight(1f),
                    style = ToolboxTheme.typography.segment,
                    color = ToolboxTheme.colors.ink,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

@Composable
internal fun factsOf(fields: List<InfoField>): List<Pair<String, String>> = fields.map { stringResource(it.kind.label) to it.value.text() }

/** 只有一条线的图表（单个数的传感器、电平、信号强度、电流）。 */
@Composable
internal fun singleLook(line: ChartLine, unit: String?, range: ChartRange, style: NumberStyle): ChartLook =
    remember(line, unit, range, style) { ChartLook(listOf(line), listOf(""), unit, range) { DetailFormat.value(it, style) } }
