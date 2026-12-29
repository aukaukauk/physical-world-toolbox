package dev.toolbox.feature.battery

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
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
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.SmoothCornerCovers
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
 * @param state 不先取值：读数一秒来四次，数字由写它的控件自己读，页面只在版式要变时重排。
 * @param chart 功率曲线的缓冲，由入口按 ViewModel 的快照更新，只重画图表。
 */
@Composable
fun BatteryScreen(
    state: State<BatteryUiState>,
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
    val present by rememberStructure(state) { state.value.present }
    val canRecord by rememberStructure(state) { state.value.canRecord }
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
                enabled = canRecord,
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
        if (!present) {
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
                    BatteryCards(state)
                    SessionTiles(state)
                    SettingGroup { LinkRow(stringResource(R.string.battery_details), onClick = { details = true }) }
                }
            }
        }
    }
}

/** 「详细数据」那一层：电池和电源、估算和依据、本次统计。 */
@Composable
private fun BatteryDetails(state: State<BatteryUiState>, onResetStats: () -> Unit) {
    SourceGrid(state)
    EstimateCard(state)
    SessionSection(state, onResetStats)
    NoteBar(stringResource(R.string.battery_reference), label = stringResource(R.string.ui_note_reference))
}

// ── 主读数区 ──

/**
 * 功率和铺满整宽的功率曲线。样子同主读数区（[dev.toolbox.ui.components.InstrumentPanel]），但曲线贴着底边和左右两边、
 * 一直在变：不按圆角裁切，画成方的再用页面底色盖住四个角（[SmoothCornerCovers]）。
 */
@Composable
private fun PowerPanel(state: State<BatteryUiState>, chart: TimeSeriesBuffer) {
    val colors = ToolboxTheme.colors
    val container = Category.DEVICE.color.container
    val shape = ToolboxTheme.shapes.panel
    val corners = remember { SmoothCornerCovers() }
    val resources = LocalResources.current
    val missing = stringResource(R.string.value_missing)
    val noCurrent by rememberStructure(state) { state.value.currentUnsupported }
    val watts = { state.value.signedWatts?.let { BatteryFormat.watts(it) } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawWithContent {
                clipRect {
                    drawRect(container)
                    this@drawWithContent.drawContent()
                }
                corners.draw(this, shape, colors.background)
            },
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        HeroReading(
            value = watts,
            unit = stringResource(R.string.battery_unit_watt),
            modifier = Modifier
                .padding(start = ToolboxDimens.PanelPadding, top = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding)
                .spoken(clear = false) { watts()?.let { resources.getString(R.string.battery_power_description, it) } ?: missing },
        )
        if (noCurrent) {
            Text(
                stringResource(R.string.battery_no_current),
                modifier = Modifier.padding(start = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding, bottom = ToolboxDimens.PanelPadding),
                style = ToolboxTheme.typography.bodyStrong,
                color = colors.ink,
            )
        } else {
            PowerCurve(chart)
        }
    }
}

/**
 * 功率曲线。攒了多久就画多久，一直铺满整宽，满 10 分钟后开始往左推。
 * 头 10 分钟里时间窗跟着每条读数变，所以单独成一个函数：变了只重组这一张图，不带着主读数一起。
 */
@Composable
private fun PowerCurve(chart: TimeSeriesBuffer) {
    val line = ChartLines.primary
    val window by rememberStructure(chart) {
        chart.version
        trailWindowMillis(if (chart.isEmpty) null else chart.timeAt(0), chart.latestTime)
    }
    TimeSeriesChart(
        data = chart,
        lines = remember(line) { listOf(line) },
        contentDescription = stringResource(R.string.battery_chart_description),
        windowMillis = window,
        range = CurveRange,
        emptyText = null,
        height = 130.dp,
        fill = ToolboxTheme.colors.card.copy(alpha = 0.5f),
    )
}

