package dev.toolbox.feature.elevator

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.abs

/** 电梯测速入口。签名固定，导航图直接调用。 */
@Composable
fun ElevatorRoute(nav: AppNavigator) {
    val vm = appViewModel {
        ElevatorViewModel(
            accelerometer = it.sources.sensor(DataSourceId.ACCELEROMETER),
            gravity = it.sources.sensor(DataSourceId.GRAVITY),
            pressure = it.sources.sensor(DataSourceId.PRESSURE),
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    // 曲线约每秒一份，来了只往缓冲里换，图表在绘制阶段读
    val trace by vm.trace.collectAsStateWithLifecycle()
    val buffer = remember { TimeSeriesBuffer(TRACE_CAPACITY, lineCount = 2) }
    LaunchedEffect(trace, buffer) { buffer.setTrace(trace) }
    // 校准、等启动、运行中：人在电梯里不碰屏幕，保持亮屏；马达一振就进读数，整页不出触感
    KeepScreenOn(state.measuring)
    QuietHaptics(active = state.measuring, reason = "elevator-measuring")
    // 退到后台、被别的页面盖住：传感器已经注销，没测完的这一次作废（配置变化重建时不算）
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current
    DisposableEffect(lifecycle, vm, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) vm.onPageHidden()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    ElevatorScreen(
        state = state,
        trace = buffer,
        chartWindowMillis = trace.windowMillis,
        onBack = nav::back,
        // 带上页面此刻显示的阶段：引擎刚自动出了结果、标签还没换时，这一下按「手动结束」算，不会变成「再测一次」
        onPrimary = { vm.primary(state.phase) },
        onRetry = vm::retry,
        onStepFloor = vm::stepFloor,
        onRawData = { nav.openDataSource(DataSourceId.ACCELEROMETER) },
    )
}

private const val TRACE_CAPACITY = ElevatorEngine.TRACE_POINTS + 2

private fun TimeSeriesBuffer.setTrace(t: ElevatorTrace) =
    replaceAll(t.size, { t.timesMillis[it] }, { line, i -> if (line == 0) t.speed[i] else t.accel[i] })

/**
 * 电梯测速页面（无状态）。
 *
 * @param trace 曲线缓冲：第 0 条线是速度，第 1 条是竖直加速度。
 * @param chartWindowMillis 图表的时间窗（至少 10 秒，整段更长时放得下整段）。
 * @param onPrimary 主按钮：开始 / 再测一次 / 取消 / 手动结束，按阶段由 ViewModel 决定。
 * @param onStepFloor 层高加减一格（+1 / −1，单位 0.1 m）。
 */
@Composable
fun ElevatorScreen(
    state: ElevatorUiState,
    trace: TimeSeriesBuffer,
    chartWindowMillis: Long,
    onBack: () -> Unit,
    onPrimary: () -> Unit,
    onRetry: () -> Unit,
    onStepFloor: (Int) -> Unit,
    onRawData: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val ride = state.ride
    // 运行中自动出了结果：振一下（规则见 resultHaptic）
    TransitionHaptic(ride.phase, origin = "elevator", kind = ::resultHaptic)
    ToolScaffold(
        title = stringResource(R.string.tool_elevator),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.elevator_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.available) {
            null
        } else {
            {
                val active = ride.running
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(primaryLabel(ride.phase)),
                            onClick = onPrimary,
                            modifier = Modifier.fillMaxWidth(),
                            active = active,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = !ride.failed,
                            textKey = ride.phase,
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
                title = stringResource(R.string.elevator_info_title),
                closeContentDescription = stringResource(R.string.elevator_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.elevator_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.elevator_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.elevator_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.elevator_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.elevator_status_unsupported))
                Text(stringResource(R.string.elevator_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.elevator_reference), label = stringResource(R.string.ui_note_reference))
            return@ToolScaffold
        }

        // 出错 ↔ 读数：同一个分类色块上换，只按种类换，读数变化不触发
        val panel = if (ride.failed) ElevatorPanelKind.FAILURE else ElevatorPanelKind.READING
        PanelSwap(target = panel to ride, key = { it.first }) { (shown, shownRide) ->
            when (shown) {
                ElevatorPanelKind.FAILURE -> FailurePanel(onRetry)
                ElevatorPanelKind.READING -> ReadingPanel(shownRide)
            }
        }

        ChartCard(
            title = stringResource(R.string.elevator_chart_title),
            legend = { ChartLegend(stringResource(R.string.elevator_chart_legend), line = ChartLines.primary) },
        ) {
            TimeSeriesChart(
                data = trace,
                lines = listOf(ChartLines.primary, ChartLines.y),
                contentDescription = stringResource(R.string.elevator_chart_description),
                windowMillis = chartWindowMillis,
                range = ChartRange.Auto(minSpan = 2f, includeZero = true),
                referenceLines = listOf(0f),
                emptyText = stringResource(R.string.ui_chart_no_data),
            )
        }

        val result = ride.result
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.elevator_distance),
                value = result?.let { stringResource(R.string.elevator_distance_value, ElevatorMath.formatHeight(it.height)) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
                caption = stringResource(heightCaption(result?.quality, state.hasBarometer)),
            )
            ReadingCard(
                label = stringResource(R.string.elevator_duration),
                value = result?.let { stringResource(R.string.elevator_duration_value, ElevatorMath.formatSeconds(it.durationSeconds)) }
                    ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.elevator_floors),
                value = ride.floors?.let { stringResource(R.string.elevator_floors_value, it) } ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.elevator_floors_caption, ElevatorMath.formatFloorHeight(ride.floorTenths)),
            )
        }

        ControlCard(title = stringResource(R.string.elevator_floor_title)) {
            StepperRow(
                value = ElevatorMath.formatFloorHeight(ride.floorTenths),
                caption = stringResource(R.string.elevator_floor_caption),
                onDecrement = { onStepFloor(-1) },
                onIncrement = { onStepFloor(1) },
                canDecrement = state.canDecreaseFloor,
                canIncrement = state.canIncreaseFloor,
                decrementContentDescription = stringResource(R.string.elevator_floor_decrease),
                incrementContentDescription = stringResource(R.string.elevator_floor_increase),
            )
        }

        NoteBar(text = stringResource(R.string.elevator_usage), label = stringResource(R.string.ui_note_usage))
        NoteBar(text = stringResource(R.string.elevator_limit), label = stringResource(R.string.ui_note_limit))
        NoteBar(text = stringResource(R.string.elevator_reference), label = stringResource(R.string.ui_note_reference))
    }
}

