package dev.toolbox.feature.gnsstime

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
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
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.FadingText
import dev.toolbox.ui.components.FullContent
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.TickStrip
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.drawDialTick
import dev.toolbox.ui.components.drawPositionMark
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.fullUnitStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.pointOnDial
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.still
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 卫星授时入口。签名固定，导航图直接调用。 */
@Composable
fun GnssTimeRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel {
        GnssTimeViewModel(it.sources.gnssMeasurements, it.sources.location, context, it.hardware.has(Hardware.SPEAKER))
    }
    val state = vm.state.collectAsStateWhenSettled()
    val ticking by rememberStructure(state) { state.value.ticking }
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    AudioPageEffects(playing = ticking, onStop = vm::stopTick)
    GnssTimeScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggleTick = vm::toggleTick,
        onRawData = { nav.openDataSource(DataSourceId.GNSS_MEASUREMENTS) },
    )
}

/** 页面上跟读数无关的几样，变了才重组整页。读数由写它们的那几块自己去读。 */
private data class GnssTimeFrame(val gnssPresent: Boolean, val ticking: Boolean, val speakerOnly: Boolean, val tickEnabled: Boolean) {
    companion object {
        fun of(state: GnssTimeUiState) = GnssTimeFrame(
            gnssPresent = state.gnssPresent,
            ticking = state.ticking,
            // 声音走耳机或蓝牙时放不了（会晚几十到几百毫秒），按钮上直接写原因
            speakerOnly = state.tickNotice == TickNotice.EXTERNAL || state.tickNotice == TickNotice.ROUTED_AWAY,
            tickEnabled = state.tickButtonEnabled,
        )
    }
}

/** 卫星授时页面（无状态）。 */
@Composable
fun GnssTimeScreen(
    state: State<GnssTimeUiState>,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggleTick: () -> Unit,
    onRawData: () -> Unit,
    fullscreen: Boolean = false,
) {
    val full = rememberFullPanel(initial = fullscreen)
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val frame by rememberStructure(state) { GnssTimeFrame.of(state.value) }
    // 开始 / 停止嘀声各一下，按状态出
    ToggleHaptic(on = frame.ticking, origin = "gnsstime")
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
        bottomBar = if (!frame.gnssPresent) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(
                                when {
                                    frame.ticking -> R.string.gnsstime_tick_stop
                                    frame.speakerOnly -> R.string.gnsstime_tick_speaker_only
                                    else -> R.string.gnsstime_tick_start
                                },
                            ),
                            onClick = onToggleTick,
                            modifier = Modifier.fillMaxWidth(),
                            active = frame.ticking,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = ready && frame.tickEnabled,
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
                title = stringResource(R.string.tool_gnss_time),
                what = stringResource(R.string.gnsstime_info_what),
                principle = stringResource(R.string.gnsstime_info_principle),
                usage = stringResource(R.string.gnsstime_info_usage),
            )
            FullPanelLayer(full, category.container, available = ready && frame.gnssPresent) { ClockFull { state.value.reading } }
        },
    ) {
        if (!frame.gnssPresent) {
            InstrumentPanel(containerColor = category.container) {
                Text(stringResource(R.string.gnsstime_unsupported_text), style = typography.cardTitle, color = colors.ink)
            }
            return@ToolScaffold
        }

        // 权限提示和钟差读数之间换：只按种类换，每秒的读数不触发；权限提示带着当时的权限状态
        val panel = if (ready) GnssTimePanel.CLOCK else GnssTimePanel.PROMPT
        PanelSwap(target = panel to permission, key = { it.first }) { (shown, shownPermission) ->
            when (shown) {
                GnssTimePanel.PROMPT -> PermissionPrompt(
                    state = shownPermission,
                    rationale = stringResource(R.string.gnsstime_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                GnssTimePanel.CLOCK -> {
                    val still = full.still(state)
                    ClockPanel(full) { still.value.reading }
                }
            }
        }

        val reading: () -> GnssTimeReading = { if (ready) state.value.reading else NoReading }
        OffsetTiles(reading)
        DriftTile(reading)
        SourceTiles(reading)
    }
}

/** 主读数区放什么。 */
private enum class GnssTimePanel { PROMPT, CLOCK }

/** 没有权限时下面几格照这个写。 */
private val NoReading = GnssTimeReading()

/** 写在表盘中间的卫星时间；还没对上时不写。 */
private val GnssTimeReading.shownMillis: Long? get() = satelliteUnixMillis?.takeIf { phase != TimePhase.WAITING }

/**
 * 主读数区：一圈六十道秒刻度，走过的变深，圆点停在现在这一秒；中间是手机时区的卫星时间。
 * 时间每到卫星整秒跳一次（刷新节拍在 ViewModel 里对齐），圆点和数字同一帧直接跳过去，像秒针一样。
 */
@Composable
private fun ClockPanel(full: FullPanel, reading: () -> GnssTimeReading) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val resources = LocalResources.current
    val time: () -> String? = { reading().run { shownMillis?.let { GnssTimeFormat.clock(it, zoneOffsetSeconds) } } }
    val zone by rememberStructure(reading) { reading().run { shownMillis?.let { GnssTimeFormat.utcOffset(zoneOffsetSeconds) } } }
    // 读数一秒来好几次，表盘只在换了一秒时重画
    val second = rememberStructure(reading) { reading().shownMillis?.let(GnssTimeFormat::secondOfMinute) }
    // 没有时间了、圆点正在淡出时，停在最后那一秒
    val last = remember { intArrayOf(0) }
    val presence = rememberPresence(zone != null)
    InstrumentStage(
        containerColor = category.container,
        modifier = Modifier
            .opensFull(full, ToolboxTheme.shapes.stage, category.container)
            .spoken { clockDescription(resources, time(), zone) },
    ) {
        LiveCanvas(Modifier.fillMaxSize()) {
            val s = size.minDimension / 350f
            val shown = presence.value
            second.value?.let { last[0] = it }
            val now = last[0]
            for (i in 0 until 60) {
                // 圆点停着的那一道收短，不从圆点底下露出来
                val length = if (i % 5 == 0 && !(shown > 0f && i == now)) 22 else 14
                drawDialTick(colors, center, 156 * s, length * s, i * 6f - 90f, if (i <= now) shown else 0f, s)
            }
            if (shown > 0f) drawPositionMark(colors, pointOnDial(center, 149 * s, now * 6f - 90f), 1.15f, shown)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(CLOCK_WIDTH)) {
            FadingReading(time, null, typography.readingHex.copy(fontSize = 50.sp), typography.cardTitle)
            FadingText(zone, typography.cardTitle, color = category.onContainerSecondary)
        }
    }
}

