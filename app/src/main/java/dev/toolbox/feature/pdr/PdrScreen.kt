package dev.toolbox.feature.pdr

import android.hardware.Sensor
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.feature.altitude.BaroMath
import dev.toolbox.feature.steps.PreferencesStrideStore
import dev.toolbox.feature.steps.StepTracker
import dev.toolbox.feature.track.LocalPoint
import dev.toolbox.feature.track.TrackFormat
import dev.toolbox.feature.track.TrackViewport
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageSettled
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.floor

/** 室内步行轨迹入口。签名固定，导航图直接调用。 */
@Composable
fun PdrRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel { c ->
        // 步伐检测、游戏旋转向量没有对应的 DataSourceId：按清单里的类型找默认实例
        fun byType(type: Int) = c.hardware.sensors.firstOrNull { it.type == type && it.isDefault }?.key?.let { c.sources.sensor(it) }
        PdrViewModel(
            detector = byType(Sensor.TYPE_STEP_DETECTOR)?.let(::PdrInput),
            gyroHeading = byType(Sensor.TYPE_GAME_ROTATION_VECTOR)?.let(::PdrInput),
            compassHeading = c.sources.sensor(DataSourceId.ROTATION_VECTOR)?.let(::PdrInput),
            pressure = c.sources.sensor(DataSourceId.PRESSURE)?.let(::PdrInput),
            strideStore = PreferencesStrideStore(appContext),
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.ACTIVITY_RECOGNITION)
    val settled by rememberPageSettled()
    LaunchedEffect(gate.state.isReady, settled) { vm.setActive(gate.state.isReady && settled) }
    // 退到后台、锁屏：传感器由数据源关掉，记录同时停下，回来由用户点「继续」。
    // 配置变化（深色模式、字号、分屏、折叠屏开合）重建 Activity 时也先走 ON_STOP，这时 app 还在前台，不停
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = LocalActivity.current
    DisposableEffect(lifecycleOwner, vm, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) vm.onBackground()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // 记录中保持亮屏：一锁屏记录就停了
    KeepScreenOn(state.recording)
    PdrScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = vm::toggle,
        onClear = vm::clear,
        onRetry = vm::retry,
        onSelectMode = vm::selectMode,
        onStride = vm::changeStride,
    )
}

/**
 * 室内步行轨迹页面（无状态，返回键的二次确认除外）。
 *
 * @param onStride 步长加减（厘米）。
 */
