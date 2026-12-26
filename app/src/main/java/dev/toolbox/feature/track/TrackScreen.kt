package dev.toolbox.feature.track

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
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
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.drawPositionMark
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageSettled
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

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
                    SecondaryActionButton(
                        text = stringResource(if (state.export == ExportStatus.WRITING) R.string.track_exporting else R.string.track_export),
                        onClick = onExport,
                        // 一个点都没有时没东西可导出；记录中也可以导出当时已有的点
                        enabled = state.canExport,
                    )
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
                    InfoSheetRow(
                        stringResource(R.string.ui_note_usage),
                        stringResource(R.string.track_info_usage, TrackFormat.meters(TrackShape.CLOSE_RADIUS_M)),
                    ),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.track_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.track_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.track_info_failure)),
                ),
            )
        },
    ) {
        val area = rememberAreaLabel(state.shape)
        // 已经记下的轨迹在权限收回、定位关掉以后照样显示；还没有点时才用权限提示占住主读数区
        // 权限提示和轨迹面板之间换：新的盖在旧的上面淡入，高度平滑过渡；只按种类换，新记下的点不触发。
        // 带着当时的权限状态，退场的那一份照旧画退场前的样子
        val prompt = !state.hasPoints && !permission.isReady
        // 退出提醒、导出失败的提示条、轨迹操作都跟在面板下面展开 / 收起，连同间距一起长出来，下面的内容平滑让位
        val problem = exportProblem(state.export)
        val lastProblem = rememberLastNonNull(problem)
        Column {
            PanelSwap(target = prompt to permission, key = { it.first }) { (shownPrompt, shownPermission) ->
                if (shownPrompt) {
                    PermissionPrompt(
                        state = shownPermission,
                        rationale = stringResource(R.string.track_rationale),
                        onAction = onPermissionAction,
                        containerColor = category.container,
                    )
                } else {
                    TrackPanel(state, area)
                }
            }
            ExpandingBelow(visible = exitArmed, gap = ToolboxDimens.SectionGapCompact) {
                NoteBar(text = stringResource(R.string.track_exit_warning), tone = NoteTone.Caution)
            }
            ExpandingBelow(visible = problem != null, gap = ToolboxDimens.SectionGapCompact) {
                lastProblem?.let { NoteBar(text = stringResource(it), tone = NoteTone.Caution) }
            }
            // 还没有点时没有可做的操作
            ExpandingBelow(visible = state.hasPoints, gap = ToolboxDimens.SectionGapCompact) {
                TrackActions(state, onUndo, onToggleClosed, onClear)
            }
        }
        TrackReadings(state, areaOnMap = area != null)
    }
}

/** 面积、用时、精度、离起点。面积已经写在图形里（[areaOnMap]）时，拼块里换成亩，不重复同一个数。 */
@Composable
private fun TrackReadings(state: TrackUiState, areaOnMap: Boolean) {
    val shape = state.shape
    val meter = stringResource(R.string.track_unit_m)
    ReadingCardRow {
        val area = TrackFormat.areaReading(shape.areaSquareMeters)
        ReadingTile(
            label = stringResource(R.string.track_area),
            value = if (areaOnMap) shape.areaSquareMeters?.let(TrackFormat::mu) else area?.value,
            unit = if (areaOnMap) stringResource(R.string.track_unit_mu) else area?.unit,
        )
        ReadingTile(
            label = stringResource(R.string.track_elapsed),
            value = TrackFormat.elapsed(state.elapsedMillis),
            unit = null,
        )
    }
    ReadingCardRow {
        // 定位精度差于记点门槛时不记点：看这一格就知道为什么距离不涨
        ReadingTile(
            label = stringResource(R.string.track_accuracy),
            value = state.fixAccuracyMeters?.let { stringResource(R.string.track_accuracy_value, TrackFormat.meters(it.toDouble())) },
            unit = meter,
        )
        ReadingTile(
            label = stringResource(R.string.track_gap),
            value = shape.gapToStartMeters?.let(TrackFormat::meters),
            unit = meter,
        )
    }
}

private const val EXIT_CONFIRM_MILLIS = 3_000L

