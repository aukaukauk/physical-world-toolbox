package dev.toolbox.feature.gnsstime

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 卫星授时入口。签名固定，导航图直接调用。 */
@Composable
fun GnssTimeRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel {
        GnssTimeViewModel(it.sources.gnssMeasurements, it.sources.location, context, it.hardware.has(Hardware.SPEAKER))
    }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    AudioPageEffects(playing = state.ticking, onStop = vm::stopTick)
    GnssTimeScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggleTick = vm::toggleTick,
        onRawData = { nav.openDataSource(DataSourceId.GNSS_MEASUREMENTS) },
    )
}

/** 卫星授时页面（无状态）。 */
@Composable
fun GnssTimeScreen(
    state: GnssTimeUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggleTick: () -> Unit,
    onRawData: () -> Unit,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 开始 / 停止嘀声各一下，按状态出
    ToggleHaptic(on = state.ticking, origin = "gnsstime")
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val ready = permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_gnss_time),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.gnsstime_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.gnssPresent) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(if (state.ticking) R.string.gnsstime_tick_stop else R.string.gnsstime_tick_start),
                            onClick = onToggleTick,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.ticking,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = ready && state.tickButtonEnabled,
                        )
                    },
                    secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.gnsstime_info_title),
                closeContentDescription = stringResource(R.string.gnsstime_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.gnsstime_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.gnsstime_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.gnsstime_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.gnsstime_info_failure)),
                ),
            )
        },
    ) {
        if (!state.gnssPresent) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.gnsstime_status_unsupported))
                Text(stringResource(R.string.gnsstime_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.gnsstime_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }

        // 权限提示和钟差读数之间换：只按种类换，每秒的读数不触发；权限提示带着当时的权限状态
        val panel = if (ready) GnssTimePanel.CLOCK else GnssTimePanel.PROMPT
        FollowedBy(
            value = state.tickNotice.takeIf { ready },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                PanelSwap(target = panel to permission, key = { it.first }) { (shown, shownPermission) ->
                    when (shown) {
                        GnssTimePanel.PROMPT -> PermissionPrompt(
                            state = shownPermission,
                            rationale = stringResource(R.string.gnsstime_rationale),
                            onAction = onPermissionAction,
                            containerColor = category.container,
                        )
                        GnssTimePanel.CLOCK -> ClockPanel(state.reading)
                    }
                }
            },
        ) { notice ->
            val text = when (notice) {
                TickNotice.EXTERNAL -> stringResource(R.string.gnsstime_tick_external)
                TickNotice.ROUTED_AWAY -> stringResource(R.string.gnsstime_tick_routed_away)
                TickNotice.EXPIRED -> stringResource(R.string.gnsstime_tick_expired)
                TickNotice.STOPPED -> state.stopReason?.message?.let { stringResource(it) }.orEmpty()
            }
            NoteBar(text = text, label = stringResource(R.string.ui_note_caution))
        }

        val reading = if (ready) state.reading else GnssTimeReading()
        ClockCards(reading)
        OffsetChart(reading)
        KeyValueGrid(details(reading), columns = 2)
        NoteBar(text = stringResource(R.string.gnsstime_limit), label = stringResource(R.string.ui_note_limit))
    }
}

/** 主读数区放什么。 */
private enum class GnssTimePanel { PROMPT, CLOCK }