/** 主读数区放什么。 */
private enum class ElevatorPanelKind { FAILURE, READING }

/** 主读数区：阶段标签（和结果的警示标签）、速度大字、一行说明。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingPanel(ride: ElevatorSnapshot) {
    val category = Category.MOTION.color
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(stringResource(chipLabel(ride)))
            val result = ride.result
            if (result != null) {
                if (result.quality == RideQuality.MISMATCH) {
                    StatusChip(stringResource(R.string.elevator_chip_mismatch), tone = ChipTone.Alert)
                }
                when (result.ending) {
                    RideEnding.MANUAL -> StatusChip(stringResource(R.string.elevator_chip_manual), tone = ChipTone.Alert)
                    RideEnding.TIMEOUT -> StatusChip(stringResource(R.string.elevator_chip_timeout), tone = ChipTone.Alert)
                    RideEnding.NORMAL -> Unit
                }
            }
        }
        val speed = heroSpeed(ride)?.let(ElevatorMath::formatSpeed) ?: missing
        val description = stringResource(R.string.elevator_speed_description, speed)
        HeroReading(
            value = speed,
            unit = stringResource(R.string.elevator_unit_speed),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        Text(
            text = panelLine(ride),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
    }
}

/** 开始以后加速度计一直没有读数：占主读数区的位置，说明原因，给「重试」。 */
@Composable
private fun FailurePanel(onRetry: () -> Unit) {
    InstrumentPanel(containerColor = Category.MOTION.color.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text(
            text = stringResource(R.string.elevator_failure),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(text = stringResource(R.string.elevator_retry), onClick = onRetry, modifier = Modifier.fillMaxWidth())
    }
}

/** 大字显示的速度（绝对值）：等启动时 0，运行中是实时值，有结果时是最高速度，其余没有。 */
private fun heroSpeed(ride: ElevatorSnapshot): Double? = when (ride.phase) {
    ElevatorPhase.ARMED -> 0.0
    ElevatorPhase.MOVING -> ride.liveSpeed?.let(::abs)
    ElevatorPhase.RESULT -> ride.result?.maxSpeed
    ElevatorPhase.IDLE, ElevatorPhase.CALIBRATING -> null
}

private fun chipLabel(ride: ElevatorSnapshot): Int = when (ride.phase) {
    ElevatorPhase.IDLE -> R.string.elevator_chip_idle
    ElevatorPhase.CALIBRATING -> R.string.elevator_chip_calibrating
    ElevatorPhase.ARMED -> R.string.elevator_chip_armed
    ElevatorPhase.MOVING ->
        if (ride.direction == RideDirection.DOWN) R.string.elevator_chip_moving_down else R.string.elevator_chip_moving_up
    ElevatorPhase.RESULT ->
        if (ride.result?.direction == RideDirection.DOWN) R.string.elevator_chip_down else R.string.elevator_chip_up
}

@Composable
private fun panelLine(ride: ElevatorSnapshot): String = when (ride.phase) {
    ElevatorPhase.IDLE -> stringResource(
        when (ride.interruption) {
            ElevatorInterruption.PAGE_HIDDEN -> R.string.elevator_line_interrupted
            ElevatorInterruption.READINGS_GAP -> R.string.elevator_line_gap
            null -> R.string.elevator_line_idle
        },
    )
    ElevatorPhase.CALIBRATING ->
        stringResource(if (ride.unsteady) R.string.elevator_line_unsteady else R.string.elevator_line_calibrating)
    ElevatorPhase.ARMED -> stringResource(if (ride.vetoed) R.string.elevator_line_vetoed else R.string.elevator_line_armed)
    ElevatorPhase.MOVING -> stringResource(R.string.elevator_line_moving, ElevatorMath.formatDistance(ride.liveHeight ?: 0.0))
    ElevatorPhase.RESULT -> {
        val r = ride.result
        if (r == null) {
            stringResource(R.string.elevator_line_idle)
        } else {
            stringResource(R.string.elevator_line_result, ElevatorMath.formatAccel(r.startAccel), ElevatorMath.formatAccel(r.brakeAccel))
        }
    }
}

private fun primaryLabel(phase: ElevatorPhase): Int = when (phase) {
    ElevatorPhase.IDLE -> R.string.elevator_start
    ElevatorPhase.RESULT -> R.string.elevator_again
    ElevatorPhase.CALIBRATING, ElevatorPhase.ARMED -> R.string.elevator_cancel
    ElevatorPhase.MOVING -> R.string.elevator_finish
}

/** 「走了」下面的小字：有结果时按算法说；还没结果时按本机有没有气压计说将来怎么算。 */
private fun heightCaption(quality: RideQuality?, hasBarometer: Boolean): Int = when (quality) {
    RideQuality.FUSED -> R.string.elevator_height_fused
    RideQuality.ACCEL_ONLY -> R.string.elevator_height_accel_only
    RideQuality.MISMATCH -> R.string.elevator_height_mismatch
    null -> if (hasBarometer) R.string.elevator_height_fused else R.string.elevator_height_accel_only
}

// ── 预览 ──

private val previewResult = RideResult(
    direction = RideDirection.UP,
    maxSpeed = 1.75,
    startAccel = 0.82,
    brakeAccel = 0.78,
    height = 30.3,
    heightAccel = 29.1,
    durationSeconds = 19.3,
    quality = RideQuality.FUSED,
)

@Composable
private fun ElevatorPreviewFrame(state: ElevatorUiState, withCurve: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        val buffer = remember {
            TimeSeriesBuffer(TRACE_CAPACITY, lineCount = 2).also { b ->
                if (withCurve) b.setTrace(previewTrace())
            }
        }
        ElevatorScreen(
            state = state,
            trace = buffer,
            chartWindowMillis = 22_000L,
            onBack = {},
            onPrimary = {},
            onRetry = {},
            onStepFloor = {},
            onRawData = {},
        )
    }
}

