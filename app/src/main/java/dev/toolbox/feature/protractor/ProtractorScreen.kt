package dev.toolbox.feature.protractor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.CameraConfig
import dev.toolbox.core.camera.CameraDeviceInfo
import dev.toolbox.core.camera.CameraLens
import dev.toolbox.core.camera.CameraPanelGate
import dev.toolbox.core.camera.CameraPreview
import dev.toolbox.core.camera.CameraStatus
import dev.toolbox.core.camera.rememberCameraSession
import dev.toolbox.core.camera.viewfinderLabel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CameraViewfinder
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.ArrivalDetector
import dev.toolbox.ui.haptics.ArrivalHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** 量角器入口。签名固定，导航图直接调用。 */
@Composable
fun ProtractorRoute(nav: AppNavigator) {
    val vm = appViewModel { ProtractorViewModel(hasCamera = it.hardware.has(Hardware.BACK_CAMERA)) }
    val state by vm.state.collectAsStateWithLifecycle()
    val cameraMode = state.mode == ProtractorMode.CAMERA
    // 相机权限只在选了「相机量角」后、点权限提示里的按钮时申请
    val gate = rememberPermissionGate(AppPermission.CAMERA)
    // 只要预览、不分析；画面定格后关掉摄像头
    val session = rememberCameraSession(
        config = CameraConfig(lens = CameraLens.BACK, analysis = null),
        enabled = cameraMode && gate.state.isReady && !state.locked,
    )
    val camera by session.status.collectAsStateWithLifecycle()
    // 定格的画面（预览控件的截图，和取景框同样大小）放在 ViewModel 里，配置变化重建后还在。离开相机量角、解除定格时丢掉
    val frozen by vm.frozenFrame.collectAsStateWithLifecycle()
    val showFrozen = cameraMode && state.locked
    ProtractorScreen(
        state = state,
        permission = gate.state,
        camera = camera,
        onPermissionAction = gate::performNextAction,
        onRetry = session::retry,
        onBack = nav::back,
        onSelectMode = vm::selectMode,
        onMoveArm = vm::moveArm,
        onToggleFullCircle = vm::toggleFullCircle,
        onToggleLock = {
            when {
                !cameraMode || state.locked -> vm.setLocked(!state.locked)
                else -> session.snapshot()?.let { shot -> vm.freeze(shot.asImageBitmap()) }
            }
        },
        frozenFrame = frozen.takeIf { showFrozen },
        preview = { CameraPreview(session, Modifier.fillMaxSize()) },
    )
}

/**
 * 量角器页面（无状态）。
 *
 * @param frozenFrame 相机量角定格时的画面，盖在预览上面。
 * @param preview 取景框里的相机画面；预览图里不传。
 */
