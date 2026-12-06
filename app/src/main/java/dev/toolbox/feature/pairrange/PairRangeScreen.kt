package dev.toolbox.feature.pairrange

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.sonar.SonarMath
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.roundToInt

/** 双机声学测距入口。签名固定，导航图直接调用。 */
@Composable
fun PairRangeRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { PairRangeViewModel(context, it.sources.microphone) }
    // 转场走完再订阅（输出路由的监听也在这时才注册）；转场期间是初始状态，读数「—」
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    AudioPageEffects(playing = state.running, onStop = vm::stop)
    // 测量时靠麦克风听两台的声音：马达那一下可能被当成一声，测量期间整个界面不出触感
    QuietHaptics(active = state.running, reason = "pairrange-measuring")
    // 测量中权限被收回：停
    LaunchedEffect(gate.state.isReady) { if (!gate.state.isReady) vm.stop() }
    PairRangeScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = vm::toggle,
        onToggleZero = vm::toggleZero,
        onStepTemp = vm::stepTemp,
        onRetry = vm::retry,
    )
}

/** 双机声学测距页面（无状态）。 */
@Composable
fun PairRangeScreen(
    state: PairUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onToggleZero: () -> Unit,
    onStepTemp: (up: Boolean) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val missing = stringResource(R.string.value_missing)
    val ready = permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_pair_ranging),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.pairrange_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.available) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(if (state.running) R.string.pairrange_stop else R.string.pairrange_start),
                            onClick = onToggle,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.running,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = ready,
                        )
                    },
                    secondary = {
                        SecondaryActionButton(
                            text = stringResource(if (state.zeroed) R.string.pairrange_unzero else R.string.pairrange_zero),
                            onClick = onToggleZero,
                            enabled = state.canToggleZero,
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
                title = stringResource(R.string.pairrange_info_title),
                closeContentDescription = stringResource(R.string.pairrange_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.pairrange_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.pairrange_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.pairrange_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.pairrange_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(PanelGap)) {
                StatusChip(stringResource(R.string.pairrange_status_unsupported))
                Text(stringResource(R.string.pairrange_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.pairrange_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }
        val failure = state.measure.failure
        val slot = when {
            !ready -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、读数区之间换的时候淡出淡入、高度平滑过渡；只按种类换，读数变化不触发
        AnimatedContent(
            targetState = slot,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            contentKey = { it::class },
            label = "pairrange-panel",
        ) { s ->
            when (s) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = s.permission,
                    rationale = stringResource(R.string.pairrange_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> FailurePanel(s.failure, onRetry)
                PanelSlot.Reading -> PairPanel(state, missing)
            }
        }
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.pairrange_spread),
                PairMath.formatSpread(state.spread)?.let { stringResource(R.string.pairrange_spread_value, it) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.pairrange_snr),
                PairMath.formatSnr(state.snrDb)?.let { stringResource(R.string.pairrange_snr_value, it) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.pairrange_reply_error),
                PairMath.formatReplyError(state.replyErrorSeconds)?.let { stringResource(R.string.pairrange_reply_error_value, it) }
                    ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        // 插上耳机、连上蓝牙时出现的提醒：连同间距一起展开、收起
        FollowedBy(
            value = state.route.takeIf { state.externalOutput },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                ControlCard {
                    StepperRow(
                        value = SonarMath.formatTemp(state.tempC),
                        caption = stringResource(R.string.pairrange_temp_caption, state.speed.roundToInt()),
                        onDecrement = { onStepTemp(false) },
                        onIncrement = { onStepTemp(true) },
                        canDecrement = state.canColder,
                        canIncrement = state.canWarmer,
                        decrementContentDescription = stringResource(R.string.pairrange_colder),
                        incrementContentDescription = stringResource(R.string.pairrange_warmer),
                    )
                }
            },
        ) { route ->
            NoteBar(
                text = stringResource(R.string.pairrange_warn_external, stringResource(route.label)),
                label = stringResource(R.string.ui_note_caution),
                tone = NoteTone.Caution,
            )
        }
        NoteBar(text = stringResource(R.string.pairrange_usage), label = stringResource(R.string.ui_note_usage))
        NoteBar(text = stringResource(R.string.pairrange_limit), label = stringResource(R.string.ui_note_limit))
        NoteBar(text = stringResource(R.string.pairrange_formula), label = stringResource(R.string.ui_note_formula))
        NoteBar(
            text = stringResource(R.string.pairrange_caution),
            label = stringResource(R.string.ui_note_caution),
            tone = NoteTone.Caution,
        )
    }
}

/** 主读数区：状态、归零与否（或回应不准）、距离、说明、停止原因。 */
@Composable
private fun PairPanel(state: PairUiState, missing: String) {
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val status = state.status
    val statusText = stringResource(
        when (status) {
            PairStatus.READY -> R.string.pairrange_status_ready
            PairStatus.STARTING -> R.string.pairrange_status_starting
            PairStatus.NOT_HEARD -> R.string.pairrange_status_not_heard
            PairStatus.SEARCHING -> R.string.pairrange_status_searching
            PairStatus.RANGING -> R.string.pairrange_status_ranging
            PairStatus.LOST -> R.string.pairrange_status_lost
            PairStatus.LAST -> R.string.pairrange_status_last
        },
    )
    val text = stringResource(
        when {
            state.tooSlow -> R.string.pairrange_text_too_slow
            else -> when (status) {
                PairStatus.READY -> R.string.pairrange_text_ready
                PairStatus.STARTING -> R.string.pairrange_text_starting
                PairStatus.NOT_HEARD -> R.string.pairrange_text_not_heard
                PairStatus.SEARCHING -> R.string.pairrange_text_searching
                PairStatus.RANGING -> R.string.pairrange_text_ranging
                PairStatus.LOST -> R.string.pairrange_text_lost
                PairStatus.LAST -> R.string.pairrange_text_last
            }
        },
    )
    val value = PairMath.formatDistance(state.distance) ?: missing
    val description = stringResource(R.string.pairrange_reading_description, value)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(PanelGap)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(statusText, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Spacer(Modifier.weight(1f))
            if (state.replyBad) {
                StatusChip(stringResource(R.string.pairrange_chip_reply_bad), tone = ChipTone.Alert)
            } else {
                StatusChip(
                    stringResource(if (state.zeroed) R.string.pairrange_chip_zeroed else R.string.pairrange_chip_raw),
                    tone = ChipTone.Track,
                )
            }
        }
        HeroReading(
            value = value,
            unit = stringResource(R.string.pairrange_unit_m),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        // 拔耳机、被抢走音频焦点时的说明：连同间距一起展开、收起
        FollowedBy(
            value = state.measure.stopReason?.message,
            gap = PanelGap,
            above = { Text(text = text, style = typography.bodyStrong, color = category.onContainerSecondary) },
        ) {
            Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
        }
    }
}

/** 主读数区的位置上放什么：权限提示、出错面板、读数区。按种类过渡（[AnimatedContent] 的 contentKey）。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/** 主读数区里各行的间距。 */
private val PanelGap = 12.dp

/** 麦克风打不开或中途断了：占主读数区的位置，说明原因，给「重试」。 */
@Composable
private fun FailurePanel(failure: MicFailure, onRetry: () -> Unit) {
    InstrumentPanel(
        containerColor = Category.SIZE_ANGLE.color.container,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = stringResource(
                when (failure) {
                    MicFailure.OPEN_FAILED -> R.string.pairrange_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.pairrange_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.pairrange_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

/** 相距约 1.95 m 的几次测量（x，秒）。 */
private val previewRecent = listOf(0.011370, 0.011381, 0.011375, 0.011368, 0.011379)

@Composable
private fun PairPreview(state: PairUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        PairRangeScreen(state, permission, {}, {}, {}, {}, {}, {})
    }
}

private fun running(readout: PairReadout?, zeroX: Double? = null) =
    PairUiState(measure = PairMeasure(running = true, readout = readout, zeroX = zeroX))

@Preview(name = "双机测距 · 未开始", widthDp = 390, heightDp = 1000)
@Composable
private fun PairIdlePreview() = PairPreview(PairUiState())

@Preview(name = "双机测距 · 在找对方", widthDp = 390, heightDp = 1000)
@Composable
private fun PairSearchingPreview() = PairPreview(running(PairReadout(phase = PairPhase.SEARCHING)))

@Preview(name = "双机测距 · 测距中", widthDp = 390, heightDp = 1000)
@Composable
private fun PairRangingPreview() = PairPreview(
    running(PairReadout(phase = PairPhase.RANGING, recent = previewRecent, snrDb = 18.4, replyErrorSeconds = 10e-6)),
)

@Preview(name = "双机测距 · 已归零 · 回应不准", widthDp = 390, heightDp = 1000)
@Composable
private fun PairZeroedPreview() = PairPreview(
    running(
        PairReadout(phase = PairPhase.RANGING, recent = previewRecent, snrDb = 21.0, replyErrorSeconds = 85e-6, replyBad = true),
        zeroX = 0.000412,
    ),
)

@Preview(name = "双机测距 · 对方不见了 · 来不及回应", widthDp = 390, heightDp = 1000)
@Composable
private fun PairLostPreview() = PairPreview(
    running(PairReadout(phase = PairPhase.LOST, snrDb = 12.0, replyErrorSeconds = -6e-6, lateStreak = 3)),
)

@Preview(name = "双机测距 · 没听到自己 · 接着耳机 · 360 dp 大字", widthDp = 360, heightDp = 1200, fontScale = 1.3f)
@Composable
private fun PairNotHeardPreview() = PairPreview(
    PairUiState(
        tempC = -5,
        measure = PairMeasure(running = true, readout = PairReadout(phase = PairPhase.NOT_HEARD)),
        route = OutputRoute.WIRED,
    ),
)

@Preview(name = "双机测距 · 上次结果 · 拔了耳机", widthDp = 390, heightDp = 1000)
@Composable
private fun PairStoppedByOutputPreview() = PairPreview(
    PairUiState(
        measure = PairMeasure(
            running = false,
            readout = PairReadout(phase = PairPhase.RANGING, recent = previewRecent, snrDb = 18.4, replyErrorSeconds = 10e-6),
            stopReason = StopReason.BECOMING_NOISY,
        ),
    ),
)

@Preview(name = "双机测距 · 麦克风打不开", widthDp = 390, heightDp = 1000)
@Composable
private fun PairFailurePreview() = PairPreview(PairUiState(measure = PairMeasure(failure = MicFailure.OPEN_FAILED)))

@Preview(name = "双机测距 · 未授权", widthDp = 390, heightDp = 1000)
@Composable
private fun PairPermissionPreview() = PairPreview(
    PairUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
)

@Preview(name = "双机测距 · 本机没有麦克风", widthDp = 390, heightDp = 844)
@Composable
private fun PairUnsupportedPreview() = PairPreview(PairUiState(available = false))
