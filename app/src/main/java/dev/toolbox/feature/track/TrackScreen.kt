package dev.toolbox.feature.track

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.export.Exports
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageSettled
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.floor

/** 轨迹测量入口。签名固定，导航图直接调用。 */
@Composable
fun TrackRoute(nav: AppNavigator) {
    val vm = appViewModel { TrackViewModel(it.sources.location) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    val settled by rememberPageSettled()
    LaunchedEffect(gate.state.isReady, settled) { vm.setActive(gate.state.isReady && settled) }
    // 退到后台、锁屏：停下记录（没有后台服务，卫星定位这时也由数据源关掉）。
    // 配置变化（深色模式、字号、分屏、折叠屏开合）重建 Activity 时也先走 ON_STOP，这时 app 还在前台、定位也没关，不停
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
    // 导出：写好的 GPX 直接交给系统分享面板（发给别的应用，或用面板里的「保存到文件」之类的目标存下来）
    val context = LocalContext.current
    val chooserTitle = stringResource(R.string.track_export_chooser)
    LaunchedEffect(vm, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.exports.collect { file ->
                try {
                    val share = Exports.shareIntent(context, file, TrackGpx.MIME_TYPE)
                    context.startActivity(Intent.createChooser(share, chooserTitle))
                } catch (_: ActivityNotFoundException) {
                    vm.onShareFailed()
                } catch (_: IllegalArgumentException) {
                    // FileProvider 不认这个位置
                    vm.onShareFailed()
                }
            }
        }
    }
    val toolName = stringResource(R.string.tool_track)
    val creator = stringResource(R.string.app_name)
    TrackScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggleRecording = vm::toggleRecording,
        onUndo = vm::undo,
        onToggleClosed = vm::toggleClosed,
        onClear = vm::clear,
        onExport = {
            val appContext = context.applicationContext
            val name = "$toolName ${GPX_NAME_TIME.format(Instant.now().atZone(ZoneId.systemDefault()))}"
            vm.export(newFile = { Exports.newFile(appContext, it) }, trackName = name, creator = creator)
        },
    )
}

/** GPX 里轨迹名的时间部分：「轨迹测量 2026-12-03 23:05」。 */
private val GPX_NAME_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

