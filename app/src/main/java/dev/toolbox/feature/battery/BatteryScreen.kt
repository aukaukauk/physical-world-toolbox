package dev.toolbox.feature.battery

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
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
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.LinkRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SettingGroup
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlin.math.sin

/**
 * 充电与电池页面（无状态）。
 *
 * 一屏看完：带正负号的功率和铺满整宽的功率曲线（负的就是在放电，不另写状态）、电量和还能用多久、
 * 温度 / 电流 / 电压、这次充放了多少和循环次数。其余的（健康、充电器、估算依据、本次统计）在「详细数据」那一层。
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
    var details by rememberSaveable { mutableStateOf(false) }
    val category = Category.DEVICE.color
    val motion = ToolboxTheme.motion
    BackHandler(enabled = details) { details = false }
    ToolScaffold(
        title = stringResource(if (details) R.string.battery_details else R.string.tool_battery),
        onBack = { if (details) details = false else onBack() },
        backContentDescription = stringResource(if (details) R.string.battery_details_back else R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.battery_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        depth = if (details) 1 else 0,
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
        AnimatedContent(targetState = details, transitionSpec = { motion.pageSwap() }, label = "battery-depth") { deeper ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                if (deeper) {
                    BatteryDetails(state, onResetStats)
                } else {
                    PowerPanel(state, chart)
                    LevelTile(state)
                    BatteryCards(state.reading)
                    SessionTiles(state)
                    SettingGroup { LinkRow(stringResource(R.string.battery_details), onClick = { details = true }) }
                }
            }
        }
    }
}

/** 「详细数据」那一层：电池和电源、估算和依据、本次统计。 */
@Composable
private fun BatteryDetails(state: BatteryUiState, onResetStats: () -> Unit) {
    SourceGrid(state)
    EstimateCard(state.estimate, state.reading?.chargeTimeRemainingMillis)
    SessionSection(state.stats, onResetStats)
    NoteBar(stringResource(R.string.battery_reference), label = stringResource(R.string.ui_note_reference))
}

// ── 主读数区 ──

/** 功率和铺满整宽的功率曲线。 */
@Composable
private fun PowerPanel(state: BatteryUiState, chart: TimeSeriesBuffer) {
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(
        containerColor = Category.DEVICE.color.container,
        contentPadding = PaddingValues(0.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val watts = state.signedWatts?.let { BatteryFormat.watts(it) }
        val description = watts?.let { stringResource(R.string.battery_power_description, it) } ?: missing
        HeroReading(
            value = watts ?: missing,
            unit = stringResource(R.string.battery_unit_watt),
            modifier = Modifier
                .padding(start = ToolboxDimens.PanelPadding, top = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding)
                .semantics(mergeDescendants = true) { contentDescription = description },
        )
        if (state.currentUnsupported) {
            Text(
                stringResource(R.string.battery_no_current),
                modifier = Modifier.padding(start = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding, bottom = ToolboxDimens.PanelPadding),
                style = ToolboxTheme.typography.bodyStrong,
                color = colors.ink,
            )
        } else {
            // 攒了多久就画多久，曲线一直铺满整宽，满 10 分钟后开始往左推
            val window by remember(chart) {
                derivedStateOf {
                    chart.version
                    trailWindowMillis(if (chart.isEmpty) null else chart.timeAt(0), chart.latestTime)
                }
            }
            TimeSeriesChart(
                data = chart,
                lines = listOf(ChartLines.primary),
                contentDescription = stringResource(R.string.battery_chart_description),
                windowMillis = window,
                range = remember { ChartRange.Auto(minSpan = CHART_MIN_SPAN_WATTS) },
                emptyText = null,
                height = 130.dp,
                fill = colors.card.copy(alpha = 0.5f),
            )
        }
    }
}

/** 纵轴至少这么宽（W）：功率几乎不变时不把零点几瓦的抖动放大成满屏锯齿。 */
private const val CHART_MIN_SPAN_WATTS = 0.5f

// ── 电量 ──

/** 电量、还能用多久（或多久充满），下面一条按电量填的横条。 */
@Composable
private fun LevelTile(state: BatteryUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val category = Category.DEVICE.color.container
    val level = state.reading?.state?.levelPercent
    Column(
        Modifier
            .whiteTile()
            .semantics(mergeDescendants = true) { }
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 大字体下一行放不下时，时间折到下一行
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            FadingReading(
                value = level?.let { stringResource(R.string.battery_level_value, it) },
                unit = null,
                style = typography.readingCardLarge,
                unitStyle = typography.cardTitle,
                modifier = Modifier.padding(end = 12.dp),
            )
            Text(outlookText(state), style = typography.label, color = colors.inkSecondary)
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(16.dp),
        ) {
            val corner = CornerRadius(size.height / 2)
            drawRoundRect(colors.track, cornerRadius = corner)
            // 电量很低时也留一个圆头的宽度
            if (level != null && level > 0) {
                val width = (size.width * level / 100f).coerceIn(size.height, size.width)
                drawRoundRect(category, size = Size(width, size.height), cornerRadius = corner)
            }
        }
    }
}

