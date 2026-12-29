package dev.toolbox.feature.sextant

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.CameraConfig
import dev.toolbox.core.camera.CameraLens
import dev.toolbox.core.camera.CameraPanelGate
import dev.toolbox.core.camera.CameraPreview
import dev.toolbox.core.camera.CameraStatus
import dev.toolbox.core.camera.rememberCameraSession
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CameraViewfinder
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ViewfinderOverlay
import dev.toolbox.ui.components.liveDrawWithCache
import dev.toolbox.ui.components.rememberLiveReading
import dev.toolbox.ui.components.rememberPhrase
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** 电子六分仪入口。签名固定，导航图直接调用。 */
@Composable
fun SextantRoute(nav: AppNavigator) {
    val vm = appViewModel { SextantViewModel(it.sources, options = it.options.of(ToolId.SEXTANT)) }
    // 仰角每秒变几十次：只把 State 传下去，写数字、画虚线的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
    val sighting by rememberStructure(state) {
        state.value.run { target == SextantTarget.NOON_SUN && sensor != SextantSensor.NONE }
    }
    // 相机权限只在选了太阳后、点权限提示里的按钮时申请
    val cameraGate = rememberPermissionGate(AppPermission.CAMERA)
    val session = rememberCameraSession(
        config = CameraConfig(lens = CameraLens.BACK, analysis = null),
        enabled = sighting && cameraGate.state.isReady,
    )
    val camera by session.status.collectAsStateWithLifecycle()
    // 定位权限只在点「对照定位」时申请；给了以后（包括从系统设置回来）接着去取位置
    val locationGate = rememberPermissionGate(AppPermission.LOCATION_APPROXIMATE)
    var wantCompare by rememberSaveable { mutableStateOf(false) }
    val locationReady = locationGate.state.isReady
    LaunchedEffect(wantCompare, locationReady) {
        if (wantCompare && locationReady) {
            wantCompare = false
            vm.compare()
        }
    }
    SextantScreen(
        state = state,
        permission = cameraGate.state,
        camera = camera,
        onPermissionAction = cameraGate::performNextAction,
        onRetry = session::retry,
        onBack = nav::back,
        onPrimary = vm::primary,
        onToggleCompare = {
            when {
                state.value.reference != ReferenceStatus.OFF -> {
                    wantCompare = false
                    vm.stopComparing()
                }
                locationReady -> vm.compare()
                else -> {
                    wantCompare = true
                    locationGate.performNextAction()
                }
            }
        },
        onSelectTarget = vm::selectTarget,
        onSelectSunSide = vm::selectSunSide,
        preview = { CameraPreview(session, Modifier.fillMaxSize()) },
    )
}

/**
 * 电子六分仪页面（无状态）。
 *
 * @param state 仰角和跟着它算的在写数字、画虚线的地方才读，页面本身只看 [SextantUiState.frame]。
 * @param permission 相机权限的状态（对准太阳时用）。
 * @param onPrimary 主按钮：记录 / 重测。参数是手指按下按钮的时刻（`System.nanoTime()`），读屏点击时为 null。
 * @param onToggleCompare 次按钮：和定位的纬度对照 / 不对照。
 * @param preview 对准太阳时取景框里的画面；预览图里不传。
 */
