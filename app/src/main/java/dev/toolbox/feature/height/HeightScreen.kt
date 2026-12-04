package dev.toolbox.feature.height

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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.CameraConfig
import dev.toolbox.core.camera.CameraLens
import dev.toolbox.core.camera.CameraPanelGate
import dev.toolbox.core.camera.CameraPreview
import dev.toolbox.core.camera.CameraStatus
import dev.toolbox.core.camera.rememberCameraSession
import dev.toolbox.core.camera.viewfinderLabel
import dev.toolbox.core.catalog.Category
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
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ViewfinderOverlay
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.min
import kotlin.math.tan

/** 测高仪入口。签名固定，导航图直接调用。 */
@Composable
fun HeightRoute(nav: AppNavigator) {
    val vm = appViewModel { HeightViewModel(it.sources) }
    val state by vm.state.collectAsStateWhenSettled()
    // 相机权限只在选了「用相机瞄准」后、点权限提示里的按钮时申请
    val gate = rememberPermissionGate(AppPermission.CAMERA)
    val session = rememberCameraSession(
        config = CameraConfig(lens = CameraLens.BACK, analysis = null),
        enabled = state.aim == AimMode.CAMERA && gate.state.isReady && state.sensor != HeightSensor.NONE,
    )
    val camera by session.status.collectAsStateWithLifecycle()
    HeightScreen(
        state = state,
        permission = gate.state,
        camera = camera,
        onPermissionAction = gate::performNextAction,
        onRetry = session::retry,
        onBack = nav::back,
        onPrimary = vm::primary,
        onToggleAim = vm::toggleAim,
        onSelectMethod = vm::selectMethod,
        onStepDistance = vm::stepDistance,
        onStepEyeHeight = vm::stepEyeHeight,
        preview = { CameraPreview(session, Modifier.fillMaxSize()) },
    )
}

/**
 * 测高仪页面（无状态）。
 *
 * @param onPrimary 主按钮：记录 / 重测。参数是手指按下按钮的时刻（`System.nanoTime()`），读屏点击时为 null。
 * @param preview 相机瞄准时取景框里的画面；预览图里不传。
 */