@Composable
internal fun PdrScreen(
    state: PdrUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onClear: () -> Unit,
    onRetry: () -> Unit,
    onSelectMode: (HeadingMode) -> Unit,
    onStride: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 有轨迹时第一次返回只提示（轨迹不保存），3 秒内再按一次才离开
    var exitArmed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(exitArmed) {
        if (exitArmed) {
            delay(EXIT_CONFIRM_MILLIS)
            exitArmed = false
        }
    }
    val guardedBack: () -> Unit = {
        if (state.hasTrack && !exitArmed) {
            exitArmed = true
        } else {
            onBack()
        }
    }
    BackHandler(enabled = state.hasTrack && !exitArmed && !showInfo) { exitArmed = true }

    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    ToolScaffold(
        title = stringResource(R.string.tool_indoor_track),
        onBack = guardedBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.pdr_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.available) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(
                                when (state.recordState) {
                                    PdrState.RECORDING -> R.string.pdr_stop
                                    PdrState.STOPPED -> R.string.pdr_resume
                                    PdrState.IDLE -> R.string.pdr_start
                                },
                            ),
                            onClick = onToggle,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.recording,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = state.canToggle(permission.isReady),
                            textKey = state.recordState,
                        )
                    },
                    secondary = {
                        SecondaryActionButton(
                            text = stringResource(if (state.clearArmed) R.string.pdr_clear_confirm else R.string.pdr_clear),
                            onClick = onClear,
                            enabled = state.hasTrack,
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
                title = stringResource(R.string.pdr_info_title),
                closeContentDescription = stringResource(R.string.pdr_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.pdr_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.pdr_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.pdr_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.pdr_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.pdr_status_unsupported))
                Text(
                    stringResource(if (state.hasDetector) R.string.pdr_unsupported_no_heading else R.string.pdr_unsupported_no_detector),
                    style = typography.bodyStrong,
                    color = colors.ink,
                )
            }
            NoteBar(text = stringResource(R.string.pdr_reference), label = stringResource(R.string.ui_note_reference))
            return@ToolScaffold
        }

        // 权限提示 / 出错 / 轨迹之间换：只按种类换，新走的步子不触发。已经走过的轨迹在权限收回以后照样显示。
        // 带着当时的权限状态和读数，退场的那一份照旧画退场前的样子
        val panel = when {
            !permission.isReady && !state.hasTrack -> PdrPanelKind.PROMPT
            state.failure && !state.recording -> PdrPanelKind.FAILURE
            else -> PdrPanelKind.TRACK
        }
        PanelSwap(target = PdrPanelTarget(panel, permission, state), key = { it.kind }) { shown ->
            when (shown.kind) {
                PdrPanelKind.PROMPT -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.pdr_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                PdrPanelKind.FAILURE -> InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    Text(
                        stringResource(R.string.pdr_failure),
                        style = typography.cardTitle,
                        color = colors.ink,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    PrimaryActionButton(text = stringResource(R.string.pdr_retry), onClick = onRetry, modifier = Modifier.fillMaxWidth())
                }
                PdrPanelKind.TRACK -> TrackPanel(shown.state)
            }
        }

        // 退出提醒跟在三格读数下面展开 / 收起，连同间距一起长出来，下面的内容平滑让位
        Column {
            ReadingCardRow {
                ReadingCard(
                    label = stringResource(R.string.pdr_distance),
                    value = TrackFormat.distance(state.distanceMeters),
                    dark = true,
                    size = ReadingCardSize.Small,
                    caption = state.fromStartMeters?.let { stringResource(R.string.pdr_from_start, TrackFormat.meters(it)) },
                )
                ReadingCard(
                    label = stringResource(R.string.pdr_steps),
                    value = if (state.recordState == PdrState.IDLE) missing else state.steps.toString(),
                    size = ReadingCardSize.Small,
                )
                ReadingCard(
                    label = stringResource(R.string.pdr_floors),
                    value = state.floors?.let { stringResource(R.string.pdr_floors_value, BaroMath.formatFloors(it)) } ?: missing,
                    size = ReadingCardSize.Small,
                    caption = stringResource(if (state.hasBarometer) R.string.pdr_floors_caption else R.string.pdr_floors_no_barometer),
                )
            }
            ExpandingBelow(visible = exitArmed, gap = ToolboxDimens.SectionGapCompact) {
                NoteBar(text = stringResource(R.string.pdr_exit_warning), tone = NoteTone.Caution)
            }
        }

        ControlCard(title = stringResource(R.string.pdr_heading_title)) {
            val modes = HeadingMode.entries
            OptionGroup(
                labels = listOf(stringResource(R.string.pdr_heading_gyro), stringResource(R.string.pdr_heading_compass)),
                selectedIndex = state.mode.ordinal,
                onSelect = { onSelectMode(modes[it]) },
                disabledIndices = state.disabledModes.mapTo(mutableSetOf()) { it.ordinal },
            )
            Text(
                text = stringResource(
                    when (state.mode) {
                        HeadingMode.GYRO -> R.string.pdr_heading_gyro_note
                        HeadingMode.COMPASS -> R.string.pdr_heading_compass_note
                    },
                ),
                style = typography.note,
                color = colors.inkSecondary,
            )
            if (state.recordState != PdrState.IDLE) {
                Text(stringResource(R.string.pdr_heading_locked), style = typography.note, color = colors.inkSecondary)
            }
        }

        ControlCard(title = stringResource(R.string.pdr_stride_title)) {
            StepperRow(
                value = StepTracker.formatStride(state.strideCm),
                caption = stringResource(R.string.pdr_stride_caption),
                onDecrement = { onStride(-1) },
                onIncrement = { onStride(1) },
                canDecrement = state.canDecreaseStride,
                canIncrement = state.canIncreaseStride,
                decrementContentDescription = stringResource(R.string.pdr_stride_decrease),
                incrementContentDescription = stringResource(R.string.pdr_stride_increase),
            )
        }

        NoteBar(text = stringResource(R.string.pdr_usage), label = stringResource(R.string.ui_note_usage))
        NoteBar(text = stringResource(R.string.pdr_limit), label = stringResource(R.string.ui_note_limit))
    }
}

