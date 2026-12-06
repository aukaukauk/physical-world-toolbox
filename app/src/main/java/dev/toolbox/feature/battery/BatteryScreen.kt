package dev.toolbox.feature.battery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.source.battery.BatteryHealth
import dev.toolbox.core.source.battery.BatteryPlugged
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.core.source.battery.BatteryStatus
import dev.toolbox.feature.datasource.SourceFormat
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.SmoothCornerShape
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlin.math.sin

/**
 * 充电与电池页面（无状态）。
 *
 * 版式按稿子：分类色主读数区（状态、电量、带正负号的功率、电流和电压、电量条）、「最近 10 分钟功率」曲线、
 * 温度 / 循环 / 健康三张读数卡、参照说明；稿子没画、任务要的几块（电源和充电器、充满 / 用完的估算、本次统计）
 * 接在读数卡下面，用同一套白卡片。
 *
 * @param chart 功率曲线的缓冲，由入口按 ViewModel 的快照更新，只重画图表。
 */
@Composable
fun BatteryScreen(
    state: BatteryUiState,
    chart: TimeSeriesBuffer,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    onResetStats: () -> Unit,
    modifier: Modifier = Modifier,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.DEVICE.color
    ToolScaffold(
        title = stringResource(R.string.tool_battery),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.battery_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                // 没有电池、还没收到读数时不能开始（在录时总能停）
                enabled = state.canRecord,
                secondary = { SecondaryActionButton(stringResource(R.string.battery_raw_data), onClick = onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.battery_info_title),
                closeContentDescription = stringResource(R.string.battery_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.battery_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.battery_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.battery_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.battery_info_failure)),
                ),
            )
        },
    ) {
        if (!state.present) {
            EmptyState(
                title = stringResource(R.string.battery_absent_title),
                message = stringResource(R.string.battery_absent_message),
            )
            return@ToolScaffold
        }
        BatteryPanel(state)
        PowerChart(state, chart)
        BatteryCards(state.reading?.state)
        SourceGrid(state)
        EstimateCard(state.estimate, state.reading?.chargeTimeRemainingMillis)
        SessionSection(state.stats, onResetStats)
        NoteBar(stringResource(R.string.battery_reference), label = stringResource(R.string.ui_note_reference))
    }
}

// ── 主读数区 ──

@Composable
private fun BatteryPanel(state: BatteryUiState) {
    val category = Category.DEVICE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val battery = state.reading?.state
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 28.dp),
            // 标签贴左、电量贴右：状态文字长短变化时标签不左右跳
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(statusText(battery), modifier = Modifier.weight(1f, fill = false))
            Box(Modifier.weight(1f).padding(start = 8.dp), contentAlignment = Alignment.CenterEnd) {
                Text(
                    text = battery?.levelPercent?.let { stringResource(R.string.battery_level, it) }
                        ?: stringResource(R.string.battery_level_missing),
                    style = typography.sectionLabel,
                    color = colors.ink,
                )
            }
        }
        val watts = state.signedWatts?.let { BatteryFormat.watts(it) }
        val powerDescription = watts?.let { stringResource(R.string.battery_power_description, it) } ?: missing
        HeroReading(
            value = watts ?: missing,
            unit = stringResource(R.string.battery_unit_watt),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) {
                contentDescription = powerDescription
            },
        )
        val volts = battery?.voltageVolts?.let { BatteryFormat.volts(it) } ?: missing
        val line = when {
            state.currentUnsupported -> stringResource(R.string.battery_no_current_voltage, volts)
            else -> stringResource(
                R.string.battery_current_voltage,
                state.reading?.currentMilliAmps?.let { BatteryFormat.milliAmps(it) } ?: missing,
                volts,
            )
        }
        Text(line, style = typography.bodyStrong, color = colors.ink)
        BatteryBar(battery?.levelPercent)
    }
}

/** 状态标签：充电状态，接着电源时后面加电源类型（「充电中 · USB」）。 */
@Composable
private fun statusText(battery: BatteryState?): String {
    val status = stringResource((battery?.status ?: BatteryStatus.UNKNOWN).label)
    val plugged = battery?.plugged
    return if (plugged != null && plugged != BatteryPlugged.NONE) {
        stringResource(R.string.battery_status_plugged, status, stringResource(plugged.label))
    } else {
        status
    }
}

/** 电量条：深色描边的电池外形，里面按电量填满。装饰，读屏念电量。 */
@Composable
private fun BatteryBar(level: Int?) {
    val ink = ToolboxTheme.colors.ink
    val description = level?.let { stringResource(R.string.battery_bar_description, it) }.orEmpty()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { if (description.isNotEmpty()) contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .weight(1f)
                .height(36.dp)
                .border(4.dp, ink, SmoothCornerShape(12.dp))
                .padding(7.dp),
        ) {
            val fraction = ((level ?: 0) / 100f).coerceIn(0f, 1f)
            if (fraction > 0f) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .fillMaxHeight()
                        .clip(SmoothCornerShape(6.dp))
                        .background(ink),
                )
            }
        }
        Box(
            Modifier
                .width(6.dp)
                .height(14.dp)
                .clip(SmoothCornerShape(topEnd = 3.dp, bottomEnd = 3.dp))
                .background(ink),
        )
    }
}

