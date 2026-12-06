package dev.toolbox.feature.irshutter

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.ir.IrTransmitter
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.irremote.SendBlock
import dev.toolbox.feature.irremote.countdownSeconds
import dev.toolbox.feature.irremote.formatCarrier
import dev.toolbox.feature.irremote.formatClock
import dev.toolbox.feature.irremote.formatRanges
import dev.toolbox.feature.irremote.formatShiftPercent
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 红外快门入口。签名固定，导航图直接调用。 */
@Composable
fun IrShutterRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel {
        IrShutterViewModel(SystemShutterEmitter(IrTransmitter(context.applicationContext)), SystemClock::elapsedRealtime)
    }
    val state by vm.state.collectAsStateWithLifecycle()

    // 退到后台、锁屏、离开页面：停掉间隔拍摄和正在发的。配置变化重建（深色模式、接上键盘、折叠屏展开）
    // 不算离开：ViewModel 留着，拍摄接着走
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = LocalActivity.current
    DisposableEffect(lifecycleOwner, vm, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) vm.stopAll()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (activity?.isChangingConfigurations != true) vm.stopAll()
        }
    }
    // 间隔拍摄中保持亮屏：熄屏就会退到后台、停止
    KeepScreenOn(state.running)

    IrShutterScreen(
        state = state,
        actions = IrShutterActions(
            onBack = nav::back,
            onBrand = vm::selectBrand,
            onCommand = vm::selectCommand,
            onStepInterval = vm::stepInterval,
            onStepShots = vm::stepShots,
            onToggleRun = vm::toggleRun,
            onShootOnce = vm::shootOnce,
        ),
    )
}

/** 页面的回调，打包成一个对象，预览里用 [IrShutterActions.Noop]。 */
data class IrShutterActions(
    val onBack: () -> Unit,
    val onBrand: (CameraBrand) -> Unit,
    val onCommand: (ShutterCommand) -> Unit,
    val onStepInterval: (up: Boolean) -> Unit,
    val onStepShots: (up: Boolean) -> Unit,
    val onToggleRun: () -> Unit,
    val onShootOnce: () -> Unit,
) {
    companion object {
        val Noop = IrShutterActions({}, {}, {}, {}, {}, {}, {})
    }
}

/** 红外快门页面（无状态）：分类色读数区（已拍张数）+ 三格读数 + 相机、间隔两张卡 + 说明条 + 底部开始 / 拍一张。 */
@Composable
fun IrShutterScreen(state: IrShutterUiState, actions: IrShutterActions, modifier: Modifier = Modifier) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    // 间隔拍摄开始 / 停止各一下（按状态出：没开成不振）
    ToggleHaptic(on = state.running, origin = "irshutter")

    ToolScaffold(
        title = stringResource(R.string.tool_ir_shutter),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.irshutter_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.hasEmitter) null else {
            { BottomBar(state, actions) }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.irshutter_info_title),
                closeContentDescription = stringResource(R.string.irshutter_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.irshutter_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.irshutter_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.irshutter_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.irshutter_info_failure)),
                ),
            )
        },
    ) {
        if (!state.hasEmitter) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.irshutter_chip_unsupported))
                Text(stringResource(R.string.irshutter_no_emitter), style = ToolboxTheme.typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.irshutter_limits), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }
        ShotsPanel(state)
        ShotReadings(state)
        CameraCard(state, actions)
        val gap = ToolboxDimens.SectionGapCompact
        // 发射失败的说明连同上面的间距一起展开、收起
        FollowedBy(
            value = state.failure,
            gap = gap,
            above = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    IntervalCard(state, actions)
                    PlanNotes(state.plan, state.carrierRanges)
                }
            },
        ) {
            NoteBar(text = stringResource(R.string.irshutter_failure, it), tone = NoteTone.Caution)
        }
        NoteBar(
            text = if (state.carrierRanges.isEmpty()) {
                stringResource(R.string.irshutter_ranges_none)
            } else {
                stringResource(R.string.irshutter_ranges, formatRanges(state.carrierRanges))
            },
            label = stringResource(R.string.irshutter_ranges_label),
        )
        NoteBar(text = stringResource(R.string.irshutter_usage), label = stringResource(R.string.ui_note_usage))
        NoteBar(text = stringResource(R.string.irshutter_limits), label = stringResource(R.string.ui_note_limit))
    }
}