@Composable
fun HeightScreen(
    state: HeightUiState,
    permission: PermissionUiState,
    camera: CameraStatus,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onPrimary: (Long?) -> Unit,
    onToggleAim: () -> Unit,
    onSelectMethod: (HeightMethod) -> Unit,
    onStepDistance: (Int) -> Unit,
    onStepEyeHeight: (Int) -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable BoxScope.() -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val available = state.sensor != HeightSensor.NONE
    // 手指按下主按钮的时刻：点击在抬起时才触发，记录要用按下之前的读数
    val press = remember { longArrayOf(NO_PRESS) }
    ToolScaffold(
        title = stringResource(R.string.tool_height_meter),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.height_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(primaryLabel(state)),
                        onClick = {
                            val down = press[0]
                            press[0] = NO_PRESS
                            onPrimary(down.takeIf { it != NO_PRESS && System.nanoTime() - it < PRESS_MAX_AGE_NANOS })
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(Unit) {
                                // 只看不拦：按钮自己照常处理点击
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    press[0] = System.nanoTime()
                                }
                            },
                        active = state.step == HeightStep.DONE,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = available && state.canRecord,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (state.aim == AimMode.CAMERA) R.string.height_aim_edge else R.string.height_aim_camera),
                        onClick = onToggleAim,
                        enabled = available,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.height_info_title),
                closeContentDescription = stringResource(R.string.height_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.height_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.height_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.height_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.height_info_failure)),
                ),
            )
        },
    ) {
        if (!available) {
            NoteBar(text = stringResource(R.string.height_no_sensor))
            return@ToolScaffold
        }
        // 相机瞄准 ↔ 贴边瞄准：读数区下半截从取景框换成示意图（或反过来），新的盖在旧的上面淡入，高度平滑过渡
        HeightSwap(target = state.aim, key = { it }) { aim ->
            if (aim == AimMode.CAMERA) {
                CameraPanelGate(
                    permission = permission,
                    rationale = stringResource(R.string.height_rationale),
                    onPermissionAction = onPermissionAction,
                    status = camera,
                    onRetry = onRetry,
                    containerColor = category.container,
                ) {
                    ReadingPanel(state) {
                        CameraViewfinder(
                            height = ViewfinderHeight,
                            label = stringResource(viewfinderLabel(camera)),
                            overlay = ViewfinderOverlay.Crosshair,
                            contentDescription = stringResource(R.string.height_viewfinder_description),
                            content = preview,
                        )
                    }
                }
            } else {
                ReadingPanel(state) { HeightDiagram(state) }
            }
        }
        ControlCard {
            StepperRow(
                value = HeightMath.formatDistance(state.distance),
                caption = stringResource(R.string.height_distance_caption),
                onDecrement = { onStepDistance(-1) },
                onIncrement = { onStepDistance(1) },
                canDecrement = state.distance > HeightMath.MIN_DISTANCE,
                canIncrement = state.distance < HeightMath.MAX_DISTANCE,
                decrementContentDescription = stringResource(R.string.height_distance_shorter),
                incrementContentDescription = stringResource(R.string.height_distance_longer),
            )
        }
        ControlCard(title = stringResource(R.string.height_method_title)) {
            // 眼高法多一行「眼睛高度」：和选项放在一起，连同卡片里的行距一起展开、收起
            Column {
                OptionGroup(
                    labels = listOf(stringResource(R.string.height_method_eye), stringResource(R.string.height_method_two)),
                    selectedIndex = state.method.ordinal,
                    onSelect = { onSelectMethod(HeightMethod.entries[it]) },
                )
                val motion = ToolboxTheme.motion
                AnimatedVisibility(
                    visible = state.method == HeightMethod.EYE_LEVEL,
                    enter = motion.expandEnter(),
                    exit = motion.collapseExit(),
                ) {
                    StepperRow(
                        value = HeightMath.formatEyeHeight(state.eyeHeight),
                        caption = stringResource(R.string.height_eye_caption),
                        onDecrement = { onStepEyeHeight(-1) },
                        onIncrement = { onStepEyeHeight(1) },
                        canDecrement = state.eyeHeight > HeightMath.MIN_EYE_HEIGHT,
                        canIncrement = state.eyeHeight < HeightMath.MAX_EYE_HEIGHT,
                        decrementContentDescription = stringResource(R.string.height_eye_lower),
                        incrementContentDescription = stringResource(R.string.height_eye_higher),
                        modifier = Modifier.padding(top = ControlCardGap),
                    )
                }
            }
        }
        NoteBar(
            text = if (state.method == HeightMethod.EYE_LEVEL) {
                stringResource(R.string.height_formula_eye, HeightMath.formatEyeHeight(state.eyeHeight))
            } else {
                stringResource(R.string.height_formula_two)
            },
            label = stringResource(R.string.ui_note_formula),
        )
        val usage = stringResource(if (state.aim == AimMode.CAMERA) R.string.height_usage_camera else R.string.height_usage_edge)
        NoteBar(
            text = if (state.sensor == HeightSensor.ACCELEROMETER) usage + stringResource(R.string.height_usage_accelerometer) else usage,
            label = stringResource(R.string.ui_note_usage),
        )
    }
}

/** 控制卡里行与行的间距（[ControlCard] 的 spacedBy）：展开的一行自己带着上面的间距。 */
private val ControlCardGap = 10.dp

/**
 * 同一个位置换一种内容（相机瞄准 ↔ 贴边瞄准）：新的盖在旧的上面淡入，高度平滑过渡（[swapOver]）。
 * 只在 [key] 变了时过渡，读数变化不触发；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 */
@Composable
private fun <S> HeightSwap(target: S, key: (S) -> Any?, content: @Composable (S) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        transitionSpec = { motion.swapOver() },
        contentKey = key,
        label = "height-aim",
    ) { shown ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(if (leaving) Modifier.clearAndSetSemantics { } else Modifier) { content(shown) }
    }
}

/**
 * 同一个位置换两块底色相同的内容（都是分类色的读数区）：新的盖在旧的上面淡入，旧的等新的完全不透明再拿掉，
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

/** 分类色主读数区：步骤、高度、角度和距离、误差放大系数、提示，最下面是示意图或取景框。 */
@Composable
private fun ReadingPanel(state: HeightUiState, visual: @Composable () -> Unit) {
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(stepLabel(state)))
        val height = state.height
        val heightText = HeightMath.formatHeight(height)
        val description = stringResource(R.string.height_reading_description, heightText)
        HeroReading(
            value = heightText,
            unit = stringResource(R.string.height_unit),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        Text(angleLine(state), style = typography.bodyStrong, color = category.onContainerSecondary)
        val top = state.topAngle
        if (height != null && top != null) {
            val perMeter = HeightMath.perMeterOfDistance(top, state.base?.degrees ?: 0f)
            val perDegree = HeightMath.perDegreeOfAngle(state.distance, top)
            if (perMeter != null && perDegree != null) {
                Text(
                    stringResource(R.string.height_sensitivity, HeightMath.formatSensitivity(perMeter), HeightMath.formatSensitivity(perDegree)),
                    style = typography.label,
                    color = category.onContainerSecondary,
                )
            }
        }
        warning(state)?.let { Text(it, style = typography.bodyStrong, color = colors.ink) }
        visual()
    }
}