@Composable
fun ProtractorScreen(
    state: ProtractorUiState,
    permission: PermissionUiState,
    camera: CameraStatus,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onSelectMode: (ProtractorMode) -> Unit,
    onMoveArm: (Arm, Float) -> Unit,
    onToggleFullCircle: () -> Unit,
    onToggleLock: () -> Unit,
    modifier: Modifier = Modifier,
    frozenFrame: ImageBitmap? = null,
    preview: @Composable BoxScope.() -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val cameraMode = state.mode == ProtractorMode.CAMERA
    val canLock = !cameraMode || state.locked || (permission.isReady && camera is CameraStatus.Open)
    // 拖到整 90°（0°、90°、180°、270°）时轻轻一下，像刻度上的卡位；拖开 1° 以上才重新上膛
    val rightAngle = remember {
        ArrivalDetector(
            minIntervalNanos = ArrivalDetector.DRAG_MIN_INTERVAL_NANOS,
            holdoffNanos = 0L,
            crossWindow = ProtractorMath.RIGHT_ANGLE_CROSS_WINDOW_DEGREES,
        )
    }
    ArrivalHaptic(
        detector = rightAngle,
        offset = ProtractorMath.rightAngleOffset(state.angle),
        enter = ProtractorMath.RIGHT_ANGLE_ENTER_DEGREES,
        exit = ProtractorMath.RIGHT_ANGLE_EXIT_DEGREES,
        origin = "protractor.right_angle",
    )
    ToolScaffold(
        title = stringResource(R.string.tool_protractor),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.protractor_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(
                            when {
                                cameraMode && state.locked -> R.string.protractor_frozen
                                cameraMode -> R.string.protractor_freeze
                                state.locked -> R.string.protractor_locked
                                else -> R.string.protractor_lock
                            },
                        ),
                        onClick = onToggleLock,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.locked,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = canLock,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (state.fullCircle) R.string.protractor_to_half else R.string.protractor_to_full),
                        onClick = onToggleFullCircle,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.protractor_info_title),
                closeContentDescription = stringResource(R.string.protractor_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.protractor_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.protractor_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.protractor_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.protractor_info_failure)),
                ),
            )
        },
    ) {
        if (cameraMode) {
            CameraPanelGate(
                permission = permission,
                rationale = stringResource(R.string.protractor_rationale),
                onPermissionAction = onPermissionAction,
                status = camera,
                onRetry = onRetry,
                containerColor = category.container,
            ) {
                ReadingPanel(state, onMoveArm) {
                    val label = if (frozenFrame != null) stringResource(R.string.protractor_frozen_label) else stringResource(viewfinderLabel(camera))
                    CameraViewfinder(
                        height = maxHeight,
                        label = label,
                        contentDescription = stringResource(R.string.protractor_viewfinder_description),
                    ) {
                        preview()
                        if (frozenFrame != null) {
                            Image(frozenFrame, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
                        }
                    }
                }
            }
        } else {
            ReadingPanel(state, onMoveArm) {}
        }
        ControlCard(title = stringResource(R.string.protractor_mode_title)) {
            OptionGroup(
                labels = listOf(stringResource(R.string.protractor_mode_screen), stringResource(R.string.protractor_mode_camera)),
                selectedIndex = state.mode.ordinal,
                onSelect = { onSelectMode(ProtractorMode.entries[it]) },
                disabledIndices = if (state.cameraAvailable) emptySet() else setOf(ProtractorMode.CAMERA.ordinal),
            )
        }
        // 相机量角多一条「限制」：和用法说明放在一起，连同间距一起展开、收起
        Column {
            NoteBar(
                text = stringResource(if (cameraMode) R.string.protractor_usage_camera else R.string.protractor_usage_screen),
                label = stringResource(R.string.ui_note_usage),
            )
            val motion = ToolboxTheme.motion
            AnimatedVisibility(visible = cameraMode, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                Box(Modifier.padding(top = ToolboxDimens.SectionGapCompact)) {
                    NoteBar(text = stringResource(R.string.protractor_camera_limit), label = stringResource(R.string.ui_note_limit))
                }
            }
        }
    }
}

/**
 * 分类色主读数区：方式标签、读数、量角器。[background] 画在量角器下面（相机量角时是取景框），
 * 在一个和量角器同样大小的 [BoxWithConstraints] 里，`maxHeight` 就是量角器的高度。
 */