@Composable
private fun BottomBar(state: IrShutterUiState, actions: IrShutterActions) {
    val category = Category.WIRELESS.color
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(if (state.running) R.string.irshutter_stop else R.string.irshutter_start),
                onClick = actions.onToggleRun,
                modifier = Modifier.fillMaxWidth(),
                active = state.running,
                activeContainerColor = category.container,
                activeContentColor = ToolboxTheme.colors.ink,
                enabled = state.canToggleRun,
            )
        },
        secondary = {
            SecondaryActionButton(
                text = stringResource(
                    if (state.command == ShutterCommand.VIDEO) R.string.irshutter_send_once else R.string.irshutter_shoot_once,
                ),
                onClick = actions.onShootOnce,
                enabled = state.canShoot,
            )
        },
    )
}

/** 分类色读数区：状态标签、「发送中」、已拍张数、一句随状态变的说明。 */
@Composable
private fun ShotsPanel(state: IrShutterUiState) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    val brands = stringArrayResource(R.array.irshutter_brands)
    val commands = stringArrayResource(R.array.irshutter_commands)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusChip(
                stringResource(
                    when (state.phase) {
                        ShutterPhase.IDLE -> R.string.irshutter_chip_idle
                        ShutterPhase.RUNNING -> R.string.irshutter_chip_running
                        ShutterPhase.DONE -> R.string.irshutter_chip_done
                        ShutterPhase.STOPPED -> R.string.irshutter_chip_stopped
                    },
                ),
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (state.sending) stringResource(R.string.irshutter_sending) else "",
                style = typography.bodyStrong,
                color = category.onContainerSecondary,
                textAlign = TextAlign.End,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        val description = stringResource(R.string.irshutter_taken_description, state.shotsTaken)
        HeroReading(
            value = state.shotsTaken.toString(),
            unit = stringResource(R.string.irshutter_unit_shots),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        val shots = state.shots
        val line = when {
            state.running && shots != null -> stringResource(R.string.irshutter_running_summary, state.intervalSeconds, shots)
            state.running -> stringResource(R.string.irshutter_running_summary_unlimited, state.intervalSeconds)
            state.phase == ShutterPhase.STOPPED && state.stopReason == ShutterStopReason.BACKGROUND ->
                stringResource(R.string.irshutter_stopped_background)
            state.phase == ShutterPhase.STOPPED && state.stopReason == ShutterStopReason.FAILED ->
                stringResource(R.string.irshutter_stopped_failed)
            else -> stringResource(R.string.irshutter_selection, brands[state.brand.ordinal], commands[state.command.ordinal])
        }
        Text(line, style = typography.bodyStrong, color = category.onContainerSecondary)
    }
}

/** 下一张（秒）/ 剩余（张）/ 已用时。 */
@Composable
private fun ShotReadings(state: IrShutterUiState) {
    val missing = stringResource(R.string.value_missing)
    val next = state.nextInMillis
    val remaining = state.remainingShots
    ReadingCardRow {
        ReadingCard(
            stringResource(R.string.irshutter_reading_next),
            if (state.running && next != null) countdownSeconds(next).toString() else missing,
            dark = true,
            caption = stringResource(R.string.irshutter_caption_seconds),
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            stringResource(R.string.irshutter_reading_remaining),
            remaining?.toString() ?: stringResource(R.string.irshutter_unlimited_symbol),
            numeric = remaining != null,
            caption = stringResource(R.string.irshutter_caption_shots),
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            stringResource(R.string.irshutter_reading_elapsed),
            formatClock(state.elapsedMillis / 1000),
            size = ReadingCardSize.Small,
        )
    }
}

