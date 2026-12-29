package dev.toolbox.feature.datasource.radio

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SpanHistory
import dev.toolbox.feature.datasource.ChartLook
import dev.toolbox.feature.datasource.HeadPanel
import dev.toolbox.feature.datasource.InfoValue
import dev.toolbox.feature.datasource.NumberStyle
import dev.toolbox.feature.datasource.SourceChart
import dev.toolbox.feature.datasource.SourceFormat
import dev.toolbox.feature.datasource.recordHeld
import dev.toolbox.feature.datasource.singleLook
import dev.toolbox.feature.datasource.text
import dev.toolbox.ui.SourceGauge
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull

/*
 * Wi-Fi 和蜂窝两个数据源页共用的部件：资料卡的各项、信号强度的主区和图表、历史。
 */

/** 资料卡里的一项：名称（随制式变，例如 PCI / PSC）和值。 */
data class RadioField(@StringRes val label: Int, val value: InfoValue)

/** 整数 dBm / dB，负号用「−」。 */
fun signalNumber(value: Int): String = SourceFormat.number(value.toFloat(), 0)

/**
 * 信号强度的历史，记进 [history]。读数有效（[value] 不为 null）时记录，失效（断开、无服务）时停，再有效时从断口接着记，
 * 不把断开前后的两段连成一条线。信号只在变化时才上报（蜂窝几秒一次），用 [recordHeld] 补点，曲线照样往左滚。
 *
 * 上游应是热流（数据源的 `readings`）：这里会订阅它两次，一次看有没有效，一次取值。后面不要再接 `flowOn`：快照是主线程取的，
 * 换个线程收，每一帧都要多叫醒一次那条线程。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <R : Reading> Flow<R>.signalHistory(
    history: SpanHistory,
    span: Flow<HistorySpan>,
    now: () -> Long = SystemClock::elapsedRealtimeNanos,
    value: (R) -> Int?,
): Flow<HistorySnapshot> {
    val upstream = this
    return upstream
        .map { value(it) != null }
        .distinctUntilChanged()
        .flatMapLatest { live ->
            if (!live) {
                emptyFlow()
            } else {
                upstream
                    .mapNotNull { r ->
                        value(r)?.let { SensorReading(floatArrayOf(it.toFloat()), r.timestampNanos, SensorAccuracy.HIGH, null) }
                    }
                    .recordHeld(history, span, now = now)
            }
        }
}

/** 信号强度的图表：一条粗线，左上角写量的名字和单位（「RSRP dBm」）。 */
@Composable
internal fun signalLook(name: String, range: ChartRange): ChartLook =
    singleLook(ChartLines.primary, stringResource(R.string.datasource_quantity, name, stringResource(R.string.unit_dbm)), range, NumberStyle(0))

/** 按着图表时那一刻的强度，没按着时是 [now]。 */
@Composable
internal fun SignalHead(title: String, gauge: SourceGauge, chart: SourceChart, now: Int?) {
    val missing = stringResource(R.string.value_missing)
    HeadPanel(
        title = title,
        category = Category.WIRELESS,
        gauge = gauge,
        value = { (chart.held(0)?.roundToInt() ?: now)?.let(::signalNumber) ?: missing },
        unit = stringResource(R.string.unit_dbm),
        gaugeValues = { now?.let { floatArrayOf(it.toFloat()) } },
    )
}

@Composable
internal fun radioFacts(fields: List<RadioField>): List<Pair<String, String>> = fields.map { stringResource(it.label) to it.value.text() }

/**
 * 主区和下面跟着它的几块。看着看着断开、又连上时，读数和说明在原处淡入淡出，不硬切。
 * [status] 只按状态的种类取（读数版式算一种），不能带读数。
 */
@Composable
internal fun <S> StatusSwap(status: S, content: @Composable (S) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(targetState = status, transitionSpec = { motion.contentSwap() }, label = "signal-status") { shown ->
        SwapPane(ToolboxDimens.SectionGapCompact) { content(shown) }
    }
}
