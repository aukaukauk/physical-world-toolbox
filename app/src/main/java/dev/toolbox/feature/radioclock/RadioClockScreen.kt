package dev.toolbox.feature.radioclock

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionAction
import dev.toolbox.core.permission.PermissionGate
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.leavingHidden
import dev.toolbox.ui.components.pressScale
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

/** 电波钟对时的入口。签名固定，导航图直接调用。 */
@Composable
fun RadioClockRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel {
        val audioCheck = ToolCatalog[ToolId.AUDIO_CHECK]
        RadioClockViewModel(
            context = context,
            location = it.sources.location,
            hasSpeaker = it.hardware.has(Hardware.SPEAKER),
            gnssPresent = it.hardware.has(Hardware.GNSS),
            // 没做完的工具 openTool 什么也不做：留一个点了没反应的按钮不行
            audioCheckAvailable = audioCheck.implemented && it.hardware.supports(audioCheck),
            options = it.options.of(ToolId.RADIO_CLOCK),
        )
    }
    // 转场走完再订阅：输出路由的监听、每 200 ms 的时钟不在页面展开的中途开始
    val state by vm.state.collectAsStateWhenSettled()
    AudioPageEffects(playing = state.sending, onStop = vm::stop)

    // 精确位置权限只在点「用卫星校时」时才申请，进入页面不申请
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    var awaitingPermission by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 退到后台、被别的页面盖住：中断正在等的卫星校时（配置变化重建时不算）
    val activity = LocalActivity.current
    DisposableEffect(lifecycle, vm, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) vm.onPageHidden()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(awaitingPermission) {
        if (!awaitingPermission) return@LaunchedEffect
        if (awaitPermissionOutcome(gate, lifecycle)) vm.toggleSatellite() else vm.onSatelliteDeclined(gate.state)
        awaitingPermission = false
    }

    RadioClockScreen(
        state = state,
        onBack = nav::back,
        onToggle = vm::toggle,
        onSelectStation = vm::selectStation,
        onSelectTone = vm::selectTone,
        onSelectSquare = vm::selectSquare,
        onSatellite = {
            when {
                // 正在等（再点是取消）或已经有权限：直接交给 ViewModel
                state.satelliteWaiting || gate.state.isReady -> vm.toggleSatellite()
                !awaitingPermission -> awaitingPermission = true
            }
        },
        onAudioCheck = { nav.openTool(ToolId.AUDIO_CHECK) },
    )
}

/**
 * 做「申请精确位置权限 / 去设置 / 去打开定位」这一步并等结果：返回最终是否可以用定位。
 * 申请时等系统返回结果；去设置时按页面离开再回到前台算（同海拔页）。
 */
private suspend fun awaitPermissionOutcome(gate: PermissionGate, lifecycle: Lifecycle): Boolean =
    when (gate.state.nextAction) {
        PermissionAction.NONE -> gate.state.isReady
        PermissionAction.REQUEST -> gate.requestAndAwait().isReady
        PermissionAction.OPEN_APP_SETTINGS, PermissionAction.OPEN_LOCATION_SETTINGS -> {
            gate.performNextAction()
            awaitReturnFromSettings(gate, lifecycle)
        }
    }

private suspend fun awaitReturnFromSettings(gate: PermissionGate, lifecycle: Lifecycle): Boolean {
    val ready = snapshotFlow { gate.state.isReady }
    val firstEvent = withTimeoutOrNull(SETTINGS_LEAVE_TIMEOUT_MILLIS) {
        merge(
            ready.filter { it }.map { Outcome.READY },
            lifecycle.currentStateFlow.filter { !it.isAtLeast(Lifecycle.State.RESUMED) }.map { Outcome.LEFT },
        ).first()
    }
    return when (firstEvent) {
        Outcome.READY -> true
        null -> gate.state.isReady
        Outcome.LEFT -> {
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            withTimeoutOrNull(SETTINGS_RETURN_GRACE_MILLIS) { ready.first { it } } ?: false
        }
    }
}

private enum class Outcome { READY, LEFT }

private const val SETTINGS_LEAVE_TIMEOUT_MILLIS = 3_000L
private const val SETTINGS_RETURN_GRACE_MILLIS = 500L