private fun exportProblem(status: ExportStatus): Int? = when (status) {
    ExportStatus.WRITE_FAILED -> R.string.track_export_write_failed
    ExportStatus.SHARE_FAILED -> R.string.track_export_share_failed
    ExportStatus.IDLE, ExportStatus.WRITING -> null
}

/** 主读数区：走过的距离，下面是轨迹图，贴着左右和底边。 */
@Composable
private fun TrackPanel(state: TrackUiState, area: AreaLabel?) {
    val padding = ToolboxDimens.PanelPadding
    // 还没走就是 0，不空着
    val distance = TrackFormat.distanceReading(state.distanceMeters ?: 0.0)
    val description = stringResource(
        R.string.track_distance_description,
        distance?.toString() ?: stringResource(R.string.value_missing),
    )
    InstrumentPanel(
        containerColor = Category.POSITION.color.container,
        contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FadingReading(
            value = distance?.value,
            unit = distance?.unit,
            style = ToolboxTheme.typography.readingHero,
            unitStyle = ToolboxTheme.typography.unitLarge,
            modifier = Modifier
                .padding(start = padding, top = padding, end = padding)
                .clearAndSetSemantics { contentDescription = description },
        )
        TrackMap(state, area)
    }
}

/** 写在图形里的面积：排好的字和它的中心（以起点为原点）。 */
private class AreaLabel(val text: TextLayoutResult, val center: LocalPoint)

/** 面积那行字在图形里放得下时的 [AreaLabel]；没闭合、放不下为 null。 */
@Composable
private fun rememberAreaLabel(shape: TrackShape): AreaLabel? {
    val area = TrackFormat.areaReading(shape.areaSquareMeters)?.toString() ?: return null
    val measurer = rememberTextMeasurer()
    val style = ToolboxTheme.typography.readingStat.copy(color = ToolboxTheme.colors.card)
    val density = LocalDensity.current
    return remember(shape, area, style, density, measurer) {
        val text = measurer.measure(area, style, maxLines = 1)
        // 图的一个设计单位约等于 1 dp
        val metersPerPx = TrackViewport.fit(shape.local).metersPerUnit / density.density
        val margin = AREA_MARGIN * density.density
        TrackMath.labelCenter(
            points = shape.local,
            halfWidth = (text.size.width / 2 + margin) * metersPerPx,
            halfHeight = text.size.height / 2 * metersPerPx,
        )?.let { AreaLabel(text, it) }
    }
}

/**
 * 轨迹图：没有地图，只有轨迹的形状和右下角的比例尺。闭合时围起来的区域填满深色、面积写在里面（[area]），
 * 没闭合时是一条粗线。起点是实心小圆点，最后一个点是「现在在这里」的圆点；还没有点、已经定位成功时圆点停在中间。
 */