@Composable
fun SextantScreen(
    state: State<SextantUiState>,
    permission: PermissionUiState,
    camera: CameraStatus,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onPrimary: (Long?) -> Unit,
    onToggleCompare: () -> Unit,
    onSelectTarget: (SextantTarget) -> Unit,
    onSelectSunSide: (SunSide) -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable BoxScope.() -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val frame by rememberStructure(state) { state.value.frame }
    val available = frame.sensor != SextantSensor.NONE
    // 手指按下主按钮的时刻：点击在抬起时才触发，记录要用按下之前的读数
    val press = remember { longArrayOf(NO_PRESS) }
    ToolScaffold(
        title = stringResource(R.string.tool_sextant),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.sextant_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = frame.recorded != null,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (frame.recorded != null) R.string.sextant_recorded else R.string.sextant_record),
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
                        active = frame.recorded != null,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = available && frame.canRecord,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(
                            if (frame.reference == ReferenceStatus.OFF) R.string.sextant_compare else R.string.sextant_compare_off,
                        ),
                        onClick = onToggleCompare,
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
                title = stringResource(R.string.sextant_info_title),
                closeContentDescription = stringResource(R.string.sextant_close_info),
                rows = infoRows(frame),
            )
        },
    ) {
        if (!available) {
            NoteBar(text = stringResource(R.string.sextant_no_sensor))
            return@ToolScaffold
        }
        // 北极星 ↔ 正午太阳：读数区下半截从示意图换成取景框（或反过来），新的盖在旧的上面淡入，高度平滑过渡
        SextantSwap(target = frame.target) { target ->
            if (target == SextantTarget.NOON_SUN) {
                CameraPanelGate(
                    permission = permission,
                    rationale = stringResource(R.string.sextant_rationale),
                    onPermissionAction = onPermissionAction,
                    status = camera,
                    onRetry = onRetry,
                    containerColor = category.container,
                ) {
                    ReadingPanel(state) {
                        CameraViewfinder(
                            height = ViewfinderHeight,
                            overlay = ViewfinderOverlay.Crosshair,
                            contentDescription = stringResource(R.string.sextant_viewfinder_description),
                            outside = category.container,
                            content = preview,
                        )
                    }
                }
            } else {
                ReadingPanel(state) { SkyDiagram(state) }
            }
        }
        TargetToggle(frame, onSelectTarget, onSelectSunSide)
        ReadingCards(frame, state)
    }
}

/** 对准哪个天体，紧跟在读数区下面。太阳要分在南在北，和北极星排在同一条里，不另起一排。 */
@Composable
private fun TargetToggle(frame: SextantUiState, onSelectTarget: (SextantTarget) -> Unit, onSelectSunSide: (SunSide) -> Unit) {
    SegmentedToggle(
        labels = listOf(
            stringResource(R.string.sextant_target_polaris),
            stringResource(R.string.sextant_sun_south),
            stringResource(R.string.sextant_sun_north),
        ),
        selectedIndex = if (frame.target == SextantTarget.POLARIS) 0 else 1 + frame.sunSide.ordinal,
        onSelect = { i ->
            if (i > 0) onSelectSunSide(SunSide.entries[i - 1])
            onSelectTarget(if (i == 0) SextantTarget.POLARIS else SextantTarget.NOON_SUN)
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** 说明卡：用法和公式跟着现在选的天体写；对准太阳时多一条「注意」。 */
@Composable
private fun infoRows(frame: SextantUiState): List<InfoSheetRow> {
    val sun = frame.target == SextantTarget.NOON_SUN
    return buildList {
        add(InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.sextant_info_what)))
        add(
            InfoSheetRow(
                stringResource(R.string.ui_note_usage),
                stringResource(if (sun) R.string.sextant_usage_sun else R.string.sextant_usage_polaris),
            ),
        )
        add(
            InfoSheetRow(
                stringResource(R.string.ui_note_formula),
                if (sun) {
                    stringResource(R.string.sextant_formula_sun, SextantMath.formatSigned(frame.declination))
                } else {
                    stringResource(R.string.sextant_formula_polaris)
                },
            ),
        )
        if (sun) add(InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.sextant_info_caution)))
        add(InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.sextant_info_range)))
        add(InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.sextant_info_error)))
        add(InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.sextant_info_failure)))
    }
}

/**
 * 同一个位置换一种内容（示意图 ↔ 取景框）：新的盖在旧的上面淡入，高度平滑过渡（[swapOver]）。
 * 只在天体变了时过渡，读数变化不触发；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 */
@Composable
private fun SextantSwap(target: SextantTarget, content: @Composable (SextantTarget) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        transitionSpec = { motion.swapOver() },
        label = "sextant-target",
    ) { shown ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(if (leaving) Modifier.clearAndSetSemantics { } else Modifier) { content(shown) }
    }
}

