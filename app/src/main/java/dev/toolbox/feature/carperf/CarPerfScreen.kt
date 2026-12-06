package dev.toolbox.feature.carperf

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.appViewModel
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
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageSettled

/** 车辆性能计入口。签名固定，导航图直接调用。 */
@Composable
fun CarPerfRoute(nav: AppNavigator) {
    val vm = appViewModel {
        CarPerfViewModel(
            location = it.sources.location,
            accelerometer = it.sources.sensor(DataSourceId.ACCELEROMETER),
            gnssPresent = it.hardware.has(Hardware.GNSS),
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    val settled by rememberPageSettled()
    LaunchedEffect(gate.state.isReady, settled) { vm.setActive(gate.state.isReady && settled) }
    // 布置着：人在车里不碰屏幕，保持亮屏；马达一振就进加速度计读数，整页不出触感
    KeepScreenOn(state.armed)
    QuietHaptics(active = state.armed, reason = "carperf-measuring")
    // 退到后台、锁屏：定位和加速度计已经关了，布置着的这一次作废（配置变化重建时不算）
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current
    DisposableEffect(lifecycle, vm, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) vm.onBackground()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    CarPerfScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        // 带上页面此刻按钮的样子：刚自动出了结果、按钮还没换回「开始」时，这一下不会马上又布置一次
        onPrimary = { vm.primary(state.armed) },
        onSelectMode = vm::selectMode,
        onReset = vm::reset,
    )
}

/**
 * 车辆性能计页面（无状态）。
 *
 * @param onPrimary 主按钮：开始 ↔ 停止。
 * @param onReset 清空成绩。
 */
@Composable
internal fun CarPerfScreen(
    state: CarPerfUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onPrimary: () -> Unit,
    onSelectMode: (PerfMode) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    // 自动出了结果给「确认」，作废给「拒绝」（规则见 outcomeHaptic）
    TransitionHaptic(state.phase, origin = "carperf", kind = ::outcomeHaptic)
    ToolScaffold(
        title = stringResource(R.string.tool_vehicle_performance),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.carperf_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.available) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(if (state.armed) R.string.carperf_stop else R.string.carperf_start),
                            onClick = onPrimary,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.armed,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = state.canToggle(permission.isReady),
                            textKey = state.armed,
                        )
                    },
                    secondary = { SecondaryActionButton(stringResource(R.string.carperf_reset), onReset) },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.carperf_info_title),
                closeContentDescription = stringResource(R.string.carperf_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.carperf_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.carperf_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.carperf_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.carperf_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.carperf_status_unsupported))
                Text(
                    text = stringResource(if (!state.gnssPresent) R.string.carperf_unsupported_gnss else R.string.carperf_unsupported_accel),
                    style = typography.bodyStrong,
                    color = colors.ink,
                )
            }
            NoteBar(text = stringResource(R.string.carperf_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }

        // 权限提示 ↔ 读数：同一个分类色块上换，只按种类换；权限提示带着当时的权限状态，退场时照旧画
        val kind = state.panelKind(permission.isReady)
        PanelSwap(target = Triple(kind, state, permission), key = { it.first }) { (shown, shownState, shownPermission) ->
            when (shown) {
                CarPerfPanelKind.PROMPT -> PermissionPrompt(
                    state = shownPermission,
                    rationale = stringResource(R.string.carperf_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                CarPerfPanelKind.READING, CarPerfPanelKind.UNSUPPORTED -> ReadingPanel(shownState)
            }
        }

        NoteBar(text = stringResource(R.string.carperf_safety), tone = NoteTone.Caution)

        ControlCard(title = stringResource(R.string.carperf_mode_title)) {
            OptionGroup(
                labels = stringArrayResource(R.array.carperf_modes).toList(),
                selectedIndex = state.mode.ordinal,
                onSelect = { onSelectMode(PerfMode.entries[it]) },
                disabledIndices = state.disabledModes.mapTo(mutableSetOf()) { it.ordinal },
            )
        }

        when (state.mode) {
            PerfMode.ACCEL -> AccelCards(state.perf.accel)
            PerfMode.BRAKE -> BrakeCards(state.perf.brake)
            PerfMode.CORNER -> CornerCards(state.perf.corner, state.perf.headingKnown)
        }

        NoteBar(text = stringResource(usageText(state.mode)), label = stringResource(R.string.ui_note_usage))
        NoteBar(text = stringResource(R.string.carperf_limit), label = stringResource(R.string.ui_note_limit))
    }
}

/** 主读数区：状态标签（和结果的警示标签）、大字（车速或当前 g）、一行说明。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingPanel(state: CarPerfUiState) {
    val category = Category.POSITION.color
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val perf = state.perf
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(stringResource(chipLabel(perf)))
            when (state.resultQuality) {
                FixQuality.POOR -> StatusChip(stringResource(R.string.carperf_chip_poor_fix), tone = ChipTone.Alert)
                FixQuality.UNKNOWN -> StatusChip(stringResource(R.string.carperf_chip_unknown_fix), tone = ChipTone.Alert)
                FixQuality.GOOD, null -> Unit
            }
        }
        if (perf.mode == PerfMode.CORNER) {
            val g = perf.liveG?.let(PerfMath::formatG) ?: missing
            val description = stringResource(R.string.carperf_g_description, g)
            HeroReading(
                value = g,
                unit = stringResource(R.string.carperf_unit_g),
                style = typography.readingPanel,
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
            )
        } else {
            val speed = perf.speedMps?.let(PerfMath::formatKmh) ?: missing
            val description = stringResource(R.string.carperf_speed_description, speed)
            HeroReading(
                value = speed,
                unit = stringResource(R.string.carperf_unit_kmh),
                style = typography.readingPanel,
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
            )
        }
        Text(text = panelLine(perf), style = typography.bodyStrong, color = category.onContainerSecondary)
    }
}

@Composable
private fun AccelCards(result: AccelResult?) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.carperf_accel_100),
            value = result?.t100?.let { stringResource(R.string.carperf_seconds_value, PerfMath.formatSeconds(it)) } ?: missing,
            dark = true,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.carperf_accel_60),
            value = result?.t60?.let { stringResource(R.string.carperf_seconds_value, PerfMath.formatSeconds(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.carperf_peak),
            value = result?.peakG?.let { stringResource(R.string.carperf_g_value, PerfMath.formatG(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

@Composable
private fun BrakeCards(result: BrakeResult?) {
    val missing = stringResource(R.string.value_missing)
    // 初速不到 100 km/h：标题写实际初速，下面给折算到 100 的距离
    val below100 = result?.takeIf { it.distanceFrom100 == null }
    ReadingCardRow {
        ReadingCard(
            label = below100?.let { stringResource(R.string.carperf_brake_from, PerfMath.formatKmhWhole(it.initialSpeed)) }
                ?: stringResource(R.string.carperf_brake_100),
            value = result?.let { stringResource(R.string.carperf_meters_value, PerfMath.formatMeters(it.distanceFrom100 ?: it.distance)) }
                ?: missing,
            dark = true,
            size = ReadingCardSize.Small,
            caption = below100?.let { stringResource(R.string.carperf_brake_folded, PerfMath.formatMeters(it.folded100)) },
        )
        ReadingCard(
            label = stringResource(R.string.carperf_initial),
            // 单位写在说明行：「79.9 km/h」整串放不下，会缩得比旁边两格小一半
            value = result?.let { PerfMath.formatKmh(it.initialSpeed) } ?: missing,
            size = ReadingCardSize.Small,
            caption = stringResource(R.string.carperf_unit_kmh),
        )
        ReadingCard(
            label = stringResource(R.string.carperf_mean_decel),
            value = result?.let { stringResource(R.string.carperf_g_value, PerfMath.formatG(it.meanDecelG)) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

@Composable
private fun CornerCards(result: CornerResult?, headingKnown: Boolean) {
    val missing = stringResource(R.string.value_missing)
    // 不知道车头方向时左右两格说明怎么才能分出来
    val sideCaption = if (result?.leftG == null && !headingKnown) stringResource(R.string.carperf_heading_unknown) else null
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.carperf_peak),
            value = result?.let { stringResource(R.string.carperf_g_value, PerfMath.formatG(it.peakG)) } ?: missing,
            dark = true,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.carperf_left),
            value = result?.leftG?.let { stringResource(R.string.carperf_g_value, PerfMath.formatG(it)) } ?: missing,
            size = ReadingCardSize.Small,
            caption = sideCaption,
        )
        ReadingCard(
            label = stringResource(R.string.carperf_right),
            value = result?.rightG?.let { stringResource(R.string.carperf_g_value, PerfMath.formatG(it)) } ?: missing,
            size = ReadingCardSize.Small,
            caption = sideCaption,
        )
    }
}

private fun chipLabel(perf: PerfSnapshot): Int = when (perf.phase) {
    PerfPhase.IDLE -> R.string.carperf_chip_idle
    PerfPhase.WAIT_FIX -> R.string.carperf_chip_wait_fix
    PerfPhase.WAIT_REFERENCE, PerfPhase.ACCEL_SETTLING -> R.string.carperf_chip_wait
    PerfPhase.ACCEL_READY -> R.string.carperf_chip_accel_ready
    PerfPhase.ACCEL_TIMING -> R.string.carperf_chip_timing
    PerfPhase.BRAKE_READY ->
        if (brakeFastEnough(perf)) R.string.carperf_chip_brake_ready else R.string.carperf_chip_brake_slow
    PerfPhase.BRAKING -> R.string.carperf_chip_braking
    PerfPhase.CORNERING -> R.string.carperf_chip_cornering
    PerfPhase.RESULT -> R.string.carperf_chip_result
    PerfPhase.VOID -> R.string.carperf_chip_void
}

private fun brakeFastEnough(perf: PerfSnapshot): Boolean = (perf.speedMps ?: 0.0) >= BrakeMath.MIN_START_SPEED

@Composable
private fun panelLine(perf: PerfSnapshot): String {
    val missing = stringResource(R.string.value_missing)
    val kmh = perf.speedMps?.let(PerfMath::formatKmh) ?: missing
    return when (perf.phase) {
        PerfPhase.IDLE -> stringResource(if (perf.interrupted) R.string.carperf_line_interrupted else R.string.carperf_line_idle)
        PerfPhase.WAIT_FIX -> stringResource(R.string.carperf_line_wait_fix)
        PerfPhase.WAIT_REFERENCE -> stringResource(R.string.carperf_line_wait_reference)
        PerfPhase.ACCEL_SETTLING -> stringResource(R.string.carperf_line_settling)
        PerfPhase.ACCEL_READY -> stringResource(R.string.carperf_line_accel_ready)
        PerfPhase.ACCEL_TIMING -> stringResource(R.string.carperf_line_timing, PerfMath.formatTimer(perf.elapsedSeconds ?: 0.0))
        PerfPhase.BRAKE_READY ->
            stringResource(if (brakeFastEnough(perf)) R.string.carperf_line_brake_ready else R.string.carperf_line_brake_slow, kmh)
        PerfPhase.BRAKING -> stringResource(R.string.carperf_line_braking, kmh)
        PerfPhase.CORNERING -> stringResource(R.string.carperf_line_cornering)
        PerfPhase.RESULT -> resultLine(perf) ?: stringResource(R.string.carperf_line_idle)
        PerfPhase.VOID -> stringResource(voidLine(perf.voidReason))
    }
}

@Composable
private fun resultLine(perf: PerfSnapshot): String? = when (perf.mode) {
    PerfMode.ACCEL -> perf.accel?.let { a ->
        val t100 = a.t100
        val t60 = a.t60
        when {
            t100 != null -> stringResource(R.string.carperf_line_result_accel_100, PerfMath.formatSeconds(t100))
            t60 != null -> stringResource(R.string.carperf_line_result_accel_60, PerfMath.formatSeconds(t60))
            else -> null
        }
    }
    PerfMode.BRAKE -> perf.brake?.let { b ->
        stringResource(R.string.carperf_line_result_brake, PerfMath.formatKmhWhole(b.initialSpeed), PerfMath.formatMeters(b.distance))
    }
    PerfMode.CORNER -> perf.corner?.let { c -> stringResource(R.string.carperf_line_result_corner, PerfMath.formatG(c.peakG)) }
}

private fun voidLine(reason: VoidReason?): Int = when (reason) {
    VoidReason.TOO_GENTLE -> R.string.carperf_line_void_gentle
    VoidReason.FIX_LOST -> R.string.carperf_line_void_fix_lost
    VoidReason.NOT_STOPPED -> R.string.carperf_line_void_not_stopped
    VoidReason.LIFTED_EARLY -> R.string.carperf_line_void_lifted
    VoidReason.TIMEOUT -> R.string.carperf_line_void_timeout
    null -> R.string.carperf_line_idle
}

private fun usageText(mode: PerfMode): Int = when (mode) {
    PerfMode.ACCEL -> R.string.carperf_usage_accel
    PerfMode.BRAKE -> R.string.carperf_usage_brake
    PerfMode.CORNER -> R.string.carperf_usage_corner
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

@Composable
private fun CarPerfPreviewFrame(state: CarPerfUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        CarPerfScreen(state, permission, {}, {}, {}, {}, {})
    }
}

@Preview(name = "加速 · 出成绩", widthDp = 390, heightDp = 1300)
@Composable
private fun CarPerfAccelResultPreview() = CarPerfPreviewFrame(
    CarPerfUiState(
        perf = PerfSnapshot(
            phase = PerfPhase.RESULT,
            speedMps = 26.1,
            accel = AccelResult(t60 = 4.12, t100 = 8.87, peakG = 0.52, quality = FixQuality.GOOD),
        ),
    ),
)

@Preview(name = "加速 · 计时中", widthDp = 390, heightDp = 1300)
@Composable
private fun CarPerfTimingPreview() = CarPerfPreviewFrame(
    CarPerfUiState(
        perf = PerfSnapshot(phase = PerfPhase.ACCEL_TIMING, speedMps = 12.4, elapsedSeconds = 3.2, accel = AccelResult()),
    ),
)

@Preview(name = "等定位", widthDp = 390, heightDp = 1300)
@Composable
private fun CarPerfWaitingPreview() = CarPerfPreviewFrame(CarPerfUiState(perf = PerfSnapshot(phase = PerfPhase.WAIT_FIX)))

@Preview(name = "未授权", widthDp = 390, heightDp = 1300)
@Composable
private fun CarPerfPermissionPreview() = CarPerfPreviewFrame(
    CarPerfUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "没有卫星定位", widthDp = 390, heightDp = 844)
@Composable
private fun CarPerfUnsupportedPreview() = CarPerfPreviewFrame(CarPerfUiState(gnssPresent = false))

@Preview(name = "没测成", widthDp = 390, heightDp = 1300)
@Composable
private fun CarPerfVoidPreview() = CarPerfPreviewFrame(
    CarPerfUiState(perf = PerfSnapshot(phase = PerfPhase.VOID, voidReason = VoidReason.FIX_LOST, speedMps = 18.0)),
)

@Preview(name = "刹车 · 初速不到 100 · 精度未知 · 360 dp 大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun CarPerfBrakePreview() = CarPerfPreviewFrame(
    CarPerfUiState(
        perf = PerfSnapshot(
            mode = PerfMode.BRAKE,
            phase = PerfPhase.RESULT,
            speedMps = 0.0,
            brake = BrakeResult(
                initialSpeed = 22.2,
                distance = 27.4,
                distanceFrom100 = null,
                meanDecelG = 0.92,
                folded100 = 42.8,
                quality = FixQuality.UNKNOWN,
                onsetNanos = 0L,
                stopNanos = 0L,
            ),
        ),
    ),
)

@Preview(name = "过弯 · 记录中", widthDp = 390, heightDp = 1300)
@Composable
private fun CarPerfCornerPreview() = CarPerfPreviewFrame(
    CarPerfUiState(
        perf = PerfSnapshot(
            mode = PerfMode.CORNER,
            phase = PerfPhase.CORNERING,
            liveG = 0.31,
            corner = CornerResult(peakG = 0.48, leftG = 0.48, rightG = 0.36),
            headingKnown = true,
        ),
    ),
)