private const val EXIT_CONFIRM_MILLIS = 3_000L

/** 主读数区放什么。 */
private enum class PdrPanelKind { PROMPT, FAILURE, TRACK }

/** 主读数区换内容时带上画这一份要用的数据，退场的那份照旧画旧的。 */
private data class PdrPanelTarget(val kind: PdrPanelKind, val permission: PermissionUiState, val state: PdrUiState)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackPanel(state: PdrUiState) {
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val points = state.points
    val viewport = remember(points) { TrackViewport.fit(points.map { LocalPoint(it.east, it.north) }) }
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(statusText(state)))
        PdrMap(points, state.steps, state.currentFloor, viewport)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val style = typography.numericLabel
            NumericText(stringResource(R.string.pdr_grid, TrackFormat.gridStep(viewport.gridStep)), style = style, color = colors.ink)
            NumericText(stringResource(R.string.pdr_elapsed, TrackFormat.elapsed(state.elapsedMillis)), style = style, color = colors.ink)
            NumericText(
                stringResource(
                    when (state.mode) {
                        HeadingMode.GYRO -> R.string.pdr_up_start
                        HeadingMode.COMPASS -> R.string.pdr_up_north
                    },
                ),
                style = style,
                color = colors.ink,
            )
        }
    }
}

private fun statusText(state: PdrUiState): Int = when (state.recordState) {
    PdrState.RECORDING -> if (state.hasTrack) R.string.pdr_status_recording else R.string.pdr_status_waiting
    PdrState.STOPPED -> when {
        state.limitReached -> R.string.pdr_status_limit
        state.autoStopped -> R.string.pdr_status_auto_stopped
        else -> R.string.pdr_status_stopped
    }
    PdrState.IDLE -> R.string.pdr_status_idle
}

/**
 * 轨迹图：没有地图，只有对齐起点的比例尺网格。走在别的楼层的线段画淡一些，当前楼层的画实；
 * 起点是实心圆，当前位置是白色空心圆。
 */