// ── 曲线 ──

@Composable
private fun PowerChart(state: BatteryUiState, chart: TimeSeriesBuffer) {
    ChartCard(
        title = stringResource(R.string.battery_chart_title),
        legend = { ChartLegend(stringResource(R.string.battery_chart_legend)) },
    ) {
        if (state.currentUnsupported) {
            Text(
                stringResource(R.string.battery_chart_no_current),
                style = ToolboxTheme.typography.note,
                color = ToolboxTheme.colors.inkSecondary,
            )
        } else {
            TimeSeriesChart(
                data = chart,
                lines = listOf(ChartLines.primary),
                contentDescription = stringResource(R.string.battery_chart_description),
                windowMillis = TRAIL_WINDOW_MILLIS,
                range = ChartRange.Auto(minSpan = CHART_MIN_SPAN_WATTS),
                yLabels = { BatteryFormat.axisWatts(it) },
                height = 90.dp,
            )
        }
    }
}

/** 纵轴至少这么宽（W）：功率几乎不变时不把零点几瓦的抖动放大成满屏锯齿。 */
private const val CHART_MIN_SPAN_WATTS = 0.5f

// ── 读数卡 ──

@Composable
private fun BatteryCards(battery: BatteryState?) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.battery_temperature),
            value = battery?.temperatureCelsius?.let { stringResource(R.string.battery_temperature_value, BatteryFormat.celsius(it)) } ?: missing,
            dark = true,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.battery_cycles),
            value = battery?.cycleCount?.toString() ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.battery_health),
            value = battery?.health?.let { stringResource(it.label) } ?: missing,
            size = ReadingCardSize.Small,
            numeric = false,
        )
    }
}

/** 电源、充电器声明的上限、电池类型。 */
@Composable
private fun SourceGrid(state: BatteryUiState) {
    val missing = stringResource(R.string.value_missing)
    val battery = state.reading?.state
    val charger = state.charger
    val chargerText = when {
        charger == null -> missing
        charger.assumedVolts -> stringResource(R.string.battery_charger_limit_assumed, BatteryFormat.chargerWatts(charger.watts))
        else -> stringResource(R.string.battery_charger_limit_value, BatteryFormat.chargerWatts(charger.watts))
    }
    KeyValueGrid(
        items = listOf(
            KeyValue(stringResource(R.string.battery_power_source), battery?.plugged?.let { stringResource(it.label) } ?: missing),
            KeyValue(stringResource(R.string.battery_technology), battery?.technology ?: missing),
            KeyValue(stringResource(R.string.battery_charger_limit), chargerText, wide = true),
        ),
        columns = 2,
    )
}

// ── 估算 ──

@Composable
private fun EstimateCard(estimate: BatteryEstimate?, systemMillis: Long?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val title = when (estimate) {
        is BatteryEstimate.Time -> if (estimate.target == EstimateTarget.FULL) R.string.battery_estimate_full else R.string.battery_estimate_empty
        is BatteryEstimate.Pending -> if (estimate.target == EstimateTarget.FULL) R.string.battery_estimate_full else R.string.battery_estimate_empty
        BatteryEstimate.Full -> R.string.battery_estimate_full
        else -> R.string.battery_estimate_title
    }
    ChartCard(
        title = stringResource(title),
        legend = { Tag(stringResource(R.string.battery_estimate_tag), compact = true) },
    ) {
        when (estimate) {
            is BatteryEstimate.Time -> {
                NumericText(durationString(durationText(estimate.millis, estimate.capped)), style = typography.readingStat, color = colors.ink)
                val basis = when (estimate.basis) {
                    EstimateBasis.CURRENT -> if (estimate.target == EstimateTarget.FULL) {
                        R.string.battery_estimate_basis_current_full
                    } else {
                        R.string.battery_estimate_basis_current_empty
                    }
                    EstimateBasis.LEVEL -> R.string.battery_estimate_basis_level
                    EstimateBasis.SYSTEM -> R.string.battery_estimate_basis_system
                }
                Text(stringResource(basis), style = typography.note, color = colors.inkSecondary)
                if (estimate.basis != EstimateBasis.SYSTEM && estimate.target == EstimateTarget.FULL && systemMillis != null) {
                    Text(
                        stringResource(R.string.battery_estimate_system, durationString(durationText(systemMillis))),
                        style = typography.note,
                        color = colors.inkSecondary,
                    )
                }
            }
            BatteryEstimate.Full -> Text(stringResource(R.string.battery_estimate_done), style = typography.cardTitle, color = colors.ink)
            is BatteryEstimate.Pending -> {
                NumericText(stringResource(R.string.value_missing), style = typography.readingStat, color = colors.ink)
                val reason = when (estimate.reason) {
                    EstimatePending.COLLECTING -> R.string.battery_estimate_collecting
                    EstimatePending.WAITING_FOR_LEVEL -> R.string.battery_estimate_waiting_level
                    EstimatePending.NO_NET_FLOW -> R.string.battery_estimate_no_flow
                }
                Text(stringResource(reason), style = typography.note, color = colors.inkSecondary)
            }
            BatteryEstimate.NotApplicable ->
                Text(stringResource(R.string.battery_estimate_not_applicable), style = typography.note, color = colors.inkSecondary)
            null -> NumericText(stringResource(R.string.value_missing), style = typography.readingStat, color = colors.ink)
        }
    }
}