/** 角度和距离一行：「仰角 26.3° · 距离 20 m」，两次瞄准时「底部俯角 1.2° · 顶部仰角 26.3° · 距离 20 m」。 */
@Composable
private fun angleLine(state: HeightUiState): String {
    val distance = stringResource(R.string.height_distance_part, HeightMath.formatDistance(state.distance))
    val parts = when (state.method) {
        HeightMethod.EYE_LEVEL -> listOf(angleText(state.topAngle))
        HeightMethod.TWO_ANGLES -> listOfNotNull(
            stringResource(R.string.height_base_part, angleText(state.base?.degrees ?: state.liveAngle)),
            if (state.step == HeightStep.AIM_BASE) null else stringResource(R.string.height_top_part, angleText(state.topAngle)),
        )
    }
    return (parts + distance).joinToString(SEPARATOR)
}

/** 「仰角 26.3°」或「俯角 3.2°」；没有读数时「仰角 —°」。 */
@Composable
private fun angleText(degrees: Float?): String = when {
    degrees == null -> stringResource(R.string.height_elevation, stringResource(R.string.value_missing))
    degrees < 0f -> stringResource(R.string.height_depression, HeightMath.formatAngle(degrees))
    else -> stringResource(R.string.height_elevation, HeightMath.formatAngle(degrees))
}

/** 读数区里的提示，一次只给最要紧的一条。 */
@Composable
private fun warning(state: HeightUiState): String? {
    val live = state.liveAngle
    val aiming = state.step != HeightStep.DONE
    return when {
        aiming && live != null && !HeightMath.usableAngle(live) -> stringResource(R.string.height_warning_out_of_range)
        state.topAngle?.let(HeightMath::isSteep) == true || (aiming && live != null && HeightMath.isSteep(live)) ->
            stringResource(R.string.height_warning_steep)
        state.topAngle != null && state.height == null -> stringResource(
            // 眼高法算不出来只会是瞄得太低（俯角大到结果是负的），不是「先瞄底部」的问题
            if (state.method == HeightMethod.EYE_LEVEL && (state.topAngle ?: 0f) < 0f) {
                R.string.height_warning_below_feet
            } else {
                R.string.height_warning_no_result
            },
        )
        state.unsteady -> {
            val spread = listOfNotNull(state.base, state.top).maxOf { it.spread }
            stringResource(R.string.height_warning_unsteady, HeightMath.formatAngle(spread))
        }
        else -> null
    }
}

/**
 * 示意图（原型的 306 × 130）：地面、人、物体、瞄准顶部的虚线和眼睛高度的水平线；两次瞄准时多一条瞄准底部的虚线。
 * 人和物体不按比例；瞄准顶部的虚线按真实的顶部角画（跟着手机动），角度大时物体挪近，免得画出框。读屏念一句说明。
 */
@Composable
private fun HeightDiagram(state: HeightUiState) {
    val ink = ToolboxTheme.colors.ink
    val description = stringResource(R.string.height_diagram_description)
    val angle = state.topAngle?.takeIf { it.isFinite() } ?: ILLUSTRATIVE_ANGLE
    val twoAngles = state.method == HeightMethod.TWO_ANGLES
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(DIAGRAM_WIDTH / DIAGRAM_HEIGHT)
            .semantics { contentDescription = description },
    ) {
        val s = size.width / DIAGRAM_WIDTH
        fun p(x: Float, y: Float) = Offset(x * s, y * s)
        val (objectX, topY) = sightTarget(angle)
        val dash = PathEffect.dashPathEffect(floatArrayOf(6f * s, 6f * s))
        drawLine(ink, p(0f, GROUND_Y), p(DIAGRAM_WIDTH, GROUND_Y), 3f * s)
        drawLine(ink, p(PERSON_X, GROUND_Y), p(PERSON_X, 98f), 5f * s)
        drawCircle(ink, radius = 7f * s, center = p(PERSON_X, 90f))
        drawLine(ink, p(objectX, GROUND_Y), p(objectX, topY), 7f * s)
        drawLine(ink, p(PERSON_X, EYE_Y), p(objectX, topY), 2.5f * s, StrokeCap.Round, dash)
        if (twoAngles) {
            drawLine(ink.copy(alpha = BASE_LINE_ALPHA), p(PERSON_X, EYE_Y), p(objectX, GROUND_Y), 2.5f * s, StrokeCap.Round, dash)
        }
        drawLine(ink.copy(alpha = HORIZON_ALPHA), p(PERSON_X, EYE_Y), p(140f, EYE_Y), 2f * s, StrokeCap.Round)
    }
}