@Composable
private fun PdrMap(points: List<PdrPoint>, steps: Int, currentFloor: Int, viewport: TrackViewport) {
    val colors = ToolboxTheme.colors
    val gridLabel = TrackFormat.gridStep(viewport.gridStep)
    val description = if (points.size < 2) {
        stringResource(R.string.pdr_map_empty_description, gridLabel)
    } else {
        stringResource(R.string.pdr_map_description, steps, gridLabel)
    }
    // 每走一步都要重描轨迹：两条 Path 建一次反复用（用前 rewind），画出来一样
    val currentPath = remember { Path() }
    val otherPath = remember { Path() }
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio((TrackViewport.WIDTH / TrackViewport.HEIGHT).toFloat())
            .clipToBounds()
            .clearAndSetSemantics { contentDescription = description },
    ) {
        val s = (size.width / TrackViewport.WIDTH).toFloat()
        val pxPerMeter = s / viewport.metersPerUnit
        val cx = size.width / 2
        val cy = size.height / 2
        fun x(east: Double) = (cx + (east - viewport.centerEast) * pxPerMeter).toFloat()
        fun y(north: Double) = (cy - (north - viewport.centerNorth) * pxPerMeter).toFloat()

        // 网格：对齐起点（原点）的整数倍
        val halfE = cx / pxPerMeter
        val halfN = cy / pxPerMeter
        val step = viewport.gridStep
        val grid = colors.guide
        val gridWidth = 1.5f * s
        for (k in floor((viewport.centerEast - halfE) / step).toInt()..ceil((viewport.centerEast + halfE) / step).toInt()) {
            val gx = x(k * step)
            drawLine(grid, Offset(gx, 0f), Offset(gx, size.height), gridWidth)
        }
        for (k in floor((viewport.centerNorth - halfN) / step).toInt()..ceil((viewport.centerNorth + halfN) / step).toInt()) {
            val gy = y(k * step)
            drawLine(grid, Offset(0f, gy), Offset(size.width, gy), gridWidth)
        }

        if (points.isEmpty()) return@Canvas
        // 每段按终点所在的楼层分进两条 Path；同一条 Path 上不相连的段从上一段的终点重新落笔
        val current = currentPath.apply { rewind() }
        val other = otherPath.apply { rewind() }
        var currentEnd = -1
        var otherEnd = -1
        for (i in 1 until points.size) {
            val onCurrent = points[i].floor == currentFloor
            val path = if (onCurrent) current else other
            val end = if (onCurrent) currentEnd else otherEnd
            if (end != i - 1) path.moveTo(x(points[i - 1].east), y(points[i - 1].north))
            path.lineTo(x(points[i].east), y(points[i].north))
            if (onCurrent) currentEnd = i else otherEnd = i
        }
        val stroke = Stroke(width = 4f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(other, colors.ink.copy(alpha = 0.3f), style = stroke)
        drawPath(current, colors.ink, style = stroke)
        val start = points.first()
        drawCircle(colors.ink, 7f * s, Offset(x(start.east), y(start.north)))
        if (points.size > 1) {
            val head = Offset(x(points.last().east), y(points.last().north))
            drawCircle(colors.card, 10f * s, head)
            drawCircle(colors.ink, 10f * s, head, style = Stroke(width = 4f * s))
        }
    }
}

// ── 预览 ──

/** 预览用：在一层走一圈，上一层再走一小段。 */
private fun previewSession(recording: Boolean): PdrSession {
    var session = PdrSession(mode = HeadingMode.COMPASS).start(0)
    val legs = listOf(0f to 20, 90f to 14, 180f to 8, 270f to 6, 0f to 4)
    var t = 1_000_000_000L
    legs.forEachIndexed { leg, (heading, n) ->
        repeat(n) {
            session = session.onStep(t, heading, 0.7, if (leg >= 3) 1 else 0)
            t += 550_000_000L
        }
    }
    return if (recording) session else session.stop(t)
}

private fun previewState(session: PdrSession, floors: Int? = 1, hasBarometer: Boolean = true): PdrUiState =
    PdrModel.uiState(session, floors, nowNanos = 151_000_000_000L, strideCm = 70, hasBarometer = hasBarometer)

private val granted = PermissionUiState(AppPermission.ACTIVITY_RECOGNITION, PermissionStatus.Granted)

@Composable
private fun PdrPreviewFrame(state: PdrUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        PdrScreen(state, permission, {}, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "记录中", widthDp = 390, heightDp = 1300)
@Composable
private fun PdrRecordingPreview() = PdrPreviewFrame(previewState(previewSession(recording = true)))

@Preview(name = "已停止 · 没有气压计", widthDp = 390, heightDp = 1300)
@Composable
private fun PdrStoppedPreview() =
    PdrPreviewFrame(previewState(previewSession(recording = false), floors = null, hasBarometer = false))

@Preview(name = "待机 · 360 dp 大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun PdrIdlePreview() = PdrPreviewFrame(PdrUiState())

@Preview(name = "需要身体活动权限", widthDp = 390, heightDp = 1100)
@Composable
private fun PdrPermissionPreview() = PdrPreviewFrame(
    PdrUiState(),
    PermissionUiState(AppPermission.ACTIVITY_RECOGNITION, PermissionStatus.NotRequested),
)

@Preview(name = "打不开", widthDp = 390, heightDp = 1100)
@Composable
private fun PdrFailurePreview() = PdrPreviewFrame(PdrUiState(failure = true))

@Preview(name = "本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun PdrUnsupportedPreview() = PdrPreviewFrame(PdrUiState(hasDetector = false))