@Composable
private fun ReadingPanel(
    state: ProtractorUiState,
    onMoveArm: (Arm, Float) -> Unit,
    background: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    val category = Category.SIZE_ANGLE.color
    val typography = ToolboxTheme.typography
    val modeName = stringResource(if (state.mode == ProtractorMode.CAMERA) R.string.protractor_mode_camera else R.string.protractor_mode_screen)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(
            when {
                !state.locked -> modeName
                state.mode == ProtractorMode.CAMERA -> stringResource(R.string.protractor_status_frozen, modeName)
                else -> stringResource(R.string.protractor_status_locked, modeName)
            },
        )
        HeroReading(value = state.angleText, unit = stringResource(R.string.protractor_unit), style = typography.readingPanel)
        // 半圆 ↔ 整圆：表盘高度用版面弹簧（不回弹）从 170 长到 306（或反过来），顶点跟着从底边上方挪到正中，
        // 下半圈随着高度展开露出来。进度只在布局和绘制阶段读，过渡中不重组
        val fullness = animateFloatAsState(
            targetValue = if (state.fullCircle) 1f else 0f,
            animationSpec = ToolboxTheme.motion.layoutChange(),
            label = "protractor-full",
        )
        Box(
            Modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val width = constraints.maxWidth
                    val half = (width.toDp() * (viewHeight(false) / VIEW_WIDTH)).roundToPx()
                    val full = (width.toDp() * (viewHeight(true) / VIEW_WIDTH)).roundToPx()
                    val height = lerp(half.toFloat(), full.toFloat(), fullness.value).roundToInt()
                    val placeable = measurable.measure(Constraints.fixed(width, height))
                    layout(width, height) { placeable.place(0, 0) }
                },
        ) {
            BoxWithConstraints(Modifier.matchParentSize()) { background() }
            ProtractorDial(
                state,
                fullness = { fullness.value },
                onCamera = state.mode == ProtractorMode.CAMERA,
                onMoveArm = onMoveArm,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

/**
 * 量角器图形（原型的 306 × 170 半圆，整圆时 306 × 306）：刻度每 10° 一条、30° 长一些，扇形标出两边之间的角，
 * 两条边和顶点圆点。按住任意位置拖动：离手指方向近的那条边跟着转（相对转动，手指不用压在边上）。
 * 相机量角时画成白色、带深色描边，在画面上看得清。
 */
@Composable
private fun ProtractorDial(
    state: ProtractorUiState,
    fullness: () -> Float,
    onCamera: Boolean,
    onMoveArm: (Arm, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    val latest by rememberUpdatedState(state)
    val move by rememberUpdatedState(onMoveArm)
    val description = stringResource(R.string.protractor_description, state.angleText)
    val actionLabels = listOf(
        Triple(Arm.FIRST, NUDGE_DEGREES, stringResource(R.string.protractor_first_ccw)),
        Triple(Arm.FIRST, -NUDGE_DEGREES, stringResource(R.string.protractor_first_cw)),
        Triple(Arm.SECOND, NUDGE_DEGREES, stringResource(R.string.protractor_second_ccw)),
        Triple(Arm.SECOND, -NUDGE_DEGREES, stringResource(R.string.protractor_second_cw)),
    )
    Canvas(
        modifier
            .semantics {
                contentDescription = description
                if (state.armsMovable) {
                    customActions = actionLabels.map { (arm, delta, label) ->
                        CustomAccessibilityAction(label) {
                            val s = latest
                            move(arm, ProtractorMath.rotate(s.arm(arm), delta, s.fullCircle))
                            true
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val s = latest
                    if (!s.armsMovable) return@awaitEachGesture
                    val center = vertexOf(Size(size.width.toFloat(), size.height.toFloat()), fullness())
                    val minRadius = MIN_TOUCH_RADIUS.toPx()
                    var previous = ProtractorMath.angleOf(down.position.x - center.x, down.position.y - center.y)
                        ?.takeIf { hypot(down.position.x - center.x, down.position.y - center.y) >= minRadius }
                        ?: return@awaitEachGesture
                    val arm = ProtractorMath.nearestArm(previous, s.first, s.second)
                    val start = s.arm(arm)
                    var total = 0f
                    down.consume()
                    drag(down.id) { change ->
                        val dx = change.position.x - center.x
                        val dy = change.position.y - center.y
                        val now = ProtractorMath.angleOf(dx, dy)
                        // 手指经过顶点附近时方向乱跳，这一段不跟
                        if (now != null && hypot(dx, dy) >= minRadius) {
                            total += ProtractorMath.signedDelta(previous, now)
                            previous = now
                            move(arm, ProtractorMath.rotate(start, total, s.fullCircle))
                        }
                        change.consume()
                    }
                }
            },
    ) {
        val t = fullness()
        if (t > 0f && t < 1f) {
            // 半圆和整圆之间：整圆的下半圈随着高度展开露出来，超出当前高度的部分不画
            clipRect { drawProtractor(state, t, ink = colors.ink, light = colors.onInk, onCamera = onCamera) }
        } else {
            drawProtractor(state, t, ink = colors.ink, light = colors.onInk, onCamera = onCamera)
        }
    }
}

/** [fullness]：0 = 半圆，1 = 整圆，之间是切换的过渡（高度和顶点位置跟着插值）。 */
private fun DrawScope.drawProtractor(state: ProtractorUiState, fullness: Float, ink: Color, light: Color, onCamera: Boolean) {
    val s = size.width / VIEW_WIDTH
    val center = vertexOf(size, fullness)
    // 过渡中（收起时 fullCircle 已经是 false）照旧画整圈的弧和刻度，到半圆停稳再换回半圆
    val drawFull = state.fullCircle || fullness > 0f
    val main = if (onCamera) light else ink
    fun point(radius: Float, degrees: Float): Offset {
        val r = Math.toRadians(degrees.toDouble())
        return Offset(center.x + radius * s * cos(r).toFloat(), center.y - radius * s * sin(r).toFloat())
    }
    fun line(from: Offset, to: Offset, width: Float, color: Color = main) {
        // 相机画面上先画一道深色的底，白线在亮处也看得清
        if (onCamera) drawLine(ink.copy(alpha = OUTLINE_ALPHA), from, to, (width + OUTLINE) * s, StrokeCap.Round)
        drawLine(color, from, to, width * s, StrokeCap.Round)
    }

    // 圆弧：原型 r 140、线宽 3、25% 不透明
    val arcTopLeft = Offset(center.x - ARC_RADIUS * s, center.y - ARC_RADIUS * s)
    val arcSize = Size(2 * ARC_RADIUS * s, 2 * ARC_RADIUS * s)
    val arcColor = main.copy(alpha = if (onCamera) CAMERA_ARC_ALPHA else ARC_ALPHA)
    if (drawFull) {
        drawCircle(arcColor, radius = ARC_RADIUS * s, center = center, style = Stroke(ARC_WIDTH * s))
    } else {
        drawArc(arcColor, startAngle = 180f, sweepAngle = 180f, useCenter = false, topLeft = arcTopLeft, size = arcSize, style = Stroke(ARC_WIDTH * s))
    }
    // 刻度：每 10° 一条，30° 的倍数长一些
    val last = if (drawFull) 350 else 180
    for (d in 0..last step 10) {
        val inner = if (d % 30 == 0) TICK_LONG_INNER else TICK_INNER
        line(point(inner, d.toFloat()), point(TICK_OUTER, d.toFloat()), TICK_WIDTH)
    }
    // 两边之间的扇形（Compose 的角度顺时针为正，所以取反）
    val (start, sweep) = ProtractorMath.sweep(state.first, state.second, state.fullCircle)
    if (sweep > 0f) {
        drawArc(
            main.copy(alpha = if (onCamera) CAMERA_SWEEP_ALPHA else SWEEP_ALPHA),
            startAngle = -start,
            sweepAngle = -sweep,
            useCenter = true,
            topLeft = Offset(center.x - SWEEP_RADIUS * s, center.y - SWEEP_RADIUS * s),
            size = Size(2 * SWEEP_RADIUS * s, 2 * SWEEP_RADIUS * s),
        )
    }
    // 两条边、顶点
    line(center, point(ARM_LENGTH, state.first), ARM_WIDTH)
    line(center, point(ARM_LENGTH, state.second), ARM_WIDTH)
    if (onCamera) drawCircle(ink.copy(alpha = OUTLINE_ALPHA), radius = (DOT_RADIUS + OUTLINE / 2) * s, center = center)
    drawCircle(main, radius = DOT_RADIUS * s, center = center)
}

/**
 * 顶点位置：半圆（[fullness] = 0）在底边上方 10（原型 306 × 170 里的 (153, 160)），整圆（1）在正中，
 * 切换的过渡中按当前高度在两者之间插值。
 */
private fun vertexOf(size: Size, fullness: Float): Offset {
    val s = size.width / VIEW_WIDTH
    val half = size.height - VERTEX_BOTTOM * s
    val full = size.height / 2f
    val y = when {
        fullness <= 0f -> half
        fullness >= 1f -> full
        else -> lerp(half, full, fullness)
    }
    return Offset(size.width / 2f, y)
}

private fun viewHeight(fullCircle: Boolean): Float = if (fullCircle) VIEW_WIDTH else VIEW_HALF_HEIGHT

// 原型的量角器尺寸（306 宽），绘制时按实际宽度等比缩放
private const val VIEW_WIDTH = 306f
private const val VIEW_HALF_HEIGHT = 170f
private const val VERTEX_BOTTOM = 10f
private const val ARC_RADIUS = 140f
private const val ARC_WIDTH = 3f
private const val ARC_ALPHA = 0.25f
private const val CAMERA_ARC_ALPHA = 0.6f
private const val TICK_INNER = 126f
private const val TICK_LONG_INNER = 116f
private const val TICK_OUTER = 138f
private const val TICK_WIDTH = 2.5f
private const val SWEEP_RADIUS = 60f
private const val SWEEP_ALPHA = 0.14f
private const val CAMERA_SWEEP_ALPHA = 0.3f
private const val ARM_LENGTH = 150f
private const val ARM_WIDTH = 5f
private const val DOT_RADIUS = 8f
private const val OUTLINE = 3f
private const val OUTLINE_ALPHA = 0.55f

/** 读屏的自定义动作每次转多少度。 */
private const val NUDGE_DEGREES = 1f

/** 手指离顶点比这近时不跟（方向不稳）。 */
private val MIN_TOUCH_RADIUS = 16.dp

// ── 预览 ──

private val grantedCamera = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted)

@Composable
private fun ProtractorPreviewFrame(
    state: ProtractorUiState,
    permission: PermissionUiState = grantedCamera,
    camera: CameraStatus = CameraStatus.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        ProtractorScreen(
            state = state,
            permission = permission,
            camera = camera,
            onPermissionAction = {},
            onRetry = {},
            onBack = {},
            onSelectMode = {},
            onMoveArm = { _, _ -> },
            onToggleFullCircle = {},
            onToggleLock = {},
        )
    }
}

@Preview(name = "屏幕量角", widthDp = 390, heightDp = 844)
@Composable
private fun ProtractorScreenPreview() = ProtractorPreviewFrame(ProtractorUiState(first = 0f, second = 37.5f))

@Preview(name = "360° · 已锁定 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ProtractorFullPreview() = ProtractorPreviewFrame(ProtractorUiState(fullCircle = true, first = 20f, second = 250f, locked = true))

@Preview(name = "相机量角", widthDp = 390, heightDp = 844)
@Composable
private fun ProtractorCameraPreview() = ProtractorPreviewFrame(
    ProtractorUiState(mode = ProtractorMode.CAMERA, first = 10f, second = 95f),
    camera = CameraStatus.Open(CameraDeviceInfo(cameraId = "0", lens = CameraLens.BACK, hasFlash = true)),
)

@Preview(name = "相机量角 · 没有权限", widthDp = 390, heightDp = 844)
@Composable
private fun ProtractorNoPermissionPreview() = ProtractorPreviewFrame(
    ProtractorUiState(mode = ProtractorMode.CAMERA),
    permission = PermissionUiState(AppPermission.CAMERA, PermissionStatus.NotRequested),
)