/** 分类色主读数区：纬度，下面是示意图或取景框。仰角、离赤道的距离和对照都在下面的读数卡里。 */
@Composable
private fun ReadingPanel(state: State<SextantUiState>, visual: @Composable () -> Unit) {
    val category = Category.MOTION.color
    val resources = LocalResources.current
    val south by rememberStructure(state) { state.value.latitude.let { it != null && it < 0f } }
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HeroReading(
            value = { SextantMath.formatLatitude(state.value.latitude) },
            unit = stringResource(if (south) R.string.sextant_unit_south else R.string.sextant_unit_north),
            style = ToolboxTheme.typography.readingPanel,
            modifier = Modifier.spoken(clear = false) {
                val latitude = state.value.latitude
                if (latitude == null) {
                    resources.getString(R.string.sextant_reading_none)
                } else {
                    resources.getString(
                        if (latitude < 0f) R.string.sextant_reading_south else R.string.sextant_reading_north,
                        SextantMath.formatLatitude(latitude),
                    )
                }
            },
        )
        visual()
    }
}

/**
 * 读数卡：仰角、这个纬度离赤道多远，对准太阳时多一格太阳赤纬。点了「对照定位」以后下面再展开一行：
 * 定位给的纬度，以及和算出来的差多少。
 */
@Composable
private fun ReadingCards(frame: SextantUiState, state: State<SextantUiState>) {
    val missing = stringResource(R.string.value_missing)
    val degrees = rememberPhrase(R.string.sextant_degrees)
    val far = rememberPhrase(R.string.sextant_equator_value)
    // 对准太阳时赤纬从右边滑进来，前两张收窄；换回北极星时反过来
    val sunShare = animateFloatAsState(
        if (frame.target == SextantTarget.NOON_SUN) 1f else 0f,
        ToolboxTheme.motion.layoutChange(),
        label = "sextant-declination",
    )
    Column {
        ReadingCardRow(lastShare = { sunShare.value }) {
            ReadingCard(
                label = stringResource(R.string.sextant_altitude),
                value = { state.value.altitude?.let { degrees(SextantMath.formatSigned(it)) } ?: missing },
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.sextant_equator),
                value = { SextantMath.equatorKilometers(state.value.latitude)?.let { far(it.toString()) } ?: missing },
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.sextant_declination),
                value = stringResource(R.string.sextant_degrees, SextantMath.formatSigned(frame.declination)),
                size = ReadingCardSize.Small,
            )
        }
        ExpandingBelow(visible = frame.reference != ReferenceStatus.OFF, gap = ToolboxDimens.GridGap) {
            ReferenceCards(frame, state)
        }
    }
}

/** 对照的一行：定位纬度（还在定位、没拿到时写「—」并说明），和算出来的差多少度、约多少千米。 */
@Composable
private fun ReferenceCards(frame: SextantUiState, state: State<SextantUiState>) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.sextant_reference),
            value = frame.referenceLatitude?.let {
                stringResource(
                    R.string.sextant_latitude_value,
                    SextantMath.formatLatitude(it),
                    stringResource(if (it < 0f) R.string.sextant_unit_south else R.string.sextant_unit_north),
                )
            } ?: missing,
            size = ReadingCardSize.Small,
            caption = when (frame.reference) {
                ReferenceStatus.LOCATING -> stringResource(R.string.sextant_reference_locating)
                ReferenceStatus.FAILED -> stringResource(R.string.sextant_reference_failed)
                else -> null
            },
        )
        DifferenceCard(state)
    }
}