/** 纵轴至少这么宽（W）：功率几乎不变时不把零点几瓦的抖动放大成满屏锯齿。 */
private const val CHART_MIN_SPAN_WATTS = 0.5f

private val CurveRange = ChartRange.Auto(minSpan = CHART_MIN_SPAN_WATTS)

// ── 电量 ──

/** 电量、还能用多久（或多久充满），下面一条按电量填的横条。 */
@Composable
private fun LevelTile(state: State<BatteryUiState>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val category = Category.DEVICE.color.container
    val resources = LocalResources.current
    val level by rememberStructure(state) { state.value.reading?.state?.levelPercent }
    // 估的毫秒数每条读数都变，写成「几小时几分」以后一分钟才变一次
    val outlook by rememberStructure(state, resources) { outlookText(state.value, resources) }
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
            Text(outlook, style = typography.label, color = colors.inkSecondary)
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(16.dp),
        ) {
            val corner = CornerRadius(size.height / 2)
            drawRoundRect(colors.track, cornerRadius = corner)
            // 电量很低时也留一个圆头的宽度
            val percent = level ?: 0
            if (percent > 0) {
                val width = (size.width * percent / 100f).coerceIn(size.height, size.width)
                drawRoundRect(category, size = Size(width, size.height), cornerRadius = corner)
            }
        }
    }
}

/** 电量右边的一句：多久用完、多久充满；估不出来时说现在怎样。依据和原因在「详细数据」里。 */
private fun outlookText(state: BatteryUiState, resources: Resources): String = when (val estimate = state.estimate) {
    is BatteryEstimate.Time -> resources.getString(
        if (estimate.target == EstimateTarget.FULL) R.string.battery_outlook_full else R.string.battery_outlook_empty,
        durationString(durationText(estimate.millis, estimate.capped), resources),
    )
    BatteryEstimate.Full -> resources.getString(R.string.battery_estimate_done)
    is BatteryEstimate.Pending -> resources.getString(
        if (estimate.reason == EstimatePending.NO_NET_FLOW) R.string.battery_outlook_steady else R.string.battery_outlook_pending,
    )
    BatteryEstimate.NotApplicable -> if (state.isPlugged) resources.getString(R.string.battery_outlook_plugged) else ""
    null -> ""
}

/** 接着电源（不管是不是在充电）。 */
private val BatteryUiState.isPlugged: Boolean
    get() = reading?.state?.plugged.let { it != null && it != BatteryPlugged.NONE }

// ── 读数 ──

@Composable
private fun BatteryCards(state: State<BatteryUiState>) {
    val missing = stringResource(R.string.value_missing)
    val resources = LocalResources.current
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.battery_temperature),
            value = {
                val celsius = state.value.reading?.state?.temperatureCelsius
                celsius?.let { resources.getString(R.string.battery_temperature_value, BatteryFormat.celsius(it)) } ?: missing
            },
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.battery_current),
            value = {
                val milliAmps = state.value.reading?.currentMilliAmps
                milliAmps?.let { resources.getString(R.string.battery_current_value, BatteryFormat.milliAmps(it)) } ?: missing
            },
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.battery_voltage),
            value = {
                val volts = state.value.reading?.state?.voltageVolts
                volts?.let { resources.getString(R.string.battery_voltage_value, BatteryFormat.volts(it)) } ?: missing
            },
            size = ReadingCardSize.Small,
        )
    }
}

/** 打开这一页以来充进（没接电源时是放出）多少，和循环次数。 */
@Composable
private fun SessionTiles(state: State<BatteryUiState>) {
    val plugged by rememberStructure(state) { state.value.isPlugged }
    val cycles by rememberStructure(state) { state.value.reading?.state?.cycleCount?.toString() }
    ReadingCardRow {
        ReadingTile(
            label = stringResource(if (plugged) R.string.battery_session_charged_now else R.string.battery_session_drained_now),
            value = { sessionAmount(state.value) },
            unit = stringResource(R.string.battery_unit_mah),
        )
        ReadingTile(stringResource(R.string.battery_cycles), cycles, null)
    }
}

