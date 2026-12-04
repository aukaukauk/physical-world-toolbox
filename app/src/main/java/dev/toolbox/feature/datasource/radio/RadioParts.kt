package dev.toolbox.feature.datasource.radio

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import dev.toolbox.R
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.historySnapshots
import dev.toolbox.feature.datasource.ChartSpan
import dev.toolbox.feature.datasource.InfoValue
import dev.toolbox.feature.datasource.LARGE_FONT_SCALE
import dev.toolbox.feature.datasource.SourceFormat
import dev.toolbox.feature.datasource.extent
import dev.toolbox.feature.datasource.holdLast
import dev.toolbox.feature.datasource.legendText
import dev.toolbox.feature.datasource.text
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.rememberHistoryBuffer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlin.math.ceil
import kotlin.math.floor

/*
 * Wi-Fi 和蜂窝两个数据源页共用的部件：键值格、信号曲线、纵轴范围、曲线历史。
 */

/** 键值格里的一项：名称（随制式变，例如 PCI / PSC）和值。 */
data class RadioField(@StringRes val label: Int, val value: InfoValue)

/** 整数 dBm / dB，负号用「−」。 */
fun signalNumber(value: Int): String = SourceFormat.number(value.toFloat(), 0)

/**
 * 信号曲线的纵轴：平时是设计稿的固定范围 [base]；读数超出时按 [step] 的整数倍往外扩，只扩不缩，
 * 曲线不会画出框。纯函数，单元测试覆盖。
 *
 * @param extent 窗口里读数的最小、最大值；没有数据时为 null。
 */
fun signalSpan(base: ChartSpan, extent: Pair<Float, Float>?, step: Float = SPAN_STEP): ChartSpan {
    val (lo, hi) = extent?.takeIf { it.first.isFinite() && it.second.isFinite() } ?: return base
    return ChartSpan(
        lo = minOf(base.lo, floor(lo / step) * step),
        hi = maxOf(base.hi, ceil(hi / step) * step),
    )
}

/** 纵轴向外扩时的步长（dB）。 */
private const val SPAN_STEP = 5f

/** 当前历史下的纵轴（见 [signalSpan]）。 */
fun historySpan(base: ChartSpan, history: HistorySnapshot): ChartSpan =
    signalSpan(base, history.extent(0..0, withMagnitude = false))

/**
 * 信号强度的最近 10 秒。读数有效（[value] 不为 null）时记录，失效（断开、无服务）时清空，
 * 不把断开前后的两段连成一条线。信号只在变化时才上报（蜂窝几秒一次），用 [holdLast] 补点，曲线照样往左滚。
 *
 * 上游应是热流（数据源的 `readings`）：这里会订阅它两次，一次看有没有效，一次取值。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <R : Reading> Flow<R>.signalHistory(value: (R) -> Int?): Flow<HistorySnapshot> {
    val upstream = this
    return upstream
        .map { value(it) != null }
        .distinctUntilChanged()
        .flatMapLatest { live ->
            if (!live) {
                flowOf(HistorySnapshot.empty(1))
            } else {
                upstream
                    .mapNotNull { r ->
                        value(r)?.let { SensorReading(floatArrayOf(it.toFloat()), r.timestampNanos, SensorAccuracy.HIGH, null) }
                    }
                    .holdLast()
                    .historySnapshots(axes = 1)
            }
        }
}

/** 键值格：三列，大字体两列；按给定的顺序排，不重排。 */
@Composable
internal fun RadioInfoGrid(fields: List<RadioField>, modifier: Modifier = Modifier) {
    if (fields.isEmpty()) return
    val items = fields.map { KeyValue(stringResource(it.label), it.value.text()) }
    val columns = if (LocalDensity.current.fontScale >= LARGE_FONT_SCALE) 2 else 3
    KeyValueGrid(items, modifier, columns = columns)
}

/** 「最近 10 秒」信号曲线卡片，纵轴 [span]，单位 dBm。 */
@Composable
internal fun SignalChart(history: Flow<HistorySnapshot>, span: ChartSpan, title: String) {
    val buffer = rememberHistoryBuffer(history, lineCount = 1, withMagnitude = false)
    val legend = legendText(lead = null, span = span, unit = stringResource(R.string.unit_dbm)).orEmpty()
    ChartCard(
        title = stringResource(R.string.datasource_chart_title),
        legend = { ChartLegend(legend) },
    ) {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.datasource_chart_description, title),
            modifier = Modifier.fillMaxWidth(),
            range = ChartRange.Fixed(span.lo, span.hi),
            emptyText = stringResource(R.string.ui_chart_no_data),
        )
    }
}
