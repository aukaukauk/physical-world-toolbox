package dev.toolbox.feature.doppler

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.actimer.MicPanelSwitch
import dev.toolbox.feature.actimer.PanelNoteText
import dev.toolbox.feature.actimer.SwappingPanelNote
import dev.toolbox.feature.actimer.noSignalNoteText
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/** 多普勒测速入口。签名固定，导航图直接调用。 */
@Composable
fun DopplerRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { DopplerViewModel(context, it.sources.microphone, it.hardware.has(Hardware.SPEAKER)) }
    // 转场走完再订阅（输出路由的监听也在这时才注册）；转场期间是初始状态，读数「—」
    val state by vm.state.collectAsStateWhenSettled()
    val trend = rememberTrendBuffer(vm.trend)
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    // 退到后台、离开页面即停；听或发声时亮屏
    AudioPageEffects(playing = state.running, onStop = vm::stop)
    // 听的时候马达那一下会混进录音：整个界面不出触感
    QuietHaptics(active = state.measuring, reason = "doppler-measuring")
    // 当声源和音调发生器一样，开始 / 停止发声各一下；听的两格不给（单机虽然也在放，但那时在听）
    ToggleHaptic(on = state.emitToggle, origin = "doppler")
    // 进行中权限被收回：停
    LaunchedEffect(gate.state.isReady) { if (!gate.state.isReady) vm.stop() }
    DopplerScreen(
        state = state,
        trend = trend,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = vm::toggle,
        onRezero = vm::rezero,
        onRetry = vm::retry,
        onSelectMode = vm::selectMode,
        onSelectCarrier = vm::selectCarrier,
        onStepLevel = vm::stepLevel,
    )
}

/** 曲线快照接到图表缓冲上：页面可见时收集，快照来了只重画图表。 */
@Composable
private fun rememberTrendBuffer(trend: StateFlow<DopplerTrend>): TimeSeriesBuffer {
    val buffer = remember { TimeSeriesBuffer(DopplerSession.TREND_POINTS) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(trend, buffer, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            trend.collect { s -> buffer.replaceAll(s.size, { s.times[it] }, { _, i -> s.values[i] }) }
        }
    }
    return buffer
}

/** 多普勒测速页面（无状态）。 */
@Composable
fun DopplerScreen(
    state: DopplerUiState,
    trend: TimeSeriesBuffer,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onRezero: () -> Unit,
    onRetry: () -> Unit,
    onSelectMode: (DopplerMode) -> Unit,
    onSelectCarrier: (Int) -> Unit,
    onStepLevel: (up: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val missing = stringResource(R.string.value_missing)
    val carriers = stringArrayResource(R.array.doppler_carriers)
    ToolScaffold(
        title = stringResource(R.string.tool_doppler),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.doppler_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.available) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(if (state.running) R.string.doppler_stop else R.string.doppler_start),
                            onClick = onToggle,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.running,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = state.running || permission.isReady,
                        )
                    },
                    secondary = {
                        SecondaryActionButton(
                            text = stringResource(R.string.doppler_rezero),
                            onClick = onRezero,
                            enabled = state.canRezero,
                        )
                    },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.doppler_info_title),
                closeContentDescription = stringResource(R.string.doppler_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.doppler_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.doppler_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.doppler_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.doppler_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.doppler_status_unsupported))
                Text(stringResource(R.string.doppler_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.doppler_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }
        val carrierLabel = carriers.getOrElse(state.settings.carrierIndex) { missing }
        val failure = state.micFailure
        Column(Modifier.fillMaxWidth()) {
            // 出错面板占了读数区，页签也跟着没了：出错时把页签放到它上面，「当声源」不用麦克风，仍然切得过去
            AnimatedVisibility(
                visible = permission.isReady && failure != null,
                enter = motion.expandEnter(),
                exit = motion.collapseExit(),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    ModeTabs(state, onSelectMode)
                    Spacer(Modifier.height(ToolboxDimens.SectionGapCompact))
                }
            }
            MicPanelSwitch(
                permission = permission,
                failure = failure,
                rationale = stringResource(R.string.doppler_rationale),
                onPermissionAction = onPermissionAction,
                onRetry = onRetry,
                label = "doppler-panel",
            ) { DopplerPanel(state, carrierLabel, missing, onSelectMode) }
        }
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.doppler_max_approach),
                state.maxApproachText?.let { stringResource(R.string.doppler_speed_value, it) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.doppler_max_recede),
                state.maxRecedeText?.let { stringResource(R.string.doppler_speed_value, it) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.doppler_carrier_level),
                state.levelText?.let { stringResource(R.string.doppler_level_value, it) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        ControlCard(title = stringResource(R.string.doppler_trend_title)) {
            // 曲线和读数一样只给测它的那一格看：双机和单机的速度意思不同，当声源不测速
            val noTrend = remember { TimeSeriesBuffer(DopplerSession.TREND_POINTS) }
            TimeSeriesChart(
                data = if (state.measuredHere) trend else noTrend,
                lines = listOf(ChartLines.primary),
                contentDescription = stringResource(R.string.doppler_trend_description),
                windowMillis = TREND_WINDOW_MILLIS,
                // 纵轴至少跨 1 m/s：静止时不把几厘米每秒的抖动放大成满屏起伏
                range = ChartRange.Auto(minSpan = 1f, includeZero = true),
                referenceLines = listOf(0f),
                yLabels = { String.format(Locale.ROOT, "%.1f", it).replace('-', '−') },
                emptyText = stringResource(state.trendEmptyText),
                height = 96.dp,
            )
        }
        // 当声源时声音走耳机、蓝牙的提醒：连同间距一起展开、收起
        FollowedBy(
            value = state.route.takeIf { state.warnExternal },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                ControlCard(title = stringResource(R.string.doppler_carrier_title)) {
                    OptionGroup(
                        labels = carriers.toList(),
                        selectedIndex = state.settings.carrierIndex,
                        onSelect = onSelectCarrier,
                    )
                    StepperRow(
                        value = AudioLevel.formatDb(state.settings.levelDb),
                        caption = stringResource(R.string.doppler_level_caption),
                        onDecrement = { onStepLevel(false) },
                        onIncrement = { onStepLevel(true) },
                        canDecrement = state.canLevelDown,
                        canIncrement = state.canLevelUp,
                        decrementContentDescription = stringResource(R.string.doppler_level_lower),
                        incrementContentDescription = stringResource(R.string.doppler_level_higher),
                    )
                }
            },
        ) { route ->
            NoteBar(
                text = stringResource(R.string.doppler_warn_external, stringResource(route.label)),
                label = stringResource(R.string.ui_note_caution),
                tone = NoteTone.Caution,
            )
        }
        NoteBar(text = stringResource(R.string.doppler_limit), label = stringResource(R.string.ui_note_limit))
        NoteBar(text = stringResource(R.string.doppler_formula), label = stringResource(R.string.ui_note_formula))
        NoteBar(
            text = stringResource(R.string.doppler_caution),
            label = stringResource(R.string.ui_note_caution),
            tone = NoteTone.Caution,
        )
    }
}