/** 主读数区：状态标签、钟差、一句话结论。 */
@Composable
private fun ClockPanel(reading: GnssTimeReading) {
    val category = Category.POSITION.color
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(
            when (reading.phase) {
                TimePhase.LOCKED ->
                    stringResource(if (reading.unpaired) R.string.gnsstime_chip_locked_unpaired else R.string.gnsstime_chip_locked)
                TimePhase.COARSE -> stringResource(R.string.gnsstime_chip_coarse)
                TimePhase.LOST -> stringResource(R.string.gnsstime_chip_lost, reading.lostSeconds)
                TimePhase.WAITING -> stringResource(R.string.gnsstime_chip_waiting)
            },
        )
        // 没配对时只准到约 0.1 秒，和粗略模式一样按秒、一位小数显示
        val offset = reading.offsetNanos?.takeIf { reading.hasOffset }
            ?.let { GnssTimeFormat.offset(it, coarse = reading.coarse || reading.unpaired) }
        val description = if (offset != null) {
            stringResource(
                R.string.gnsstime_offset_description,
                offset.value,
                stringResource(if (offset.seconds) R.string.gnsstime_unit_s_spoken else R.string.gnsstime_unit_ms_spoken),
            )
        } else {
            stringResource(R.string.gnsstime_offset_missing_description)
        }
        HeroReading(
            value = offset?.value ?: missing,
            unit = stringResource(if (offset?.seconds == true) R.string.gnsstime_unit_s else R.string.gnsstime_unit_ms),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        Text(
            text = statusText(reading),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
        if (reading.leapHint) {
            Text(stringResource(R.string.gnsstime_leap_hint), style = typography.bodyStrong, color = category.onContainerSecondary)
        }
    }
}

/** 主读数下面那一句：快多少、慢多少、分不出，或者还在等。 */
@Composable
private fun statusText(reading: GnssTimeReading): String {
    val offset = reading.offsetNanos?.takeIf { reading.hasOffset }
        ?: return stringResource(R.string.gnsstime_searching, reading.waitedSeconds.toString())
    val magnitude = GnssTimeFormat.offset(offset, coarse = reading.coarse || reading.unpaired, signed = false)
    return when (GnssTimeMath.verdict(offset, reading.jitterNanos, reading.coarse, reading.unpaired)) {
        OffsetVerdict.FAST -> stringResource(
            if (magnitude.seconds) R.string.gnsstime_fast_seconds else R.string.gnsstime_fast,
            magnitude.value,
        )
        OffsetVerdict.SLOW -> stringResource(
            if (magnitude.seconds) R.string.gnsstime_slow_seconds else R.string.gnsstime_slow,
            magnitude.value,
        )
        OffsetVerdict.SAME -> stringResource(if (reading.coarse) R.string.gnsstime_same_coarse else R.string.gnsstime_same)
        OffsetVerdict.WITHIN_JITTER -> stringResource(R.string.gnsstime_within_jitter)
        OffsetVerdict.UNPAIRED -> stringResource(R.string.gnsstime_unpaired_verdict)
    }
}

/** 卫星时间（手机时区）、UTC、闰秒三格。时间每到卫星整秒跳一次（刷新节拍在 ViewModel 里对齐）。 */
@Composable
private fun ClockCards(reading: GnssTimeReading) {
    val missing = stringResource(R.string.value_missing)
    val millis = reading.satelliteUnixMillis?.takeIf { reading.phase != TimePhase.WAITING }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.gnsstime_satellite_time),
            value = millis?.let { GnssTimeFormat.clock(it, reading.zoneOffsetSeconds) } ?: missing,
            dark = true,
            size = ReadingCardSize.Small,
            caption = millis?.let { GnssTimeFormat.utcOffset(reading.zoneOffsetSeconds) },
        )
        ReadingCard(
            label = stringResource(R.string.gnsstime_utc),
            value = millis?.let { GnssTimeFormat.clock(it) } ?: missing,
            size = ReadingCardSize.Small,
        )
        val leap = reading.leapSeconds
        ReadingCard(
            label = stringResource(R.string.gnsstime_leap),
            value = leap?.let { stringResource(R.string.gnsstime_leap_value, it) } ?: missing,
            size = ReadingCardSize.Small,
            caption = leap?.let {
                stringResource(if (reading.leapReported) R.string.gnsstime_leap_reported else R.string.gnsstime_leap_default)
            },
        )
    }
}

/** 最近十分钟的钟差（毫秒）。点列在状态里，变了就整段换进缓冲。 */
@Composable
private fun OffsetChart(reading: GnssTimeReading) {
    val points = reading.points
    val buffer = remember { TimeSeriesBuffer(capacity = CHART_CAPACITY) }
    LaunchedEffect(points) {
        buffer.replaceAll(points.size, { points[it].ertNanos / 1_000_000L }, { _, i -> points[i].offsetNanos / 1e6f })
    }
    ChartCard(
        title = stringResource(R.string.gnsstime_chart_title),
        legend = { ChartLegend(stringResource(R.string.gnsstime_chart_legend)) },
    ) {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.gnsstime_chart_description),
            windowMillis = CHART_WINDOW_MILLIS,
            range = ChartRange.Auto(minSpan = 4f),
            emptyText = stringResource(R.string.ui_chart_no_data),
            // 纵轴自适应、不含 0（钟差约 1 秒时加 0 线会把曲线压扁）：靠刻度数字读出数值和正负
            yLabels = GnssTimeFormat::axisMillis,
        )
    }
}