/** 接着电源时是充进的，没接时是放出的；还没有读数、本机不上报电流时为 null。 */
private fun sessionAmount(state: BatteryUiState): String? {
    val stats = state.stats
    if (stats.isEmpty || state.currentUnsupported) return null
    return BatteryFormat.milliAmpHours(if (state.isPlugged) stats.chargedMilliAmpHours else stats.drainedMilliAmpHours)
}

// ── 详细数据 ──

/** 充电状态、健康、电源、电池类型、充电器声明的上限。 */
@Composable
private fun SourceGrid(state: State<BatteryUiState>) {
    val resources = LocalResources.current
    // 这几项来自系统广播，几十秒才变一次；读数每来一条，拼出来还是一样的就不往下重组
    val items by rememberStructure(state, resources) { sourceItems(state.value, resources) }
    KeyValueGrid(items = items, columns = 2)
}

private fun sourceItems(state: BatteryUiState, resources: Resources): List<KeyValue> {
    val missing = resources.getString(R.string.value_missing)
    val battery = state.reading?.state
    val charger = state.charger
    val chargerText = when {
        charger == null -> missing
        charger.assumedVolts -> resources.getString(R.string.battery_charger_limit_assumed, BatteryFormat.chargerWatts(charger.watts))
        else -> resources.getString(R.string.battery_charger_limit_value, BatteryFormat.chargerWatts(charger.watts))
    }
    return listOf(
        KeyValue(resources.getString(R.string.battery_status), battery?.status?.let { resources.getString(it.label) } ?: missing),
        KeyValue(resources.getString(R.string.battery_power_source), battery?.plugged?.let { resources.getString(it.label) } ?: missing),
        KeyValue(resources.getString(R.string.battery_health), battery?.health?.let { resources.getString(it.label) } ?: missing),
        KeyValue(resources.getString(R.string.battery_technology), battery?.technology ?: missing),
        KeyValue(resources.getString(R.string.battery_charger_limit), chargerText, wide = true),
    )
}

// ── 估算 ──

/**
 * 估算那张卡片写的东西。[estimate] 里的毫秒数每条读数都变，写出来的时间（[time]、[system]）一分钟才变一次：
 * 毫秒数清零、只比写出来的，没变就不重排。
 */
private data class ShownEstimate(val estimate: BatteryEstimate?, val time: DurationText?, val system: DurationText?)

private fun shownEstimate(state: BatteryUiState): ShownEstimate {
    val estimate = state.estimate
    val timed = estimate as? BatteryEstimate.Time
    return ShownEstimate(
        estimate = timed?.copy(millis = 0L) ?: estimate,
        time = timed?.let { durationText(it.millis, it.capped) },
        system = state.reading?.chargeTimeRemainingMillis?.let { durationText(it) },
    )
}