/** 轨迹测量页面（无状态，返回键的二次确认除外）。 */
@Composable
internal fun TrackScreen(
    state: TrackUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggleRecording: () -> Unit,
    onUndo: () -> Unit,
    onToggleClosed: () -> Unit,
    onClear: () -> Unit,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 有轨迹时第一次返回只提示（轨迹不自动保存，要留下先导出），3 秒内再按一次才离开
    var exitArmed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(exitArmed) {
        if (exitArmed) {
            delay(EXIT_CONFIRM_MILLIS)
            exitArmed = false
        }
    }
    val guardedBack: () -> Unit = {
        if (state.hasPoints && !exitArmed) {
            exitArmed = true
        } else {
            onBack()
        }
    }
    BackHandler(enabled = state.hasPoints && !exitArmed && !showInfo) { exitArmed = true }

    val category = Category.POSITION.color
    val missing = stringResource(R.string.value_missing)
    ToolScaffold(
        title = stringResource(R.string.tool_track),
        onBack = guardedBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.track_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(
                            when {
                                state.recording -> R.string.track_stop
                                state.recordState == RecordState.STOPPED -> R.string.track_resume
                                else -> R.string.track_start
                            },
                        ),
                        onClick = onToggleRecording,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.recording,
                        recordDot = true,
                        enabled = state.recording || permission.isReady,
                    )
                },
                secondary = {
                    SecondaryActionButton(text = stringResource(R.string.track_undo), onClick = onUndo, enabled = state.hasPoints)
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.track_info_title),
                closeContentDescription = stringResource(R.string.track_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.track_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.track_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.track_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.track_info_failure)),
                ),
            )
        },
    ) {
        // 已经记下的轨迹在权限收回、定位关掉以后照样显示；还没有点时才用权限提示占住主读数区
        // 权限提示和轨迹面板之间换：新的盖在旧的上面淡入，高度平滑过渡；只按种类换，新记下的点不触发。
        // 带着当时的权限状态，退场的那一份照旧画退场前的样子
        val prompt = !state.hasPoints && !permission.isReady
        PanelSwap(target = prompt to permission, key = { it.first }) { (shownPrompt, shownPermission) ->
            if (shownPrompt) {
                PermissionPrompt(
                    state = shownPermission,
                    rationale = stringResource(R.string.track_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
            } else {
                TrackPanel(state)
            }
        }
        val shape = state.shape
        val areaCaption = when {
            shape.areaSquareMeters != null -> stringResource(R.string.track_area_mu, TrackFormat.mu(shape.areaSquareMeters))
            shape.gapToStartMeters != null -> stringResource(R.string.track_gap, TrackFormat.meters(shape.gapToStartMeters))
            else -> null
        }
        // 退出提醒、导出失败的提示条跟在三格读数下面展开 / 收起，连同间距一起长出来，下面的内容平滑让位；
        // 收起时照旧显示最后那句话
        val problem = exportProblem(state.export)
        val lastProblem = remember { arrayOfNulls<Int>(1) }
        if (problem != null) lastProblem[0] = problem
        Column {
            ReadingCardRow {
                ReadingCard(stringResource(R.string.track_distance), TrackFormat.distance(state.distanceMeters), dark = true, size = ReadingCardSize.Small)
                ReadingCard(stringResource(R.string.track_area), TrackFormat.area(shape.areaSquareMeters), size = ReadingCardSize.Small, caption = areaCaption)
                ReadingCard(
                    stringResource(R.string.track_points),
                    if (state.hasPoints || state.recordState != RecordState.IDLE) state.pointCount.toString() else missing,
                    size = ReadingCardSize.Small,
                )
            }
            ExpandingBelow(visible = exitArmed) {
                NoteBar(text = stringResource(R.string.track_exit_warning), tone = NoteTone.Caution)
            }
            ExpandingBelow(visible = problem != null) {
                lastProblem[0]?.let { NoteBar(text = stringResource(it), tone = NoteTone.Caution) }
            }
        }
        TrackActions(state, onToggleClosed, onClear, onExport)
        NoteBar(
            text = stringResource(R.string.track_reference, TrackFormat.meters(TrackShape.CLOSE_RADIUS_M)),
            label = stringResource(R.string.ui_note_reference),
        )
    }
}

private const val EXIT_CONFIRM_MILLIS = 3_000L

/** 插在上一块下面、连同上面的间距一起展开 / 收起的一块（页面内容列按固定间距排，单独插进去间距会跳一下）。 */
@Composable
private fun ExpandingBelow(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = ToolboxTheme.motion.expandEnter(),
        exit = ToolboxTheme.motion.collapseExit(),
    ) {
        Box(Modifier.padding(top = ToolboxDimens.SectionGapCompact)) { content() }
    }
}

private fun exportProblem(status: ExportStatus): Int? = when (status) {
    ExportStatus.WRITE_FAILED -> R.string.track_export_write_failed
    ExportStatus.SHARE_FAILED -> R.string.track_export_share_failed
    ExportStatus.IDLE, ExportStatus.WRITING -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackPanel(state: TrackUiState) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val viewport = TrackViewport.fit(state.shape.local)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(statusText(state)))
        TrackMap(state.shape, viewport)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val style = typography.numericLabel
            NumericText(stringResource(R.string.track_grid, TrackFormat.gridStep(viewport.gridStep)), style = style, color = colors.ink)
            NumericText(stringResource(R.string.track_elapsed, TrackFormat.elapsed(state.elapsedMillis)), style = style, color = colors.ink)
            NumericText(
                state.fixAccuracyMeters?.let { stringResource(R.string.track_accuracy, TrackFormat.meters(it.toDouble())) }
                    ?: stringResource(R.string.track_accuracy_none),
                style = style,
                color = colors.ink,
            )
        }
    }
}