/** 电量右边的一句：多久用完、多久充满；估不出来时说现在怎样。依据和原因在「详细数据」里。 */
@Composable
private fun outlookText(state: BatteryUiState): String = when (val estimate = state.estimate) {
    is BatteryEstimate.Time -> stringResource(
        if (estimate.target == EstimateTarget.FULL) R.string.battery_outlook_full else R.string.battery_outlook_empty,
        durationString(durationText(estimate.millis, estimate.capped)),
    )
    BatteryEstimate.Full -> stringResource(R.string.battery_estimate_done)
    is BatteryEstimate.Pending -> stringResource(
        if (estimate.reason == EstimatePending.NO_NET_FLOW) R.string.battery_outlook_steady else R.string.battery_outlook_pending,
    )
    BatteryEstimate.NotApplicable -> {
        val plugged = state.reading?.state?.plugged
        if (plugged != null && plugged != BatteryPlugged.NONE) stringResource(R.string.battery_outlook_plugged) else ""
    }
    null -> ""
}

// ── 读数 ──

@Composable
private fun BatteryCards(reading: BatteryReading?) {
    val missing = stringResource(R.string.value_missing)
    val battery = reading?.state
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.battery_temperature),
            value = battery?.temperatureCelsius?.let { stringResource(R.string.battery_temperature_value, BatteryFormat.celsius(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.battery_current),
            value = reading?.currentMilliAmps?.let { stringResource(R.string.battery_current_value, BatteryFormat.milliAmps(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.battery_voltage),
            value = battery?.voltageVolts?.let { stringResource(R.string.battery_voltage_value, BatteryFormat.volts(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 打开这一页以来充进（没接电源时是放出）多少，和循环次数。 */
@Composable
private fun SessionTiles(state: BatteryUiState) {
    val battery = state.reading?.state
    val stats = state.stats
    val plugged = battery?.plugged != null && battery.plugged != BatteryPlugged.NONE
    val amount = if (plugged) stats.chargedMilliAmpHours else stats.drainedMilliAmpHours
    ReadingCardRow {
        ReadingTile(
            label = stringResource(if (plugged) R.string.battery_session_charged_now else R.string.battery_session_drained_now),
            value = if (stats.isEmpty || state.currentUnsupported) null else BatteryFormat.milliAmpHours(amount),
            unit = stringResource(R.string.battery_unit_mah),
        )
        ReadingTile(stringResource(R.string.battery_cycles), battery?.cycleCount?.toString(), null)
    }
}

// ── 详细数据 ──

/** 充电状态、健康、电源、电池类型、充电器声明的上限。 */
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
            KeyValue(stringResource(R.string.battery_status), battery?.status?.let { stringResource(it.label) } ?: missing),
            KeyValue(stringResource(R.string.battery_power_source), battery?.plugged?.let { stringResource(it.label) } ?: missing),
            KeyValue(stringResource(R.string.battery_health), battery?.health?.let { stringResource(it.label) } ?: missing),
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

private val previewState = BatteryUiState(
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
)

@Composable
private fun previewChart(): TimeSeriesBuffer = remember {
    TimeSeriesBuffer.of(TRAIL_WINDOW_MILLIS, List(240) { -1.7f + 0.25f * sin(it * 0.2f) + 0.1f * sin(it * 1.3f) })
}

@Preview(name = "充电与电池 · 放电", widthDp = 373, heightDp = 812)
@Composable
private fun BatteryDischargingPreview() {
    ToolboxTheme(reducedMotion = true) {
        BatteryScreen(
            state = previewState,
            chart = previewChart(),
            onBack = {},
            onRecord = {},
            onRawData = {},
            onResetStats = {},
        )
    }
}

@Preview(name = "充电与电池 · 充电（窄屏大字）", widthDp = 360, heightDp = 1200, fontScale = 1.5f)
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

@Preview(name = "充电与电池 · 不上报电流", widthDp = 390, heightDp = 850)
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

@Preview(name = "充电与电池 · 没有电池", widthDp = 390, heightDp = 500)
@Composable
private fun BatteryAbsentPreview() {
    ToolboxTheme(reducedMotion = true) {
        BatteryScreen(
            state = BatteryUiState(present = false),
            chart = remember { TimeSeriesBuffer(capacity = 4) },
            onBack = {},
            onRecord = {},
            onRawData = {},
            onResetStats = {},
        )
    }
}

@Preview(name = "充电与电池 · 详细数据", widthDp = 390, heightDp = 1000)
@Composable
private fun BatteryDetailsPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(
            Modifier
                .background(ToolboxTheme.colors.background)
                .padding(ToolboxDimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact),
        ) {
            BatteryDetails(previewState, onResetStats = {})
        }
    }
}