/** 主读数区：状态、频率（或削波）、页签、大读数、说明、停止原因。 */
@Composable
private fun DopplerPanel(state: DopplerUiState, carrierLabel: String, missing: String, onSelectMode: (DopplerMode) -> Unit) {
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val emit = state.mode == DopplerMode.EMIT
    val value = state.heroValue ?: missing
    val description = stringResource(if (emit) R.string.doppler_emit_description else R.string.doppler_reading_description, value)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(PanelGap)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(
                stringResource(state.statusLabel),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Spacer(Modifier.weight(1f))
            if (state.clipping) {
                StatusChip(stringResource(R.string.doppler_chip_clipped), tone = ChipTone.Alert)
            } else {
                StatusChip(carrierLabel, tone = ChipTone.Track)
            }
        }
        ModeTabs(state, onSelectMode)
        HeroReading(
            value = value,
            unit = stringResource(if (emit) R.string.doppler_unit_khz else R.string.doppler_unit_speed),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        // 停下的原因（拔耳机、被抢焦点）连同上面的间距一起展开、收起
        FollowedBy(
            value = state.stopReason?.message,
            gap = PanelGap,
            above = { SwappingPanelNote(noteText(state, carrierLabel, missing), label = "doppler-note") },
        ) {
            Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
        }
    }
}

/** 页签「双机 / 单机 / 当声源」。 */
@Composable
private fun ModeTabs(state: DopplerUiState, onSelectMode: (DopplerMode) -> Unit) {
    SegmentedToggle(
        labels = stringArrayResource(R.array.doppler_modes).toList(),
        selectedIndex = state.mode.ordinal,
        onSelect = { onSelectMode(DopplerMode.entries[it]) },
        disabledIndices = state.disabledModes,
    )
}

/** 把 [DopplerUiState.note] 变成要显示的文字。 */
@Composable
private fun noteText(state: DopplerUiState, carrierLabel: String, missing: String): PanelNoteText {
    val note = state.note
    if (note.kind == NoteKind.NO_SIGNAL) return noSignalNoteText()
    val shift = DopplerMath.formatShift(state.readout?.shiftHz) ?: missing
    val title = line(note.title, carrierLabel, shift)
    val details = note.details.map { line(it, carrierLabel, shift) }
    return PanelNoteText(note.kind, title, details.joinToString("").ifEmpty { null })
}

@Composable
private fun line(line: NoteLine, carrierLabel: String, shift: String): String = when (line.arg) {
    NoteArg.NONE -> stringResource(line.res)
    NoteArg.CARRIER -> stringResource(line.res, carrierLabel)
    NoteArg.SHIFT -> stringResource(line.res, shift)
}

/** 主读数区里各行的间距。 */
private val PanelGap = 12.dp