private fun statusText(state: TrackUiState): Int = when (state.recordState) {
    RecordState.RECORDING -> when {
        !state.hasFix -> R.string.track_status_recording_no_fix
        state.lastDecision == FixDecision.POOR_ACCURACY -> R.string.track_status_recording_poor
        state.lastDecision == FixDecision.JUMP -> R.string.track_status_recording_jump
        !state.hasPoints -> R.string.track_status_recording_first
        state.shape.autoClosed -> R.string.track_status_recording_closed
        else -> R.string.track_status_recording
    }
    RecordState.STOPPED -> when {
        state.autoStopped -> R.string.track_status_auto_stopped
        state.shape.closed -> R.string.track_status_closed
        else -> R.string.track_status_stopped
    }
    RecordState.IDLE -> when {
        !state.locating -> R.string.track_status_location_off
        state.hasFix -> R.string.track_status_ready
        else -> R.string.track_status_waiting_fix
    }
}

/**
 * 轨迹图：没有地图，只有对齐起点的比例尺网格。闭合时填充围起来的区域，手动闭合的那一段画成虚线；
 * 起点是实心圆，最后一个点是白色空心圆。
 */
@Composable
private fun TrackMap(shape: TrackShape, viewport: TrackViewport) {
    val colors = ToolboxTheme.colors
    val gridLabel = TrackFormat.gridStep(viewport.gridStep)
    val description = if (shape.local.isEmpty()) {
        stringResource(R.string.track_map_empty_description, gridLabel)
    } else {
        stringResource(R.string.track_map_description, shape.local.size, gridLabel)
    }
    // 每来一个点都要重描轨迹：两条 Path 建一次反复用（用前 rewind），画出来一样
    val linePath = remember { Path() }
    val fillPath = remember { Path() }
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

        val pts = shape.local
        if (pts.isEmpty()) return@Canvas
        val path = linePath.apply { rewind() }
        pts.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p.east), y(p.north)) else path.lineTo(x(p.east), y(p.north)) }
        if (shape.closed) {
            val fill = fillPath.apply {
                rewind()
                addPath(path)
                close()
            }
            drawPath(fill, colors.ink.copy(alpha = 0.14f))
            if (!shape.autoClosed) {
                val last = pts.last()
                val first = pts.first()
                drawLine(
                    colors.ink,
                    Offset(x(last.east), y(last.north)),
                    Offset(x(first.east), y(first.north)),
                    strokeWidth = 3f * s,
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f * s, 8f * s)),
                )
            }
        }
        drawPath(path, colors.ink, style = Stroke(width = 4f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val start = pts.first()
        drawCircle(colors.ink, 7f * s, Offset(x(start.east), y(start.north)))
        if (pts.size > 1) {
            val head = Offset(x(pts.last().east), y(pts.last().north))
            drawCircle(colors.card, 10f * s, head)
            drawCircle(colors.ink, 10f * s, head, style = Stroke(width = 4f * s))
        }
    }
}

@Composable
private fun TrackActions(state: TrackUiState, onToggleClosed: () -> Unit, onClear: () -> Unit, onExport: () -> Unit) {
    // 白卡片上用页面底色做胶囊底，不然看不出按钮
    val pill = ToolboxTheme.colors.background
    ControlCard(title = stringResource(R.string.track_actions)) {
        PillRow {
            SmallPillButton(
                stringResource(if (state.closedManually) R.string.track_unclose else R.string.track_close),
                onToggleClosed,
                enabled = state.pointCount >= 3,
                containerColor = pill,
            )
            SmallPillButton(
                stringResource(if (state.clearArmed) R.string.track_clear_confirm else R.string.track_clear),
                onClear,
                enabled = state.hasPoints,
                containerColor = pill,
            )
            SmallPillButton(
                stringResource(if (state.export == ExportStatus.WRITING) R.string.track_exporting else R.string.track_export),
                onExport,
                // 一个点都没有时没东西可导出；记录中也可以导出当时已有的点
                enabled = state.canExport,
                containerColor = pill,
            )
        }
    }
}