/** 差多少。千米数写在说明的位置，从写着的度数算，两个数一起换；单独一块，变的时候只重组这一张。 */
@Composable
private fun DifferenceCard(state: State<SextantUiState>) {
    val missing = stringResource(R.string.value_missing)
    val degrees = rememberPhrase(R.string.sextant_degrees)
    val written = rememberLiveReading(missing = null, DigitPace.CALM) { state.value.difference?.let(SextantMath::formatMagnitude) }
    val kilometers = if (written.absent) null else written.text().toFloatOrNull()?.let { SextantMath.formatKilometers(SextantMath.kilometers(it)) }
    ReadingCard(
        label = stringResource(R.string.sextant_difference),
        value = { state.value.difference?.let { degrees(SextantMath.formatMagnitude(it)) } ?: missing },
        size = ReadingCardSize.Small,
        caption = kilometers?.let { stringResource(R.string.sextant_km, it) },
    )
}

/**
 * 示意图（306 × 130）：地平线、站在左边的观察点、指向北极星的虚线和仰角的弧。
 * 虚线按真实的仰角画（跟着手机动），星星画在虚线尽头。读屏念一句说明。
 */
@Composable
private fun SkyDiagram(state: State<SextantUiState>) {
    val ink = ToolboxTheme.colors.ink
    val description = stringResource(R.string.sextant_diagram_description)
    val altitude = { state.value.altitude?.takeIf { it.isFinite() } }
    val present by rememberStructure(state) { altitude() != null }
    // 最后一次的仰角，没有读数以后虚线从它转回示意的角度；只在绘制阶段读写，不是状态
    val measured = remember { floatArrayOf(ILLUSTRATIVE_ANGLE) }
    // 第一条读数来时虚线从示意的角度转过去，之后直接跟着读数
    val turn = animateFloatAsState(if (present) 1f else 0f, ToolboxTheme.motion.arrive(), label = "sextant-turn")
    Spacer(
        Modifier
            .fillMaxWidth()
            .aspectRatio(DIAGRAM_WIDTH / DIAGRAM_HEIGHT)
            .semantics { contentDescription = description }
            .liveDrawWithCache {
                val s = size.width / DIAGRAM_WIDTH
                fun p(x: Float, y: Float) = Offset(x * s, y * s)
                val dash = PathEffect.dashPathEffect(floatArrayOf(6f * s, 6f * s))
                val arc = Stroke(width = 2.5f * s, cap = StrokeCap.Round)
                onDrawBehind {
                    altitude()?.let { measured[0] = it }
                    val angle = lerp(ILLUSTRATIVE_ANGLE, measured[0], turn.value).coerceIn(0f, MAX_DRAWN_ANGLE)
                    val radians = Math.toRadians(angle.toDouble())
                    val c = cos(radians).toFloat()
                    val n = sin(radians).toFloat()
                    // 虚线在框里能走多远就走多远
                    val reach = min(
                        if (c > 0f) (STAR_MAX_X - EYE_X) / c else Float.MAX_VALUE,
                        if (n > 0f) (HORIZON_Y - STAR_MIN_Y) / n else Float.MAX_VALUE,
                    )
                    val star = p(EYE_X + reach * c, HORIZON_Y - reach * n)
                    drawLine(ink, p(0f, HORIZON_Y), p(DIAGRAM_WIDTH, HORIZON_Y), 3f * s)
                    drawCircle(ink, radius = 5f * s, center = p(EYE_X, HORIZON_Y))
                    drawLine(ink, p(EYE_X, HORIZON_Y), star, 2.5f * s, StrokeCap.Round, dash)
                    drawArc(
                        color = ink.copy(alpha = ARC_ALPHA),
                        startAngle = -angle,
                        sweepAngle = angle,
                        useCenter = false,
                        topLeft = p(EYE_X - ARC_RADIUS, HORIZON_Y - ARC_RADIUS),
                        size = Size(2f * ARC_RADIUS * s, 2f * ARC_RADIUS * s),
                        style = arc,
                    )
                    // 星星：一个点加四道短芒
                    drawCircle(ink, radius = 4f * s, center = star)
                    val ray = STAR_RAY * s
                    drawLine(ink, star - Offset(ray, 0f), star + Offset(ray, 0f), 2f * s, StrokeCap.Round)
                    drawLine(ink, star - Offset(0f, ray), star + Offset(0f, ray), 2f * s, StrokeCap.Round)
                }
            },
    )
}