/** 曲线的时间窗。 */
private const val TREND_WINDOW_MILLIS = 10_000L

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

@Composable
private fun DopplerPreview(
    state: DopplerUiState,
    permission: PermissionUiState = granted,
    points: List<Float> = emptyList(),
) {
    ToolboxTheme(reducedMotion = true) {
        val trend = remember(points) {
            if (points.isEmpty()) TimeSeriesBuffer(DopplerSession.TREND_POINTS) else TimeSeriesBuffer.of(TREND_WINDOW_MILLIS, points)
        }
        DopplerScreen(state, trend, permission, {}, {}, {}, {}, {}, {}, {}, {})
    }
}

private fun listening(readout: DopplerReadout) = DopplerUiState(listen = DopplerListen(listening = true, readout = readout))

private fun reflecting(readout: DopplerReadout) = DopplerUiState(
    settings = DopplerSettings(mode = DopplerMode.REFLECT),
    listen = DopplerListen(listening = true, readout = readout, mode = DopplerMode.REFLECT),
    emitting = true,
)

@Preview(name = "多普勒 · 未开始", widthDp = 390, heightDp = 1100)
@Composable
private fun DopplerIdlePreview() = DopplerPreview(DopplerUiState())

@Preview(name = "多普勒 · 测速中", widthDp = 390, heightDp = 1100)
@Composable
private fun DopplerTrackingPreview() = DopplerPreview(
    listening(
        DopplerReadout(
            phase = DopplerPhase.TRACKING,
            velocity = 0.42,
            shiftHz = 22.0,
            level = 0.028,
            maxApproach = 1.31,
            maxRecede = -0.87,
        ),
    ),
    points = List(120) { i -> (kotlin.math.sin(i / 12.0) * 1.1).toFloat() },
)

@Preview(name = "多普勒 · 找声源 · 削波", widthDp = 390, heightDp = 1100)
@Composable
private fun DopplerSearchingPreview() = DopplerPreview(
    listening(DopplerReadout(phase = DopplerPhase.SEARCHING, level = 0.0004, clipping = true)),
)

@Preview(name = "多普勒 · 单机 · 靠近", widthDp = 390, heightDp = 1100)
@Composable
private fun DopplerReflectPreview() = DopplerPreview(
    reflecting(
        DopplerReadout(
            phase = DopplerPhase.TRACKING,
            velocity = 0.5,
            level = 0.04,
            maxApproach = 0.84,
            maxRecede = -0.61,
            direction = GestureDirection.APPROACH,
        ),
    ),
    points = List(120) { i -> if (i % 40 in 10..18) 0.5f else if (i % 40 in 25..30) -0.45f else 0f },
)

@Preview(name = "多普勒 · 单机 · 太弱 · 360 dp 大字", widthDp = 360, heightDp = 1300, fontScale = 1.3f)
@Composable
private fun DopplerWeakPreview() = DopplerPreview(
    reflecting(DopplerReadout(phase = DopplerPhase.WEAK, level = 0.0002))
        .copy(settings = DopplerSettings(mode = DopplerMode.REFLECT, carrierIndex = 2)),
)

@Preview(name = "多普勒 · 单机 · 削波", widthDp = 390, heightDp = 1100)
@Composable
private fun DopplerReflectClippedPreview() = DopplerPreview(
    reflecting(DopplerReadout(phase = DopplerPhase.TRACKING, velocity = 0.0, level = 0.4, clipping = true, direction = GestureDirection.STILL)),
)

@Preview(name = "多普勒 · 发声中", widthDp = 390, heightDp = 1100)
@Composable
private fun DopplerEmittingPreview() = DopplerPreview(
    DopplerUiState(settings = DopplerSettings(mode = DopplerMode.EMIT, carrierIndex = 2), emitting = true),
)

@Preview(name = "多普勒 · 当声源 · 拔了耳机 · 360 dp 大字", widthDp = 360, heightDp = 1300, fontScale = 1.3f)
@Composable
private fun DopplerEmitStoppedPreview() = DopplerPreview(
    DopplerUiState(
        settings = DopplerSettings(mode = DopplerMode.EMIT),
        route = OutputRoute.WIRED,
        stopReason = StopReason.BECOMING_NOISY,
    ),
)

@Preview(name = "多普勒 · 麦克风打不开", widthDp = 390, heightDp = 1100)
@Composable
private fun DopplerFailurePreview() = DopplerPreview(DopplerUiState(listen = DopplerListen(failure = MicFailure.OPEN_FAILED)))

@Preview(name = "多普勒 · 未授权", widthDp = 390, heightDp = 1100)
@Composable
private fun DopplerPermissionPreview() = DopplerPreview(
    DopplerUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
)

@Preview(name = "多普勒 · 本机没有麦克风", widthDp = 390, heightDp = 844)
@Composable
private fun DopplerUnsupportedPreview() = DopplerPreview(DopplerUiState(available = false, hasSpeaker = false))