/** 电波钟对时页面（无状态）。 */
@Composable
fun RadioClockScreen(
    state: RadioClockUiState,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onSelectStation: (TimeStation) -> Unit,
    onSelectTone: (alternate: Boolean) -> Unit,
    onSelectSquare: (square: Boolean) -> Unit,
    onSatellite: () -> Unit,
    onAudioCheck: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 开始 / 停止发送各一下
    ToggleHaptic(on = state.sending, origin = "radioclock")
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ToolScaffold(
        title = stringResource(R.string.tool_radio_clock),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.radioclock_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.supported) null else {
            @Composable {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(if (state.sending) R.string.radioclock_stop else R.string.radioclock_start),
                            onClick = onToggle,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.sending,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                        )
                    },
                    secondary = if (state.audioCheckAvailable) {
                        @Composable { SecondaryActionButton(stringResource(R.string.radioclock_audio_check), onAudioCheck) }
                    } else {
                        null
                    },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.radioclock_info_title),
                closeContentDescription = stringResource(R.string.radioclock_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.radioclock_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.radioclock_usage)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.radioclock_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.radioclock_limit)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.radioclock_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.radioclock_info_failure)),
                ),
            )
        },
    ) {
        if (!state.supported) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.radioclock_status_unsupported))
                Text(stringResource(R.string.radioclock_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            return@ToolScaffold
        }

        val motion = ToolboxTheme.motion
        val station = state.settings.station
        val codes = stringArrayResource(R.array.radioclock_station_codes)
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ClockReading(state, codes[station.ordinal])
            // 停下的原因（自动停、拔耳机、被抢焦点）和「蓝牙对不上」连同上面的间距一起展开、收起
            FollowedBy(
                value = state.stopMessage ?: R.string.radioclock_warn_bluetooth.takeIf { state.bluetooth },
                gap = PanelGap,
                above = { FrameBars(bars = state.clock?.bars, current = state.clock?.second ?: -1) },
            ) {
                Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
            }
        }
        ControlCard(description = stringResource(R.string.radioclock_station_title)) {
            StationGrid(selected = station, codes = codes, onSelect = onSelectStation)
        }
        val locked = if (state.controlsLocked) setOf(0, 1) else emptySet()
        ControlCard(description = stringResource(R.string.radioclock_tone_label)) {
            OptionGroup(
                labels = listOf(RadioClockFormat.khz(station.audioHz(false)), RadioClockFormat.khz(station.audioHz(true))),
                selectedIndex = if (state.settings.alternateTone) 1 else 0,
                onSelect = { onSelectTone(it == 1) },
                modifier = Modifier.fillMaxWidth(),
                disabledIndices = locked,
            )
        }
        ControlCard(description = stringResource(R.string.radioclock_wave_label)) {
            OptionGroup(
                labels = stringArrayResource(R.array.radioclock_waves).toList(),
                selectedIndex = if (state.settings.square) 1 else 0,
                onSelect = { onSelectSquare(it == 1) },
                modifier = Modifier.fillMaxWidth(),
                disabledIndices = locked,
            )
        }
        // 时间来源：左边写现在用的是什么、估计差多少，右边是卫星校时
        ControlCard(description = stringResource(R.string.radioclock_source_title)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 文字只在换了来源、校时有了进展时变
                AnimatedContent(
                    targetState = sourceText(state),
                    modifier = Modifier.weight(1f),
                    transitionSpec = { motion.contentSwap() },
                    label = "radioclock-source",
                ) { text ->
                    Text(text, style = typography.note, color = colors.inkSecondary, modifier = Modifier.leavingHidden(this))
                }
                if (state.satelliteSupported) {
                    // 白卡片上用页面底色做胶囊底，不然看不出按钮
                    SmallPillButton(
                        stringResource(if (state.satelliteWaiting) R.string.radioclock_satellite_cancel else R.string.radioclock_satellite_apply),
                        onSatellite,
                        containerColor = colors.background,
                    )
                }
            }
        }
        ReadingCards(state)
    }
}