private const val NO_PRESS = Long.MIN_VALUE

/** 按下到点击超过这么久（长按）就不按按下时刻算，按现在算。 */
private const val PRESS_MAX_AGE_NANOS = 3_000_000_000L

private val ViewfinderHeight = 220.dp

// 示意图的设计尺寸，绘制时按实际宽度等比缩放
private const val DIAGRAM_WIDTH = 306f
private const val DIAGRAM_HEIGHT = 130f
private const val HORIZON_Y = 118f
private const val EYE_X = 36f
private const val STAR_MAX_X = 276f
private const val STAR_MIN_Y = 16f
private const val STAR_RAY = 9f
private const val ARC_RADIUS = 46f
private const val ARC_ALPHA = 0.45f

/** 还没有读数时虚线画的角度；画的时候不超过 [MAX_DRAWN_ANGLE]。 */
private const val ILLUSTRATIVE_ANGLE = 35f
private const val MAX_DRAWN_ANGLE = 90f

// ── 预览 ──

private val grantedCamera = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted)

@Composable
private fun SextantPreviewFrame(state: SextantUiState, permission: PermissionUiState = grantedCamera, camera: CameraStatus = CameraStatus.Idle) {
    ToolboxTheme(reducedMotion = true) {
        SextantScreen(
            state = rememberUpdatedState(state),
            permission = permission,
            camera = camera,
            onPermissionAction = {},
            onRetry = {},
            onBack = {},
            onPrimary = {},
            onToggleCompare = {},
            onSelectTarget = {},
            onSelectSunSide = {},
        )
    }
}

@Preview(name = "北极星 · 瞄准中", widthDp = 390, heightDp = 900)
@Composable
private fun SextantPolarisPreview() = SextantPreviewFrame(SextantUiState(liveAltitude = 31.4f))

@Preview(name = "北极星 · 等读数", widthDp = 390, heightDp = 900)
@Composable
private fun SextantWaitingPreview() = SextantPreviewFrame(SextantUiState())

@Preview(name = "北极星 · 已记录 · 对照定位 · 360 dp 大字", widthDp = 360, heightDp = 1100, fontScale = 1.3f)
@Composable
private fun SextantComparedPreview() = SextantPreviewFrame(
    SextantUiState(
        liveAltitude = 12f,
        recorded = 31.6f,
        reference = ReferenceStatus.READY,
        referenceLatitude = 31.23f,
    ),
)

@Preview(name = "正午太阳 · 已记录 · 正在定位", widthDp = 390, heightDp = 1100)
@Composable
private fun SextantSunPreview() = SextantPreviewFrame(
    SextantUiState(
        target = SextantTarget.NOON_SUN,
        liveAltitude = 20f,
        recorded = 35.5f,
        declination = -23.3f,
        reference = ReferenceStatus.LOCATING,
    ),
)

@Preview(name = "正午太阳 · 没拿到位置", widthDp = 390, heightDp = 1100)
@Composable
private fun SextantNoLocationPreview() = SextantPreviewFrame(
    SextantUiState(
        target = SextantTarget.NOON_SUN,
        sunSide = SunSide.NORTH,
        liveAltitude = 76.5f,
        declination = 23.4f,
        reference = ReferenceStatus.FAILED,
    ),
)

@Preview(name = "正午太阳 · 没有相机权限", widthDp = 390, heightDp = 844)
@Composable
private fun SextantNoPermissionPreview() = SextantPreviewFrame(
    SextantUiState(target = SextantTarget.NOON_SUN, liveAltitude = 40f, declination = -23.3f),
    permission = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Denied),
)

@Preview(name = "没有传感器", widthDp = 390, heightDp = 844)
@Composable
private fun SextantNoSensorPreview() = SextantPreviewFrame(SextantUiState(sensor = SextantSensor.NONE))