@Composable
private fun durationString(d: DurationText): String = when (d) {
    DurationText.UnderMinute -> stringResource(R.string.battery_estimate_under_minute)
    is DurationText.Minutes -> stringResource(R.string.battery_estimate_minutes, d.minutes.toInt())
    is DurationText.HoursMinutes -> stringResource(R.string.battery_estimate_hours, d.hours.toInt(), d.minutes.toInt())
    is DurationText.OverDays -> stringResource(R.string.battery_estimate_over_days, d.days.toInt())
}

// ── 本次统计 ──

@Composable
private fun SessionSection(stats: SessionStats, onReset: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.battery_session_title),
                style = typography.secondaryButton,
                color = colors.ink,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            SmallPillButton(stringResource(R.string.battery_session_reset), onClick = onReset, enabled = !stats.isEmpty)
        }
        fun watts(w: Float?): String = w?.let { BatteryFormat.watts(it) } ?: missing
        val items = buildList {
            add(KeyValue(stringResource(R.string.battery_session_duration), if (stats.isEmpty) missing else clockText(stats.coveredNanos)))
            add(
                KeyValue(
                    stringResource(R.string.battery_session_average),
                    stats.averageWatts?.let { stringResource(R.string.battery_session_watts, watts(it)) } ?: missing,
                ),
            )
            add(
                KeyValue(
                    stringResource(R.string.battery_session_charged),
                    if (stats.isEmpty) {
                        missing
                    } else {
                        stringResource(
                            R.string.battery_session_amount,
                            BatteryFormat.milliAmpHours(stats.chargedMilliAmpHours),
                            BatteryFormat.wattHours(stats.chargedWattHours),
                        )
                    },
                ),
            )
            add(
                KeyValue(
                    stringResource(R.string.battery_session_drained),
                    if (stats.isEmpty) {
                        missing
                    } else {
                        stringResource(
                            R.string.battery_session_amount,
                            BatteryFormat.milliAmpHours(stats.drainedMilliAmpHours),
                            BatteryFormat.wattHours(stats.drainedWattHours),
                        )
                    },
                ),
            )
            add(
                KeyValue(
                    stringResource(R.string.battery_session_peak_charge),
                    stats.peakChargeWatts?.let { stringResource(R.string.battery_session_watts, watts(it)) } ?: missing,
                ),
            )
            add(
                KeyValue(
                    stringResource(R.string.battery_session_peak_drain),
                    stats.peakDrainWatts?.let { stringResource(R.string.battery_session_watts, watts(it)) } ?: missing,
                ),
            )
            add(
                KeyValue(
                    stringResource(R.string.battery_session_level_change),
                    stats.levelChange?.let { stringResource(R.string.battery_session_level_change_value, BatteryFormat.signedInt(it)) } ?: missing,
                ),
            )
            val lo = stats.minCelsius
            val hi = stats.maxCelsius
            add(
                KeyValue(
                    stringResource(R.string.battery_session_temperature_range),
                    if (lo != null && hi != null) {
                        stringResource(R.string.battery_session_temperature_range_value, BatteryFormat.celsius(lo), BatteryFormat.celsius(hi))
                    } else {
                        missing
                    },
                ),
            )
            if (stats.interruptions > 0) {
                add(
                    KeyValue(
                        stringResource(R.string.battery_session_interruptions),
                        stringResource(R.string.battery_session_interruptions_value, stats.interruptions),
                        wide = true,
                    ),
                )
            }
        }
        KeyValueGrid(items, columns = 2)
        // 大字下折成两行时平均分行，不让「零。」单独成行
        Text(stringResource(R.string.battery_session_note), style = typography.label.headingLineBreak(), color = colors.inkSecondary)
    }
}

// ── 数字写法 ──