private fun clockDescription(resources: Resources, time: String?, zone: String?): String =
    time?.let { resources.getString(R.string.gnsstime_clock_description, it, zone.orEmpty()) }
        ?: resources.getString(R.string.gnsstime_offset_missing_description)

/** 横过来的大图：铺满的时间，秒刻度拉直成下面一排。 */
@Composable
private fun ClockFull(reading: () -> GnssTimeReading) {
    val resources = LocalResources.current
    val time: () -> String? = { reading().run { shownMillis?.let { GnssTimeFormat.clock(it, zoneOffsetSeconds) } } }
    val zone by rememberStructure(reading) { reading().run { shownMillis?.let { GnssTimeFormat.utcOffset(zoneOffsetSeconds) } } }
    val second = rememberStructure(reading) { reading().shownMillis?.let(GnssTimeFormat::secondOfMinute) }
    val last = remember { intArrayOf(0) }
    val presence = rememberPresence(zone != null)
    FullContent(Modifier.spoken { clockDescription(resources, time(), zone) }) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            FadingReading(time, null, fullReadingStyle(170.dp), fullUnitStyle())
        }
        TickStrip(
            ticks = 60,
            at = {
                second.value?.let { last[0] = it }
                last[0].toFloat()
            },
            shown = { presence.value },
            labels = SECOND_LABELS,
            labelColor = Category.POSITION.color.onContainerSecondary,
        )
    }
}

private val SECOND_LABELS = List(5) { (it * 15).toString() }

/** 时间限制在刻度圈里面，字大时自动缩小。 */
private val CLOCK_WIDTH = 236.dp

/** 快多少、慢多少、分不出；还没有读数时为 null。只用在读屏的说明里。 */
private fun verdictText(reading: GnssTimeReading, resources: Resources): String? {
    val offset = reading.offsetNanos?.takeIf { reading.hasOffset } ?: return null
    val magnitude = GnssTimeFormat.offset(offset, coarse = reading.coarse || reading.unpaired, signed = false)
    return when (GnssTimeMath.verdict(offset, reading.jitterNanos, reading.coarse, reading.unpaired)) {
        OffsetVerdict.FAST -> resources.getString(
            if (magnitude.seconds) R.string.gnsstime_fast_seconds else R.string.gnsstime_fast,
            magnitude.value,
        )
        OffsetVerdict.SLOW -> resources.getString(
            if (magnitude.seconds) R.string.gnsstime_slow_seconds else R.string.gnsstime_slow,
            magnitude.value,
        )
        OffsetVerdict.SAME -> resources.getString(if (reading.coarse) R.string.gnsstime_same_coarse else R.string.gnsstime_same)
        OffsetVerdict.WITHIN_JITTER -> resources.getString(R.string.gnsstime_within_jitter)
        OffsetVerdict.UNPAIRED -> resources.getString(R.string.gnsstime_unpaired_verdict)
    }
}