/**
 * 授时台：浅灰底槽里两排三格，一眼看全六个台，不用横着滑。每格上面是呼号、下面是所在的国家，选中的深底白字。
 * 画法跟选项组一致（底槽、选中块、按下缩放、换了才振一下），只是排成两排、每格两行字。
 */
@Composable
private fun StationGrid(selected: TimeStation, codes: Array<String>, onSelect: (TimeStation) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val places = stringArrayResource(R.array.radioclock_station_places)
    val selectionHaptic = rememberSelectionHaptic(selected.ordinal, "radioclock-station")
    val codeStyle = typography.segment.copy(fontSize = typography.bodyStrong.fontSize)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(colors.track)
            .padding(StationTroughPadding)
            .selectableGroup(),
    ) {
        TimeStation.entries.chunked(STATION_COLUMNS).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { station ->
                    val on = station == selected
                    val fill by animateColorAsState(
                        if (on) colors.inkFill else colors.inkFill.copy(alpha = 0f),
                        motion.controlColor(),
                        label = "station-fill",
                    )
                    val codeColor by animateColorAsState(if (on) colors.onInk else colors.ink, motion.controlColor(), label = "station-code")
                    val placeColor by animateColorAsState(
                        if (on) colors.onInkSecondary else colors.inkSecondary,
                        motion.controlColor(),
                        label = "station-place",
                    )
                    val interaction = remember { MutableInteractionSource() }
                    // 读屏把两行字连起来念（「BPC 中国」），后面是单选按钮和选中状态
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .selectable(
                                selected = on,
                                role = Role.RadioButton,
                                interactionSource = interaction,
                                indication = null,
                                onClick = {
                                    selectionHaptic.noteTap(station.ordinal, selected.ordinal)
                                    onSelect(station)
                                },
                            )
                            .pressScale(interaction)
                            .clip(ToolboxTheme.shapes.row)
                            .drawBehind { drawRect(fill) }
                            .heightIn(min = StationCellHeight)
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(codes[station.ordinal], style = codeStyle, color = codeColor, maxLines = 1)
                        Text(places[station.ordinal], style = typography.label, color = placeColor, maxLines = 1)
                    }
                }
            }
        }
    }
}

private const val STATION_COLUMNS = 3

/** 底槽的内边距：底槽圆角 22、格子圆角 18，差的正好是这 4。 */
private val StationTroughPadding = 4.dp
private val StationCellHeight = 56.dp

/** 主读数：台站当地时间，单位写 UTC 偏移。读屏念一整句，秒不念（每秒都变会一直播报）。 */
@Composable
private fun ClockReading(state: RadioClockUiState, code: String) {
    val missing = stringResource(R.string.value_missing)
    val clock = state.clock
    val stationTime = stringArrayResource(R.array.radioclock_station_times)[state.settings.station.ordinal]
    val description = when {
        clock == null -> stringResource(R.string.radioclock_clock_description_missing)
        state.session.active ->
            stringResource(R.string.radioclock_clock_description_sending, code, stationTime, clock.hour, clock.minute)
        else -> stringResource(R.string.radioclock_clock_description_idle, stationTime, clock.hour, clock.minute)
    }
    HeroReading(
        value = clock?.text ?: missing,
        unit = clock?.offsetLabel,
        style = ToolboxTheme.typography.readingPanelCompact,
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description },
    )
}