/** 本页的数字写法：负号用 U+2212，四舍五入后为 0 的不带负号。 */
internal object BatteryFormat {
    fun watts(w: Float): String = SourceFormat.number(w, 2)
    fun milliAmps(ma: Float): String = SourceFormat.number(ma, 0)
    fun volts(v: Float): String = SourceFormat.number(v, 2)
    fun celsius(c: Float): String = SourceFormat.number(c, 1)
    fun chargerWatts(w: Float): String = SourceFormat.number(w, if (w < 10f) 1 else 0)
    fun milliAmpHours(mah: Double): String = SourceFormat.number(mah.toFloat(), if (mah < 10.0) 1 else 0)
    fun wattHours(wh: Double): String = SourceFormat.number(wh.toFloat(), if (wh < 1.0) 3 else 2)
    fun axisWatts(w: Float): String = SourceFormat.number(w, 1)

    /** 电量变化带正负号（「+3」「−1」「0」）。 */
    fun signedInt(v: Int): String = when {
        v > 0 -> "+$v"
        v < 0 -> SourceFormat.MINUS + (-v).toString()
        else -> "0"
    }
}

// ── 预览 ──

private val previewReading = BatteryReading(
    currentMilliAmps = -412f,
    state = BatteryState(
        levelPercent = 76,
        status = BatteryStatus.DISCHARGING,
        plugged = BatteryPlugged.NONE,
        health = BatteryHealth.GOOD,
        voltageVolts = 4.12f,
        temperatureCelsius = 31.4f,
        technology = "Li-poly",
        cycleCount = 214,
    ),
    timestampNanos = 0L,
    chargeCounterMicroAmpHours = 3_420_000,
)

@Composable
private fun previewChart(): TimeSeriesBuffer = remember {
    TimeSeriesBuffer.of(TRAIL_WINDOW_MILLIS, List(240) { -1.7f + 0.25f * sin(it * 0.2f) + 0.1f * sin(it * 1.3f) })
}

@Preview(name = "充电与电池 · 放电", widthDp = 390, heightDp = 1500)
@Composable
private fun BatteryDischargingPreview() {
    ToolboxTheme(reducedMotion = true) {
        BatteryScreen(
            state = BatteryUiState(
                reading = previewReading,
                stats = SessionStats(
                    startNanos = 0L,
                    coveredNanos = 205_000_000_000L,
                    drainedMilliAmpHours = 23.4,
                    drainedWattHours = 0.096,
                    powerNanos = 205_000_000_000L,
                    signedWattNanos = -1.69 * 205_000_000_000L,
                    peakDrainWatts = 2.3f,
                    minCelsius = 30.9f,
                    maxCelsius = 31.4f,
                    firstLevel = 77,
                    lastLevel = 76,
                    previous = BatterySample.of(previewReading),
                ),
                estimate = BatteryEstimate.Time(EstimateTarget.EMPTY, 22_800_000L, EstimateBasis.CURRENT),
            ),
            chart = previewChart(),
            onBack = {},
            onRecord = {},
            onRawData = {},
            onResetStats = {},
        )
    }
}

@Preview(name = "充电与电池 · 充电（窄屏大字）", widthDp = 360, heightDp = 1800, fontScale = 1.5f)
@Composable
private fun BatteryChargingPreview() {
    ToolboxTheme(reducedMotion = true) {
        val charging = previewReading.copy(
            currentMilliAmps = 1830f,
            state = previewReading.state.copy(
                status = BatteryStatus.CHARGING,
                plugged = BatteryPlugged.USB,
                maxChargingMicroAmps = 3_000_000,
                maxChargingMicroVolts = 9_000_000,
            ),
            chargeTimeRemainingMillis = 3_900_000L,
        )
        BatteryScreen(
            state = BatteryUiState(
                reading = charging,
                estimate = BatteryEstimate.Pending(EstimateTarget.FULL, EstimatePending.COLLECTING),
            ),
            chart = previewChart(),
            onBack = {},
            onRecord = {},
            onRawData = {},
            onResetStats = {},
            recording = RecorderState.Recording("p", 83_000_000_000L, 83, 6_120),
        )
    }
}

@Preview(name = "充电与电池 · 不上报电流", widthDp = 390, heightDp = 1400)
@Composable
private fun BatteryNoCurrentPreview() {
    ToolboxTheme(reducedMotion = true) {
        BatteryScreen(
            state = BatteryUiState(
                reading = previewReading.copy(currentMilliAmps = null, chargeCounterMicroAmpHours = null),
                estimate = BatteryEstimate.Pending(EstimateTarget.EMPTY, EstimatePending.WAITING_FOR_LEVEL),
            ),
            chart = remember { TimeSeriesBuffer(capacity = 4) },
            onBack = {},
            onRecord = {},
            onRawData = {},
            onResetStats = {},
        )
    }
}