/** 钟差、误差两格上写的字。每个历元的钟差都差一点点，写出来多半还是原来的字，那就不用重组。 */
private data class OffsetTexts(
    /** 第一格的名称；没有读数时为 null。 */
    @param:StringRes val label: Int?,
    val offset: OffsetText?,
    val error: String?,
    val coarse: Boolean,
    /** 误差那一格要写成一句话时写哪一句。 */
    @param:StringRes val sentence: Int?,
) {
    companion object {
        fun of(reading: GnssTimeReading, resources: Resources): OffsetTexts {
            val nanos = reading.offsetNanos?.takeIf { reading.hasOffset }
            val verdict = nanos?.let { GnssTimeMath.verdict(it, reading.jitterNanos, reading.coarse, reading.unpaired) }
            val told = verdict == OffsetVerdict.FAST || verdict == OffsetVerdict.SLOW
            return OffsetTexts(
                label = when (verdict) {
                    null -> null
                    OffsetVerdict.FAST -> R.string.gnsstime_tile_fast
                    OffsetVerdict.SLOW -> R.string.gnsstime_tile_slow
                    else -> R.string.gnsstime_tile_offset
                },
                offset = nanos?.let { GnssTimeFormat.offset(it, coarse = reading.coarse || reading.unpaired, signed = !told) },
                error = when {
                    nanos == null -> null
                    reading.coarse -> resources.getString(R.string.gnsstime_error_coarse)
                    else -> reading.pairUncertaintyNanos?.let { resources.getString(R.string.gnsstime_plus_minus, GnssTimeFormat.millis(it)) }
                },
                coarse = reading.coarse,
                sentence = when {
                    reading.phase == TimePhase.LOST -> R.string.gnsstime_lost
                    nanos != null && reading.unpaired -> R.string.gnsstime_unpaired
                    else -> null
                },
            )
        }
    }
}

/**
 * 手机快多少或慢多少；分不出快慢（没超出抖动、没配对）时写带正负号的钟差。旁边是这个数准到多少。
 * 信号丢了以后误差那一块写「信号丢失」，钟差停在最后的值。
 */
@Composable
private fun OffsetTiles(reading: () -> GnssTimeReading) {
    val resources = LocalResources.current
    val texts by rememberStructure(reading, resources) { OffsetTexts.of(reading(), resources) }
    val offset = texts.offset
    // 没有读数时名称沿用上一次的，不为信号断一下来回换
    val label = rememberLastNonNull(texts.label) ?: R.string.gnsstime_tile_offset
    ReadingCardRow {
        ReadingTile(
            label = stringResource(label),
            value = offset?.value,
            unit = stringResource(if (offset?.seconds == true) R.string.gnsstime_unit_s else R.string.gnsstime_unit_ms),
            modifier = Modifier.spoken {
                val spoken = verdictText(reading(), resources)
                if (offset != null && spoken != null) {
                    resources.getString(
                        R.string.gnsstime_offset_description,
                        offset.value,
                        resources.getString(if (offset.seconds) R.string.gnsstime_unit_s_spoken else R.string.gnsstime_unit_ms_spoken),
                        spoken,
                    )
                } else {
                    resources.getString(R.string.gnsstime_offset_missing_description)
                }
            },
        )
        ReadingTile(
            label = stringResource(R.string.gnsstime_error),
            value = texts.error,
            unit = stringResource(if (texts.coarse) R.string.gnsstime_unit_s else R.string.gnsstime_unit_ms),
            sentence = texts.sentence?.let { stringResource(it) },
        )
    }
}

/** 整行的一块：手机时钟每小时走快、走慢多少，下面是最近十分钟钟差的走势。 */
@Composable
private fun DriftTile(reading: () -> GnssTimeReading) {
    val typography = ToolboxTheme.typography
    val buffer = remember { TimeSeriesBuffer(capacity = CHART_CAPACITY) }
    LaunchedEffect(reading) {
        snapshotFlow { reading().points }.collect { points ->
            val trend = withContext(Dispatchers.Default) { offsetTrend(points) }
            buffer.replaceAll(trend.size, { trend[it].ertNanos / 1_000_000L }, { _, i -> trend[i].offsetNanos / 1e6f })
        }
    }
    Column(Modifier.whiteTile().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.semantics(mergeDescendants = true) { }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.gnsstime_detail_drift),
                style = typography.cardTitle,
                color = ToolboxTheme.colors.ink,
                modifier = Modifier.weight(1f).alignByBaseline(),
            )
            FadingReading(
                value = { reading().driftMsPerHour?.let(GnssTimeFormat::signedTenths) },
                unit = stringResource(R.string.gnsstime_drift_unit),
                style = typography.readingStat,
                unitStyle = typography.bodyStrong,
                modifier = Modifier.alignByBaseline(),
            )
        }
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.gnsstime_chart_description),
            modifier = Modifier.fillMaxWidth(),
            windowMillis = CHART_WINDOW_MILLIS,
            range = ChartRange.Auto(minSpan = 4f),
            height = 72.dp,
        )
    }
}