/** 已发送多久、媒体音量、输出三格。 */
@Composable
private fun ReadingCards(state: RadioClockUiState) {
    val missing = stringResource(R.string.value_missing)
    val output = state.shownRoute?.let { stringResource(it.label) }.orEmpty()
    ReadingCardRow {
        ReadingCard(
            stringResource(R.string.radioclock_card_sent),
            state.sentMillis?.let(RadioClockFormat::minutesSeconds)
                ?.let { (m, s) -> stringResource(R.string.radioclock_sent_value, m, s) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            stringResource(R.string.radioclock_card_volume),
            state.volume?.let { (v, max) -> RadioClockFormat.volumePercent(v, max) }
                ?.let { stringResource(R.string.radioclock_volume_value, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            stringResource(R.string.radioclock_card_output),
            output,
            size = ReadingCardSize.Small,
            numeric = false,
            valueKind = output,
        )
    }
}

/**
 * 60 根柱子画这一分钟的码：柱高 = 这一秒里压低的格数 / 10，当前这一秒用 `ink`，其余 `meterOff`。
 * 20 kHz 的音多数人听不见，这排柱子和走动的秒是「它在工作」的反馈。装饰图形，读屏跳过。
 * 还没有时间时画一排灰的矮柱；有了时间、换台、换分钟时柱子从旧的高度变到新的，走动的秒直接换。
 */
@Composable
private fun FrameBars(bars: List<Int>?, current: Int) {
    val ink = ToolboxTheme.colors.ink
    val off = ToolboxTheme.colors.meterOff
    val motion = ToolboxTheme.motion
    val from = remember { FloatArray(BAR_COUNT) }
    val to = remember { FloatArray(BAR_COUNT) { barFraction(bars, it) } }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(bars) {
        val p = progress.value
        for (i in 0 until BAR_COUNT) {
            from[i] += (to[i] - from[i]) * p
            to[i] = barFraction(bars, i)
        }
        progress.snapTo(0f)
        progress.animateTo(1f, motion.stateChange())
    }
    val presence = rememberPresence(bars != null)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clearAndSetSemantics { },
    ) {
        val n = BAR_COUNT
        // 360 dp 的手机上读数区内宽约 280 dp：间隙 1.5 dp，柱宽约 3.2 dp；算出来不到 1 px 时间隙去掉
        var gap = 1.5.dp.toPx()
        var w = (size.width - gap * (n - 1)) / n
        if (w < 1f) {
            gap = 0f
            w = size.width / n
        }
        val radius = CornerRadius(1.dp.toPx())
        val minH = 4.dp.toPx()
        val p = progress.value
        val currentColor = lerp(off, ink, presence.value)
        for (i in 0 until n) {
            val h = ((from[i] + (to[i] - from[i]) * p) * size.height).coerceIn(minH, size.height)
            drawRoundRect(
                color = if (i == current) currentColor else off,
                topLeft = Offset(i * (w + gap), size.height - h),
                size = Size(w, h),
                cornerRadius = radius,
            )
        }
    }
}

private const val BAR_COUNT = 60

/** 第 [i] 秒的柱高（0..1）；还没有时间时为 0。 */
private fun barFraction(bars: List<Int>?, i: Int): Float = (bars?.getOrNull(i) ?: 0) / 10f

/** 主读数区里各块之间的间距。 */
private val PanelGap = 12.dp

/** 时间来源卡里的那行字：现在用的是什么、估计差多少，后面接卫星校时的进展或结果。 */
@Composable
private fun sourceText(state: RadioClockUiState): String {
    val source = stringResource(
        when (state.reference) {
            TimeKind.SYSTEM -> R.string.radioclock_source_system
            TimeKind.NETWORK -> R.string.radioclock_source_network
            TimeKind.SATELLITE -> R.string.radioclock_source_satellite
        },
    )
    val extra = when (val s = state.satellite) {
        SatelliteStatus.Idle -> ""
        SatelliteStatus.Waiting -> stringResource(R.string.radioclock_satellite_waiting)
        is SatelliteStatus.Done -> {
            val v = s.verdict
            val other = stringResource(
                if (v.comparedTo == TimeKind.NETWORK) R.string.radioclock_compare_network else R.string.radioclock_compare_system,
            )
            val seconds = RadioClockFormat.seconds(v.differenceMillis)
            when {
                !v.accepted -> stringResource(R.string.radioclock_satellite_rejected, other, seconds)
                kotlin.math.abs(v.differenceMillis) < RadioClockFormat.SAME_MILLIS ->
                    stringResource(R.string.radioclock_satellite_same, other)
                v.differenceMillis > 0 -> stringResource(R.string.radioclock_satellite_faster, other, seconds)
                else -> stringResource(R.string.radioclock_satellite_slower, other, seconds)
            }
        }
        is SatelliteStatus.Failed -> stringResource(
            when (s.error) {
                SatelliteError.TIMEOUT -> R.string.radioclock_satellite_timeout
                SatelliteError.LOCATION_OFF -> R.string.radioclock_satellite_location_off
                SatelliteError.PERMISSION_PERMANENTLY_DENIED -> R.string.radioclock_satellite_permanently_denied
                SatelliteError.PERMISSION_DENIED -> R.string.radioclock_satellite_denied
                SatelliteError.INTERRUPTED -> R.string.radioclock_satellite_interrupted
            },
        )
    }
    return source + extra
}

// ── 预览 ──

@Composable
private fun RadioClockPreview(state: RadioClockUiState) {
    ToolboxTheme(reducedMotion = true) {
        RadioClockScreen(state, {}, {}, {}, {}, {}, {}, {})
    }
}

/** 2026-12-05 14:23:07 北京时间。 */
private const val PREVIEW_UTC_MILLIS = 1_796_451_787_000.0

private fun previewClock(station: TimeStation = TimeStation.BPC): StationClock =
    StationClock.of(station, PREVIEW_UTC_MILLIS) { s, minute -> TimeCode.masks(s, minute) }

/** 已发送 2 分 08 秒时的单调时钟（开始于 0）。 */
private const val PREVIEW_SENT_NANOS = 128_000_000_000L

@Preview(name = "电波钟 · 待机", widthDp = 390, heightDp = 1500)
@Composable
private fun RadioClockStandbyPreview() = RadioClockPreview(
    RadioClockUiState(clock = previewClock(), volume = 9 to 15, audioCheckAvailable = true),
)

@Preview(name = "电波钟 · 发送中 · 网络时间", widthDp = 390, heightDp = 1500)
@Composable
private fun RadioClockSendingPreview() = RadioClockPreview(
    RadioClockUiState(
        session = SendSession(SendPhase.SENDING, startedElapsedNanos = 0L),
        outputActive = true,
        reference = TimeKind.NETWORK,
        clock = previewClock(),
        nowElapsedNanos = PREVIEW_SENT_NANOS,
        volume = 15 to 15,
        audioCheckAvailable = true,
    ),
)

@Preview(name = "电波钟 · 等卫星", widthDp = 390, heightDp = 1500)
@Composable
private fun RadioClockWaitingPreview() = RadioClockPreview(
    RadioClockUiState(
        settings = RadioClockSettings(station = TimeStation.JJY40),
        satellite = SatelliteStatus.Waiting,
        clock = previewClock(TimeStation.JJY40),
        volume = 15 to 15,
    ),
)

@Preview(name = "电波钟 · 卫星校时后 · 蓝牙输出", widthDp = 390, heightDp = 1500)
@Composable
private fun RadioClockBluetoothPreview() = RadioClockPreview(
    RadioClockUiState(
        settings = RadioClockSettings(station = TimeStation.DCF77, alternateTone = true),
        session = SendSession(SendPhase.SENDING, startedElapsedNanos = 0L),
        outputActive = true,
        route = OutputRoute.BLUETOOTH,
        reference = TimeKind.SATELLITE,
        satellite = SatelliteStatus.Done(SatelliteVerdict(accepted = true, comparedTo = TimeKind.SYSTEM, differenceMillis = 420.0)),
        clock = previewClock(TimeStation.DCF77),
        nowElapsedNanos = PREVIEW_SENT_NANOS,
        volume = 15 to 15,
    ),
)

@Preview(name = "电波钟 · 被打断 · 360 dp 大字", widthDp = 360, heightDp = 1800, fontScale = 1.3f)
@Composable
private fun RadioClockNarrowPreview() = RadioClockPreview(
    RadioClockUiState(
        session = SendSession(note = SendNote.Output(StopReason.BECOMING_NOISY)),
        satellite = SatelliteStatus.Failed(SatelliteError.INTERRUPTED),
        clock = previewClock(),
        volume = 15 to 15,
        audioCheckAvailable = true,
    ),
)

@Preview(name = "电波钟 · 已自动停止", widthDp = 390, heightDp = 1500)
@Composable
private fun RadioClockAutoStoppedPreview() = RadioClockPreview(
    RadioClockUiState(session = SendSession(note = SendNote.AutoStopped), clock = previewClock(), volume = 15 to 15),
)

@Preview(name = "电波钟 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun RadioClockUnsupportedPreview() = RadioClockPreview(RadioClockUiState(supported = false))