@Composable
private fun EstimateCard(state: State<BatteryUiState>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val resources = LocalResources.current
    val shown by rememberStructure(state) { shownEstimate(state.value) }
    val (estimate, time, system) = shown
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
                NumericText(time?.let { durationString(it, resources) }.orEmpty(), style = typography.readingStat, color = colors.ink)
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
                if (estimate.basis != EstimateBasis.SYSTEM && estimate.target == EstimateTarget.FULL && system != null) {
                    Text(
                        stringResource(R.string.battery_estimate_system, durationString(system, resources)),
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

private fun durationString(d: DurationText, resources: Resources): String = when (d) {
    DurationText.UnderMinute -> resources.getString(R.string.battery_estimate_under_minute)
    is DurationText.Minutes -> resources.getString(R.string.battery_estimate_minutes, d.minutes.toInt())
    is DurationText.HoursMinutes -> resources.getString(R.string.battery_estimate_hours, d.hours.toInt(), d.minutes.toInt())
    is DurationText.OverDays -> resources.getString(R.string.battery_estimate_over_days, d.days.toInt())
}

// ── 本次统计 ──

@Composable
private fun SessionSection(state: State<BatteryUiState>, onReset: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val resources = LocalResources.current
    val empty by rememberStructure(state) { state.value.stats.isEmpty }
    // 八九项里一秒只有一两项变：写出来都一样时不往下重组
    val items by rememberStructure(state, resources) { sessionItems(state.value.stats, resources) }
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
            SmallPillButton(stringResource(R.string.battery_session_reset), onClick = onReset, enabled = !empty)
        }
        KeyValueGrid(items, columns = 2)
        // 大字下折成两行时平均分行，不让「零。」单独成行
        Text(stringResource(R.string.battery_session_note), style = typography.label.headingLineBreak(), color = colors.inkSecondary)
    }
}

/** 本次统计的各项；还没有读数、本机不上报的写「—」，没中断过时没有「中断」那一项。 */
private fun sessionItems(stats: SessionStats, resources: Resources): List<KeyValue> {
    val missing = resources.getString(R.string.value_missing)
    fun watts(w: Float?): String = w?.let { resources.getString(R.string.battery_session_watts, BatteryFormat.watts(it)) } ?: missing
    fun amount(milliAmpHours: Double, wattHours: Double): String = if (stats.isEmpty) {
        missing
    } else {
        resources.getString(R.string.battery_session_amount, BatteryFormat.milliAmpHours(milliAmpHours), BatteryFormat.wattHours(wattHours))
    }
    val lo = stats.minCelsius
    val hi = stats.maxCelsius
    return buildList {
        fun item(@StringRes label: Int, value: String, wide: Boolean = false) = add(KeyValue(resources.getString(label), value, wide))
        item(R.string.battery_session_duration, if (stats.isEmpty) missing else clockText(stats.coveredNanos))
        item(R.string.battery_session_average, watts(stats.averageWatts))
        item(R.string.battery_session_charged, amount(stats.chargedMilliAmpHours, stats.chargedWattHours))
        item(R.string.battery_session_drained, amount(stats.drainedMilliAmpHours, stats.drainedWattHours))
        item(R.string.battery_session_peak_charge, watts(stats.peakChargeWatts))
        item(R.string.battery_session_peak_drain, watts(stats.peakDrainWatts))
        item(
            R.string.battery_session_level_change,
            stats.levelChange?.let { resources.getString(R.string.battery_session_level_change_value, BatteryFormat.signedInt(it)) } ?: missing,
        )
        item(
            R.string.battery_session_temperature_range,
            if (lo != null && hi != null) {
                resources.getString(R.string.battery_session_temperature_range_value, BatteryFormat.celsius(lo), BatteryFormat.celsius(hi))
            } else {
                missing
            },
        )
        if (stats.interruptions > 0) {
            item(
                R.string.battery_session_interruptions,
                resources.getString(R.string.battery_session_interruptions_value, stats.interruptions),
                wide = true,
            )
        }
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
            state = rememberUpdatedState(previewState),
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
            state = rememberUpdatedState(
                BatteryUiState(
                    reading = charging,
                    estimate = BatteryEstimate.Pending(EstimateTarget.FULL, EstimatePending.COLLECTING),
                ),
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
            state = rememberUpdatedState(
                BatteryUiState(
                    reading = previewReading.copy(currentMilliAmps = null, chargeCounterMicroAmpHours = null),
                    estimate = BatteryEstimate.Pending(EstimateTarget.EMPTY, EstimatePending.WAITING_FOR_LEVEL),
                ),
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
            state = rememberUpdatedState(BatteryUiState(present = false)),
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
            BatteryDetails(rememberUpdatedState(previewState), onResetStats = {})
        }
    }
}