/** 示意图里物体的位置和顶端（设计单位）：从眼睛按 [degrees] 画的虚线，在框里能走多远就把物体放多远。 */
private fun sightTarget(degrees: Float): Pair<Float, Float> {
    val t = tan(Math.toRadians(degrees.coerceIn(-HeightMath.MAX_ANGLE, HeightMath.MAX_ANGLE).toDouble())).toFloat()
    val span = OBJECT_X - PERSON_X
    val run = when {
        t > 0f -> min(span, (EYE_Y - MIN_TOP_Y) / t)
        t < 0f -> min(span, (GROUND_Y - MIN_OBJECT - EYE_Y) / -t)
        else -> span
    }.coerceAtLeast(MIN_RUN)
    val topY = (EYE_Y - t * run).coerceIn(MIN_TOP_Y, GROUND_Y - MIN_OBJECT)
    return PERSON_X + run to topY
}

private fun stepLabel(state: HeightUiState): Int = when (state.step) {
    HeightStep.AIM_BASE -> R.string.height_step_base
    HeightStep.AIM_TOP -> if (state.method == HeightMethod.TWO_ANGLES) R.string.height_step_top_after_base else R.string.height_step_top
    HeightStep.DONE -> if (state.method == HeightMethod.TWO_ANGLES) R.string.height_step_done_two else R.string.height_step_done
}

private fun primaryLabel(state: HeightUiState): Int = when (state.step) {
    HeightStep.AIM_BASE -> R.string.height_record_base
    HeightStep.AIM_TOP -> if (state.method == HeightMethod.TWO_ANGLES) R.string.height_record_top_two else R.string.height_record_top
    HeightStep.DONE -> R.string.height_recorded
}

private const val SEPARATOR = " · "
private const val NO_PRESS = Long.MIN_VALUE

/** 按下到点击超过这么久（长按）就不按按下时刻算，按现在算。 */
private const val PRESS_MAX_AGE_NANOS = 3_000_000_000L

private val ViewfinderHeight = 220.dp

// 原型示意图的尺寸（306 × 130），绘制时按实际宽度等比缩放
private const val DIAGRAM_WIDTH = 306f
private const val DIAGRAM_HEIGHT = 130f
private const val GROUND_Y = 122f
private const val EYE_Y = 92f
private const val PERSON_X = 30f
private const val OBJECT_X = 262f
private const val MIN_TOP_Y = 8f

/** 物体至少露出地面这么高、离人至少这么远（设计单位）。 */
private const val MIN_OBJECT = 4f
private const val MIN_RUN = 40f

/** 还没有读数时虚线画的角度。 */
private const val ILLUSTRATIVE_ANGLE = 26f
private const val HORIZON_ALPHA = 0.35f
private const val BASE_LINE_ALPHA = 0.5f

// ── 预览 ──

private val grantedCamera = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted)

@Composable
private fun HeightPreviewFrame(state: HeightUiState, permission: PermissionUiState = grantedCamera, camera: CameraStatus = CameraStatus.Idle) {
    ToolboxTheme(reducedMotion = true) {
        HeightScreen(
            state = state,
            permission = permission,
            camera = camera,
            onPermissionAction = {},
            onRetry = {},
            onBack = {},
            onPrimary = {},
            onToggleAim = {},
            onSelectMethod = {},
            onStepDistance = {},
            onStepEyeHeight = {},
        )
    }
}

@Preview(name = "瞄准顶部", widthDp = 390, heightDp = 1100)
@Composable
private fun HeightAimingPreview() = HeightPreviewFrame(HeightUiState(liveAngle = 26.3f))

@Preview(name = "两次瞄准 · 已记录 · 手在晃", widthDp = 390, heightDp = 1100)
@Composable
private fun HeightTwoAnglesPreview() = HeightPreviewFrame(
    HeightUiState(
        method = HeightMethod.TWO_ANGLES,
        liveAngle = 12f,
        base = RecordedAngle(-4.1f, 0.2f),
        top = RecordedAngle(31.8f, 0.9f),
    ),
)

@Preview(name = "太陡 · 360 dp 大字", widthDp = 360, heightDp = 1200, fontScale = 1.3f)
@Composable
private fun HeightSteepPreview() = HeightPreviewFrame(HeightUiState(liveAngle = 74.2f, distance = 7.5f))

@Preview(name = "相机瞄准 · 没有权限", widthDp = 390, heightDp = 844)
@Composable
private fun HeightNoPermissionPreview() = HeightPreviewFrame(
    HeightUiState(aim = AimMode.CAMERA, liveAngle = 20f),
    permission = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Denied),
)

@Preview(name = "没有传感器", widthDp = 390, heightDp = 844)
@Composable
private fun HeightNoSensorPreview() = HeightPreviewFrame(HeightUiState(sensor = HeightSensor.NONE))