@Composable
private fun TrackMap(state: TrackUiState, area: AreaLabel?) {
    val colors = ToolboxTheme.colors
    val shape = state.shape
    // 清空后淡出的时候，画的还是最后的轨迹
    val drawn = rememberLastNonNull(shape.takeIf { it.local.isNotEmpty() })
    val drawnArea = rememberLastNonNull(area)
    val trail = rememberPresence(state.hasPoints)
    val filled = rememberPresence(shape.closed)
    val labelled = rememberPresence(area != null)
    val mark = rememberPresence(state.hasPoints || state.hasFix)
    val viewport = TrackViewport.fit(shape.local)
    val scale = TrackFormat.gridStep(viewport.scaleMeters)
    val measurer = rememberTextMeasurer()
    val scaleText = measurer.measure(scale, ToolboxTheme.typography.readingInline.copy(color = colors.ink), maxLines = 1)
    val description = if (shape.local.isEmpty()) {
        stringResource(R.string.track_map_empty_description, scale)
    } else {
        stringResource(R.string.track_map_description, shape.local.size, scale) +
            if (area != null) stringResource(R.string.track_map_area_description, TrackFormat.area(shape.areaSquareMeters)) else ""
    }
    // 每来一个点都要重描轨迹：Path 建一次反复用（用前 rewind），画出来一样
    val path = remember { Path() }
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio((TrackViewport.FULL_WIDTH / TrackViewport.HEIGHT).toFloat())
            .clearAndSetSemantics { contentDescription = description },
    ) {
        val s = (size.width / TrackViewport.FULL_WIDTH).toFloat()
        val middle = Offset((TrackViewport.WIDTH / 2).toFloat() * s, size.height / 2)

        // 比例尺：右下角一道横线，上面写它代表多少米
        val barEnd = size.width - SCALE_INSET * s
        val barStart = barEnd - (viewport.scaleMeters / viewport.metersPerUnit).toFloat() * s
        val barY = size.height - SCALE_BOTTOM * s
        drawLine(colors.ink, Offset(barStart, barY), Offset(barEnd, barY), 3f * s, StrokeCap.Round)
        drawText(scaleText, topLeft = Offset((barStart + barEnd - scaleText.size.width) / 2, barY - 6f * s - scaleText.size.height))

        var head = middle
        if (drawn != null) {
            val view = TrackViewport.fit(drawn.local)
            fun at(p: LocalPoint) = Offset(
                middle.x + ((p.east - view.centerEast) / view.metersPerUnit).toFloat() * s,
                middle.y - ((p.north - view.centerNorth) / view.metersPerUnit).toFloat() * s,
            )
            path.rewind()
            drawn.local.forEachIndexed { i, p -> at(p).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
            val stroke = Stroke(width = LINE_WIDTH * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(path, colors.inkFill, trail.value, stroke)
            drawCircle(colors.ink, START_RADIUS * s, at(drawn.local.first()), trail.value)
            if (filled.value > 0f) {
                path.close()
                drawPath(path, colors.inkFill, trail.value * filled.value)
                // 连回起点的那一边也和走过的一样粗
                drawPath(path, colors.inkFill, trail.value * filled.value, stroke)
            }
            if (drawnArea != null) {
                val c = at(drawnArea.center)
                drawText(
                    drawnArea.text,
                    topLeft = Offset(c.x - drawnArea.text.size.width / 2f, c.y - drawnArea.text.size.height / 2f),
                    alpha = trail.value * labelled.value,
                )
            }
            if (shape.local.isNotEmpty()) head = at(shape.local.last())
        }
        drawPositionMark(colors, head, alpha = mark.value)
    }
}

// 轨迹图里的尺寸，设计单位（约等于 dp）
private const val LINE_WIDTH = 6f
private const val START_RADIUS = 5f
private const val SCALE_INSET = 24f
private const val SCALE_BOTTOM = 28f

/** 写在图形里的面积左右至少离边这么远。 */
private const val AREA_MARGIN = 8f

/** 撤销、闭合、清空。按钮上的字自己说得清，不写标题，名称只读给读屏听。 */
@Composable
private fun TrackActions(state: TrackUiState, onUndo: () -> Unit, onToggleClosed: () -> Unit, onClear: () -> Unit) {
    val description = stringResource(R.string.track_actions)
    PillRow(Modifier.semantics { contentDescription = description }) {
        // 清空后正在收起的那一下，按钮已经不能点
        SmallPillButton(stringResource(R.string.track_undo), onUndo, enabled = state.hasPoints)
        SmallPillButton(
            stringResource(if (state.closedManually) R.string.track_unclose else R.string.track_close),
            onToggleClosed,
            enabled = state.pointCount >= 3,
        )
        SmallPillButton(
            stringResource(if (state.clearArmed) R.string.track_clear_confirm else R.string.track_clear),
            onClear,
            enabled = state.hasPoints,
        )
    }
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

@Preview(name = "闭合 · 图形太窄，面积写在拼块里", widthDp = 390, heightDp = 1100)
@Composable
private fun TrackNarrowPreview() {
    val session = previewSession(closedLoop = false, recording = false)
    TrackPreviewFrame(previewState(session.copy(points = session.points.take(3)).toggleClosed()).copy(clearArmed = true))
}

@Preview(name = "导出失败", widthDp = 390, heightDp = 1100)
@Composable
private fun TrackExportFailedPreview() = TrackPreviewFrame(
    previewState(previewSession(closedLoop = true, recording = false)).copy(export = ExportStatus.WRITE_FAILED),
)

@Preview(name = "等待定位", widthDp = 390, heightDp = 900)
@Composable
private fun TrackWaitingPreview() = TrackPreviewFrame(TrackUiState(locating = true))

@Preview(name = "未授权", widthDp = 390, heightDp = 900)
@Composable
private fun TrackNoPermissionPreview() = TrackPreviewFrame(
    TrackUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)