/**
 * 主读数区换一种内容（权限提示、说明、读数区）：新的盖在旧的上面淡入，高度平滑过渡（[swapOver]）。
 * 只在 [key] 变了时过渡，读数变化不触发；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 */
@Composable
private fun <S> PanelSwap(target: S, key: (S) -> Any?, content: @Composable (S) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        transitionSpec = { motion.swapOver() },
        contentKey = key,
        label = "track-panel",
    ) { shown ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(if (leaving) Modifier.clearAndSetSemantics { } else Modifier) { content(shown) }
    }
}

/**
 * 同一个位置换两块底色相同的内容（权限提示和读数区都是分类色底）：新的盖在旧的上面淡入，旧的等新的完全不透明再拿掉，
 * 尺寸用 layoutChange 过渡、过渡中按当前尺寸裁切。[ToolboxMotion.contentSwap] 是先淡出再淡入，同色的大色块中间会闪一下页面底色。
 * 「减少动态效果」时和 contentSwap 一样瞬间换。私有规格，建议收进 Motion.kt。
 */
private fun ToolboxMotion.swapOver(): ContentTransform =
    if (reduced) {
        contentSwap()
    } else {
        ContentTransform(
            targetContentEnter = fadeIn(tween(ToolboxDurations.ContentFadeIn, easing = ToolboxEasing.EaseOut)),
            initialContentExit = fadeOut(snap(ToolboxDurations.ContentFadeIn)),
            sizeTransform = SizeTransform(clip = true) { _, _ -> layoutChange(IntSize.VisibilityThreshold) },
        )
    }

// ── 预览 ──

/** 预览用：在北京附近走一圈（东、北方向的米数换成经纬度，近似即可）。 */
private fun previewSession(closedLoop: Boolean, recording: Boolean): TrackSession {
    val lat0 = 39.9042
    val lon0 = 116.4074
    val metersPerDegLat = 111_000.0
    val metersPerDegLon = 85_300.0
    val loop = listOf(0.0 to 0.0, 5.0 to 40.0, 35.0 to 62.0, 80.0 to 55.0, 95.0 to 20.0, 70.0 to -8.0, 30.0 to -10.0, 3.0 to 2.0)
    val walk = if (closedLoop) loop else loop.take(6)
    var session = TrackSession().start(0)
    walk.forEachIndexed { i, (e, n) ->
        val p = TrackPoint(GeoPoint(lat0 + n / metersPerDegLat, lon0 + e / metersPerDegLon), 4f, 10_000L * (i + 1))
        session = session.onFix(p)
    }
    return if (recording) session else session.stop(walk.size * 10_000L + 5_000)
}

private fun previewState(session: TrackSession, now: Long = 95_000L): TrackUiState {
    val last = session.points.lastOrNull()
    return TrackModel.uiState(session, last?.copy(timeMillis = now), locating = true, now = now)
}

private val granted = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

@Composable
private fun TrackPreviewFrame(state: TrackUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        TrackScreen(state, permission, {}, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "记录中", widthDp = 390, heightDp = 1100)
@Composable
private fun TrackRecordingPreview() = TrackPreviewFrame(previewState(previewSession(closedLoop = false, recording = true)))

@Preview(name = "已闭合", widthDp = 390, heightDp = 1100)
@Composable
private fun TrackClosedPreview() = TrackPreviewFrame(previewState(previewSession(closedLoop = true, recording = false)))

@Preview(name = "手动闭合 · 360 dp 大字", widthDp = 360, heightDp = 1300, fontScale = 1.5f)
@Composable
private fun TrackManualClosePreview() =
    TrackPreviewFrame(previewState(previewSession(closedLoop = false, recording = false).toggleClosed()))

@Preview(name = "等待定位", widthDp = 390, heightDp = 900)
@Composable
private fun TrackWaitingPreview() = TrackPreviewFrame(TrackUiState(locating = true))

@Preview(name = "未授权", widthDp = 390, heightDp = 900)
@Composable
private fun TrackNoPermissionPreview() = TrackPreviewFrame(
    TrackUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)