/** 选相机品牌和指令，下面写对应的原装遥控器。 */
@Composable
private fun CameraCard(state: IrShutterUiState, actions: IrShutterActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val brands = stringArrayResource(R.array.irshutter_brands)
    val commandNames = stringArrayResource(R.array.irshutter_commands)
    val remotes = stringArrayResource(R.array.irshutter_remotes)
    val commands = state.commands
    ControlCard(title = stringResource(R.string.irshutter_camera_title)) {
        ScrollingOptionGroup(
            labels = brands.toList(),
            selectedIndex = state.brand.ordinal,
            onSelect = { actions.onBrand(CameraBrand.entries[it]) },
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.irshutter_command_label), style = typography.label, color = colors.inkSecondary)
            OptionGroup(
                labels = commands.map { commandNames[it.ordinal] },
                selectedIndex = commands.indexOf(state.command).coerceAtLeast(0),
                onSelect = { actions.onCommand(commands[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Text(
            stringResource(R.string.irshutter_remote_for, remotes[state.brand.ordinal]),
            style = typography.label,
            color = colors.inkSecondary,
        )
    }
}

/** 间隔和张数两个步进；选了录像指令时说明不能间隔拍。 */
@Composable
private fun IntervalCard(state: IrShutterUiState, actions: IrShutterActions) {
    val colors = ToolboxTheme.colors
    val shots = state.shots
    val estimate = state.estimatedSeconds
    ControlCard(title = stringResource(R.string.irshutter_interval_title)) {
        StepperRow(
            value = state.intervalSeconds.toString(),
            caption = stringResource(R.string.irshutter_interval_caption),
            onDecrement = { actions.onStepInterval(false) },
            onIncrement = { actions.onStepInterval(true) },
            canDecrement = state.intervalIndex > 0,
            canIncrement = state.intervalIndex < INTERVAL_LADDER_SECONDS.lastIndex,
            decrementContentDescription = stringResource(R.string.irshutter_interval_shorter),
            incrementContentDescription = stringResource(R.string.irshutter_interval_longer),
        )
        StepperRow(
            value = shots?.toString() ?: stringResource(R.string.irshutter_shots_unlimited),
            caption = if (estimate != null) {
                stringResource(R.string.irshutter_shots_caption, formatClock(estimate))
            } else {
                stringResource(R.string.irshutter_shots_caption_unlimited, MAX_SHOTS)
            },
            onDecrement = { actions.onStepShots(false) },
            onIncrement = { actions.onStepShots(true) },
            canDecrement = state.shotsIndex > 0,
            canIncrement = state.shotsIndex < SHOTS_LADDER.lastIndex,
            decrementContentDescription = stringResource(R.string.irshutter_shots_fewer),
            incrementContentDescription = stringResource(R.string.irshutter_shots_more),
        )
        if (state.command == ShutterCommand.VIDEO) {
            Text(stringResource(R.string.irshutter_video_note), style = ToolboxTheme.typography.note, color = colors.inkSecondary)
        }
    }
}

/** 发不了的原因；载波挪到最近频点的说明（超过 2% 的降级用警示色）。 */
@Composable
private fun PlanNotes(plan: Pair<ShutterPlan?, SendBlock?>, ranges: List<IntRange>) {
    val (ok, block) = plan
    if (block != null) {
        NoteBar(text = blockText(block, ranges), label = stringResource(R.string.irshutter_block_label), tone = NoteTone.Caution)
    }
    val from = ok?.snappedFromHz
    if (ok != null && from != null) {
        val to = ok.pattern.carrierHz
        NoteBar(
            text = stringResource(
                if (ok.degraded) R.string.irshutter_degraded else R.string.irshutter_snapped,
                formatCarrier(from),
                formatCarrier(to),
                formatShiftPercent(from, to),
            ),
            label = stringResource(R.string.irshutter_ranges_label),
            tone = if (ok.degraded) NoteTone.Caution else NoteTone.Plain,
        )
    }
}

@Composable
private fun blockText(block: SendBlock, ranges: List<IntRange>): String = when (block) {
    SendBlock.NoEmitter -> stringResource(R.string.irshutter_block_no_emitter)
    SendBlock.NoRanges -> stringResource(R.string.irshutter_block_no_ranges)
    is SendBlock.CarrierOutOfRange -> stringResource(R.string.irshutter_block_carrier, formatCarrier(block.carrierHz), formatRanges(ranges))
    is SendBlock.Invalid -> stringResource(R.string.irshutter_block_invalid, block.problems.joinToString("；"))
}

// ── 预览 ──

private val PreviewRanges = listOf(30_000..57_000)

@Composable
private fun IrShutterPreviewFrame(state: IrShutterUiState) {
    ToolboxTheme(reducedMotion = true) {
        IrShutterScreen(state, IrShutterActions.Noop)
    }
}

@Preview(name = "待机 · 索尼", widthDp = 390, heightDp = 1500)
@Composable
private fun IrShutterIdlePreview() = IrShutterPreviewFrame(IrShutterUiState(carrierRanges = PreviewRanges))

@Preview(name = "拍摄中 · 第 12 张", widthDp = 390, heightDp = 1500)
@Composable
private fun IrShutterRunningPreview() = IrShutterPreviewFrame(
    IrShutterUiState(
        carrierRanges = PreviewRanges,
        phase = ShutterPhase.RUNNING,
        shotsTaken = 12,
        runShots = 30,
        nextInMillis = 3_200,
        elapsedMillis = 55_000,
    ),
)

@Preview(name = "已拍完 · 30 张", widthDp = 390, heightDp = 1500)
@Composable
private fun IrShutterDonePreview() = IrShutterPreviewFrame(
    IrShutterUiState(carrierRanges = PreviewRanges, phase = ShutterPhase.DONE, shotsTaken = 30, elapsedMillis = 145_000),
)

@Preview(name = "发射失败 · 已停止", widthDp = 390, heightDp = 1600)
@Composable
private fun IrShutterFailedPreview() = IrShutterPreviewFrame(
    IrShutterUiState(
        carrierRanges = PreviewRanges,
        phase = ShutterPhase.STOPPED,
        stopReason = ShutterStopReason.FAILED,
        shotsTaken = 4,
        runShots = 30,
        elapsedMillis = 15_000,
        failure = "IllegalArgumentException",
    ),
)

@Preview(name = "佳能 · 只有 38 kHz，降级发", widthDp = 390, heightDp = 1600)
@Composable
private fun IrShutterCanonDegradedPreview() = IrShutterPreviewFrame(
    IrShutterUiState(carrierRanges = listOf(38_000..38_000), brand = CameraBrand.CANON),
)

@Preview(name = "佳能 · 只有 40 kHz，发不了", widthDp = 390, heightDp = 1600)
@Composable
private fun IrShutterCanonBlockedPreview() = IrShutterPreviewFrame(
    IrShutterUiState(carrierRanges = listOf(40_000..40_000), brand = CameraBrand.CANON),
)

@Preview(name = "索尼 · 录像指令", widthDp = 390, heightDp = 1500)
@Composable
private fun IrShutterVideoPreview() = IrShutterPreviewFrame(
    IrShutterUiState(carrierRanges = PreviewRanges, command = ShutterCommand.VIDEO),
)

@Preview(name = "没有红外发射头", widthDp = 390, heightDp = 844)
@Composable
private fun IrShutterNoEmitterPreview() = IrShutterPreviewFrame(IrShutterUiState(hasEmitter = false))

@Preview(name = "拍摄中 · 不限张数 · 360 dp 大字", widthDp = 360, heightDp = 1800, fontScale = 1.3f)
@Composable
private fun IrShutterLargeFontPreview() = IrShutterPreviewFrame(
    IrShutterUiState(
        carrierRanges = PreviewRanges,
        shotsIndex = SHOTS_LADDER.lastIndex,
        phase = ShutterPhase.RUNNING,
        shotsTaken = 128,
        nextInMillis = 800,
        elapsedMillis = 3_725_000,
    ),
)