/** 一段上行的梯形曲线：加速 0.8 m/s²，匀速 1.75 m/s，减速 0.8 m/s²。 */
private fun previewTrace(): ElevatorTrace {
    val n = 220
    val times = LongArray(n) { it * 100L }
    val accel = FloatArray(n)
    val speed = FloatArray(n)
    for (i in 0 until n) {
        val t = i * 0.1f
        accel[i] = when {
            t < 1f -> 0f
            t < 3.19f -> 0.8f
            t < 18.1f -> 0f
            t < 20.3f -> -0.8f
            else -> 0f
        }
        speed[i] = when {
            t < 1f -> 0f
            t < 3.19f -> 0.8f * (t - 1f)
            t < 18.1f -> 1.75f
            t < 20.3f -> 1.75f - 0.8f * (t - 18.1f)
            else -> 0f
        }.coerceAtLeast(0f)
    }
    return ElevatorTrace(times, speed, accel)
}

@Preview(name = "出结果", widthDp = 390, heightDp = 1300)
@Composable
private fun ElevatorResultPreview() = ElevatorPreviewFrame(
    ElevatorUiState(ride = ElevatorSnapshot(phase = ElevatorPhase.RESULT, direction = RideDirection.UP, result = previewResult)),
    withCurve = true,
)

@Preview(name = "运行中", widthDp = 390, heightDp = 1300)
@Composable
private fun ElevatorMovingPreview() = ElevatorPreviewFrame(
    ElevatorUiState(
        ride = ElevatorSnapshot(phase = ElevatorPhase.MOVING, direction = RideDirection.DOWN, liveSpeed = -1.62, liveHeight = -12.4),
    ),
    withCurve = true,
)

@Preview(name = "待机 · 等待读数", widthDp = 390, heightDp = 1300)
@Composable
private fun ElevatorIdlePreview() = ElevatorPreviewFrame(ElevatorUiState(hasBarometer = false))

@Preview(name = "没有加速度计", widthDp = 390, heightDp = 844)
@Composable
private fun ElevatorNoSensorPreview() = ElevatorPreviewFrame(ElevatorUiState(available = false))

@Preview(name = "读不到数", widthDp = 390, heightDp = 1300)
@Composable
private fun ElevatorFailurePreview() = ElevatorPreviewFrame(ElevatorUiState(ride = ElevatorSnapshot(failed = true)))

@Preview(name = "对不上 · 手动结束 · 360 dp 大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun ElevatorMismatchPreview() = ElevatorPreviewFrame(
    ElevatorUiState(
        ride = ElevatorSnapshot(
            phase = ElevatorPhase.RESULT,
            direction = RideDirection.DOWN,
            result = previewResult.copy(
                direction = RideDirection.DOWN,
                height = -21.7,
                quality = RideQuality.MISMATCH,
                ending = RideEnding.MANUAL,
            ),
            floorTenths = 28,
        ),
    ),
    withCurve = true,
)