/** 其余读数：GPS 周和周内秒、各项不确定度、抖动、走时快慢、晶振频偏、网络对时。 */
@Composable
private fun details(reading: GnssTimeReading): List<KeyValue> {
    val missing = stringResource(R.string.value_missing)
    val items = mutableListOf(
        KeyValue(stringResource(R.string.gnsstime_detail_week), reading.gpsWeek?.toString() ?: missing),
        KeyValue(stringResource(R.string.gnsstime_detail_tow), reading.towSeconds?.let(GnssTimeFormat::tow) ?: missing),
        KeyValue(
            stringResource(R.string.gnsstime_detail_bias_uncertainty),
            reading.biasUncertaintyNanos?.let { stringResource(R.string.gnsstime_plus_minus_ns, GnssTimeFormat.magnitude(it)) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.gnsstime_detail_pair_uncertainty),
            when {
                reading.paired == false -> stringResource(R.string.gnsstime_unpaired)
                reading.pairUncertaintyNanos != null ->
                    stringResource(R.string.gnsstime_plus_minus_ms, GnssTimeFormat.millis(reading.pairUncertaintyNanos))
                else -> missing
            },
        ),
        KeyValue(
            stringResource(R.string.gnsstime_detail_jitter),
            reading.jitterNanos?.let { stringResource(R.string.gnsstime_plus_minus_ms, GnssTimeFormat.millis(it.toDouble())) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.gnsstime_detail_drift),
            reading.driftMsPerHour?.let { stringResource(R.string.gnsstime_ms_per_hour, GnssTimeFormat.signedTenths(it)) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.gnsstime_detail_receiver_drift),
            reading.receiverDriftPpb?.let { stringResource(R.string.gnsstime_ppb, GnssTimeFormat.signedTenths(it)) } ?: missing,
        ),
    )
    // 网络对时：Android 13 起、系统对过时才有这一格
    reading.networkDiffNanos?.let {
        val text = GnssTimeFormat.offset(it, coarse = false)
        items += KeyValue(
            stringResource(R.string.gnsstime_detail_network),
            stringResource(if (text.seconds) R.string.gnsstime_value_s else R.string.gnsstime_value_ms, text.value),
        )
    }
    return items
}

/** 曲线：十分钟，每秒最多一个点，加上余量。 */
private const val CHART_WINDOW_MILLIS = 600_000L
private const val CHART_CAPACITY = 700

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

private val previewPoints = List(300) { i ->
    OffsetPoint(ertNanos = i * 1_000_000_000L, offsetNanos = 3_000_000L + (i % 7 - 3) * 400_000L + i * 2_000L)
}

private val lockedReading = GnssTimeReading(
    phase = TimePhase.LOCKED,
    offsetNanos = 3_000_000L,
    jitterNanos = 1_200_000L,
    driftMsPerHour = 2.4,
    waitedSeconds = 40,
    satelliteUnixMillis = 1_764_770_040_000L,
    zoneOffsetSeconds = 8 * 3_600,
    leapSeconds = 18,
    leapReported = true,
    gpsWeek = 2_396,
    towSeconds = 252_818.0,
    biasUncertaintyNanos = 18.5,
    paired = true,
    pairUncertaintyNanos = 2_500_000.0,
    receiverDriftPpb = -41.3,
    networkDiffNanos = 4_000_000L,
    points = previewPoints,
)

@Composable
private fun GnssTimePreview(state: GnssTimeUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        GnssTimeScreen(state, permission, {}, {}, {}, {})
    }
}

@Preview(name = "卫星授时 · 已对上", widthDp = 390, heightDp = 1300)
@Composable
private fun GnssTimeLockedPreview() = GnssTimePreview(GnssTimeUiState(reading = lockedReading, ticking = true))

@Preview(name = "卫星授时 · 等待中", widthDp = 390, heightDp = 1300)
@Composable
private fun GnssTimeWaitingPreview() = GnssTimePreview(GnssTimeUiState(reading = GnssTimeReading(waitedSeconds = 24)))

@Preview(name = "卫星授时 · 粗略", widthDp = 390, heightDp = 1300)
@Composable
private fun GnssTimeCoarsePreview() = GnssTimePreview(
    GnssTimeUiState(
        reading = GnssTimeReading(
            phase = TimePhase.COARSE,
            coarse = true,
            offsetNanos = 320_000_000L,
            satelliteUnixMillis = 1_764_770_040_000L,
            zoneOffsetSeconds = 8 * 3_600,
        ),
    ),
)

@Preview(name = "卫星授时 · 走耳机、信号丢了", widthDp = 390, heightDp = 1300)
@Composable
private fun GnssTimeLostPreview() = GnssTimePreview(
    GnssTimeUiState(
        reading = lockedReading.copy(phase = TimePhase.LOST, lostSeconds = 12, leapReported = false, offsetNanos = 1_003_000_000L, leapHint = true),
        route = OutputRoute.BLUETOOTH,
        stopReason = StopReason.FOCUS_LOST,
    ),
)

@Preview(name = "卫星授时 · 没权限", widthDp = 390, heightDp = 1300)
@Composable
private fun GnssTimePermissionPreview() = GnssTimePreview(
    GnssTimeUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "卫星授时 · 本机没有卫星定位", widthDp = 390, heightDp = 844)
@Composable
private fun GnssTimeNoGnssPreview() = GnssTimePreview(GnssTimeUiState(gnssPresent = false))

@Preview(name = "卫星授时 · 360 dp 大字", widthDp = 360, heightDp = 1600, fontScale = 1.3f)
@Composable
private fun GnssTimeLargeFontPreview() = GnssTimePreview(GnssTimeUiState(reading = lockedReading))