/** 最近 30 秒的抖动、换算 UTC 用的闰秒。 */
@Composable
private fun SourceTiles(reading: () -> GnssTimeReading) {
    val resources = LocalResources.current
    val leapReported by rememberStructure(reading) { reading().leapReported }
    ReadingCardRow {
        ReadingTile(
            label = stringResource(R.string.gnsstime_detail_jitter),
            value = { reading().jitterNanos?.let { resources.getString(R.string.gnsstime_plus_minus, GnssTimeFormat.millis(it.toDouble())) } },
            unit = stringResource(R.string.gnsstime_unit_ms),
        )
        ReadingTile(
            label = stringResource(R.string.gnsstime_leap),
            value = { reading().leapSeconds?.toString() },
            // 手机没报闰秒时用的是内置的 18，差值正好约 1 秒就可能是它过时了
            unit = stringResource(if (leapReported) R.string.gnsstime_unit_s else R.string.gnsstime_unit_s_default),
        )
    }
}

/** 曲线：十分钟，每 5 秒一个点，加上余量。 */
private const val CHART_WINDOW_MILLIS = 600_000L
private const val CHART_CAPACITY = 140

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

private val previewPoints = List(600) { i ->
    OffsetPoint(ertNanos = i * 1_000_000_000L, offsetNanos = 1_800_000L + (i * i * 31 % 101 - 50) * 24_000L + i * 2_400L)
}

private val lockedReading = GnssTimeReading(
    phase = TimePhase.LOCKED,
    offsetNanos = 3_000_000L,
    jitterNanos = 1_200_000L,
    driftMsPerHour = 2.4,
    waitedSeconds = 40,
    satelliteUnixMillis = 1_764_770_076_000L,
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
private fun GnssTimePreview(state: GnssTimeUiState, permission: PermissionUiState = granted, fullscreen: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        GnssTimeScreen(rememberUpdatedState(state), permission, {}, {}, {}, {}, fullscreen = fullscreen)
    }
}

@Preview(name = "卫星授时 · 已对上", widthDp = 390, heightDp = 844)
@Composable
private fun GnssTimeLockedPreview() = GnssTimePreview(GnssTimeUiState(reading = lockedReading, ticking = true))

@Preview(name = "卫星授时 · 全屏", widthDp = 390, heightDp = 844)
@Composable
private fun GnssTimeFullPreview() = GnssTimePreview(GnssTimeUiState(reading = lockedReading), fullscreen = true)

@Preview(name = "卫星授时 · 等待中", widthDp = 390, heightDp = 844)
@Composable
private fun GnssTimeWaitingPreview() = GnssTimePreview(GnssTimeUiState(reading = GnssTimeReading(waitedSeconds = 24)))

@Preview(name = "卫星授时 · 粗略", widthDp = 390, heightDp = 844)
@Composable
private fun GnssTimeCoarsePreview() = GnssTimePreview(
    GnssTimeUiState(
        reading = GnssTimeReading(
            phase = TimePhase.COARSE,
            coarse = true,
            offsetNanos = 320_000_000L,
            satelliteUnixMillis = 1_764_770_076_000L,
            zoneOffsetSeconds = 8 * 3_600,
        ),
    ),
)

@Preview(name = "卫星授时 · 走耳机、信号丢了", widthDp = 390, heightDp = 844)
@Composable
private fun GnssTimeLostPreview() = GnssTimePreview(
    GnssTimeUiState(
        reading = lockedReading.copy(phase = TimePhase.LOST, lostSeconds = 12, leapReported = false, offsetNanos = 1_003_000_000L, leapHint = true),
        route = OutputRoute.BLUETOOTH,
        stopReason = StopReason.FOCUS_LOST,
    ),
)

@Preview(name = "卫星授时 · 没权限", widthDp = 390, heightDp = 844)
@Composable
private fun GnssTimePermissionPreview() = GnssTimePreview(
    GnssTimeUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "卫星授时 · 本机没有卫星定位", widthDp = 390, heightDp = 844)
@Composable
private fun GnssTimeNoGnssPreview() = GnssTimePreview(GnssTimeUiState(gnssPresent = false))

@Preview(name = "卫星授时 · 360 dp 大字", widthDp = 360, heightDp = 1100, fontScale = 1.3f)
@Composable
private fun GnssTimeLargeFontPreview() = GnssTimePreview(GnssTimeUiState(reading = lockedReading))
