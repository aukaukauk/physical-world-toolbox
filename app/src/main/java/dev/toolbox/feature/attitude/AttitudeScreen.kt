package dev.toolbox.feature.attitude

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FullDial
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.HoldButton
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ReasonPanel
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolInfo
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.rememberArrival
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberPacedText
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.theme.SmoothCornerCovers
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.clipRounded
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberTrajectoryValue
import kotlin.math.abs
import kotlin.math.hypot

/** 姿态仪入口。签名固定，导航图直接调用。 */
@Composable
fun AttitudeRoute(nav: AppNavigator) {
    val vm = appViewModel { AttitudeViewModel(it.sources) }
    // 读数每秒变几十次：只把 State 传下去，写数字的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
    // 地平线每个显示帧都可能变，在绘制阶段读
    val trajectory = vm.horizon.collectAsStateWhenSettled()
    val horizon = rememberTrajectoryValue { trajectory.value }
    AttitudeScreen(
        state = state,
        horizon = { horizon.value },
        onBack = nav::back,
        onToggleHold = vm::toggleHold,
        onRawData = { nav.openDataSource(DataSourceId.ROTATION_VECTOR) },
    )
}

/**
 * 姿态仪页面（无状态）。
 *
 * @param state 读数在写数字的地方才读，页面本身只看有没有读数、锁没锁定。
 * @param horizon 地平线用的姿态，每个显示帧都可能不同；只在绘制阶段调用。没有读数时为 null。
 */
@Composable
fun AttitudeScreen(
    state: State<AttitudeUiState>,
    horizon: () -> Attitude?,
    onBack: () -> Unit,
    onToggleHold: () -> Unit,
    onRawData: () -> Unit,
    modifier: Modifier = Modifier,
    fullscreen: Boolean = false,
) {
    val category = Category.MOTION.color
    val full = rememberFullPanel(initial = fullscreen)
    val missing = stringResource(R.string.value_missing)
    val held by rememberStructure(state) { state.value.held }
    val available by rememberStructure(state) { state.value.available }
    val present by rememberStructure(state) { state.value.attitude != null }
    val canHold = held || present
    // 接近竖直时横滚没有意义，写「—」
    val pitch = { state.value.attitude?.let { AttitudeMath.formatAngle(it.pitch) } ?: missing }
    val roll = { state.value.run { attitude?.takeUnless { nearVertical } }?.let { AttitudeMath.formatAngle(it.roll) } ?: missing }
    val resources = LocalResources.current
    // 等待读数、接近竖直时都不另外提示：下面三格已经显示「—」
    val description = {
        val what = resources.getString(R.string.attitude_horizon_description)
        if (state.value.attitude == null) what else what + " " + resources.getString(R.string.attitude_horizon_reading, pitch(), roll())
    }
    ToolScaffold(
        title = stringResource(R.string.tool_attitude),
        onBack = onBack,
        modifier = modifier,
        info = ToolInfo(Category.MOTION, R.string.attitude_info_what, R.string.attitude_info_principle, R.string.attitude_info_usage),
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = held,
        bottomBar = {
            ToolActionRow(
                primary = {
                    HoldButton(held, onToggleHold, category.container, enabled = canHold)
                },
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            FullPanelLayer(full, category.container, available = present, keepScreenOn = !held, carried = true) {
                HorizonFull(full, horizon, pitch, roll, description)
            }
        },
    ) {
        if (!available) {
            ReasonPanel(stringResource(R.string.attitude_no_sensor), category.container)
            return@ToolScaffold
        }
        InstrumentPanel(
            category.container,
            Modifier.opensFull(full, ToolboxTheme.shapes.panel, category.container, enabled = present),
        ) {
            // 全屏盖住时这里不画，停在最后的姿态
            Horizon({ if (full.covered) null else horizon() }, live = present, description)
        }
        ReadingCardRow {
            ReadingCard(stringResource(R.string.attitude_pitch), pitch, size = ReadingCardSize.Small)
            ReadingCard(stringResource(R.string.attitude_roll), roll, size = ReadingCardSize.Small)
            ReadingCard(
                label = stringResource(R.string.attitude_heading),
                value = { state.value.attitude?.heading?.let(AttitudeMath::formatHeading) ?: missing },
                size = ReadingCardSize.Small,
            )
        }
    }
}

/** 页面上的地平线，高 [HorizonHeight]、圆角 26。还没有读数时整块是深色，[live] 变成 true 时天空淡入。 */
@Composable
private fun Horizon(horizon: () -> Attitude?, live: Boolean, description: () -> String) {
    val presence = rememberPresence(live)
    val arrival = rememberArrival(live)
    // 最后的姿态，淡出时还画成那样；只在绘制阶段读写，不是状态
    val last = remember { arrayOfNulls<Attitude>(1) }
    val paint = rememberHorizonPaint(ToolboxTheme.typography.numericAxis)
    // 天空和地面铺满到四个角，画完用面板的底色把角盖圆
    val corners = remember { SmoothCornerCovers() }
    val shape = ToolboxTheme.shapes.viewfinder
    LiveCanvas(
        Modifier
            .fillMaxWidth()
            .height(HorizonHeight)
            .spoken(clear = false, text = description),
    ) {
        // 从放平的样子转到位
        val part = arrival.value
        val a = (horizon()?.also { last[0] = it } ?: last[0])?.let { if (part == 1f) it else it.copy(pitch = it.pitch * part, roll = it.roll * part) }
        clipRect { drawHorizon(paint, a, presence.value, scale = 1f) }
        corners.draw(this, shape, paint.accent)
    }
}

/**
 * 全屏：地平线从面板里长大，铺满整块屏幕，俯仰和横滚写在下面。内容不横过来，横滚要和手机真的往哪边歪对得上。
 * 数字压着天空的部分是深色，压着地面的部分是浅色。
 */
@Composable
private fun HorizonFull(full: FullPanel, horizon: () -> Attitude?, pitch: () -> String, roll: () -> String, description: () -> String) {
    var layer by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val last = remember { arrayOfNulls<Attitude>(1) }
    val pose = { horizon()?.also { last[0] = it } ?: last[0] }
    val paint = rememberHorizonPaint(ToolboxTheme.typography.readingInline)
    val outline = remember { SmoothRoundRectPath() }
    val shape = ToolboxTheme.shapes.viewfinder
    Box(Modifier.fillMaxSize().onPlaced { layer = it }) {
        LiveCanvas(Modifier.fillMaxSize().spoken(clear = false, text = description), bleed = 0.dp) {
            val attitude = pose()
            if (full.isFull) {
                drawHorizon(paint, attitude, 1f, FULL_SCALE)
                return@LiveCanvas
            }
            // 面板四周的留白一路收到没有，圆角从里面那块的走到此刻的框的
            val grown = full.grown
            val frame = full.frame(layer, size)
            val area = frame.deflate(ToolboxDimens.PanelPadding.toPx() * (1f - grown))
            val corner = lerp(shape.topStart.toPx(area.size, this), full.radius(this, layer, frame.size, size), grown)
            inset(area.left, area.top, size.width - area.right, size.height - area.bottom) {
                clipRounded(outline, area.size, corner, shape.smoothing) { drawHorizon(paint, attitude, 1f, lerp(1f, FULL_SCALE, grown)) }
            }
        }
        val colors = ToolboxTheme.colors
        listOf(colors.ink to true, colors.card to false).forEach { (color, sky) ->
            FullDial(
                Modifier
                    .clearAndSetSemantics { }
                    .graphicsLayer { alpha = ((full.grown - 0.5f) * 2f).coerceIn(0f, 1f) }
                    .drawWithContent {
                        val a = pose() ?: return@drawWithContent
                        val line = center.y + a.pitch * AttitudeMath.HORIZON_DP_PER_DEGREE.dp.toPx() * FULL_SCALE
                        val reach = size.maxDimension * 2f
                        withTransform({
                            rotate(-a.roll, center)
                            // 天空在地平线上面，地面在下面
                            if (sky) clipRect(-reach, minOf(line, 0f) - reach, reach, line) else clipRect(-reach, line, reach, maxOf(line, 0f) + reach)
                            rotate(a.roll, center)
                        }) { this@drawWithContent.drawContent() }
                    },
                below = {
                    Row(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Angle(R.string.attitude_pitch, pitch, color, Modifier.weight(1f))
                        Angle(R.string.attitude_roll, roll, color, Modifier.weight(1f))
                    }
                },
            ) {}
        }
    }
}

/** 全屏下面的一个角度：名称和大数字。 */
@Composable
private fun Angle(@StringRes label: Int, value: () -> String, color: Color, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(label), style = ToolboxTheme.typography.cardTitle, color = color)
        NumericText(rememberPacedText(DigitPace.MAIN, value), style = fullReadingStyle(50.dp), color = color, textAlign = TextAlign.Center)
    }
}

/** 画地平线要用的颜色和量好的刻度数。 */
private class HorizonPaint(val sky: Color, val ground: Color, val ink: Color, val accent: Color, val labels: List<TextLayoutResult>)

@Composable
private fun rememberHorizonPaint(labelStyle: TextStyle): HorizonPaint {
    val colors = ToolboxTheme.colors
    val accent = Category.MOTION.color.container
    val measurer = rememberTextMeasurer()
    // 刻度上的数字只有三种，量一次
    return remember(colors, accent, measurer, labelStyle) {
        HorizonPaint(colors.card, colors.inkFill, colors.ink, accent, LadderDegrees.map { measurer.measure(it.toString(), labelStyle) })
    }
}

/**
 * 人工地平线，画满整块画布：深色地面、白色天空，按横滚反向转、按俯仰上下移，中间固定一个分类色的「飞机」（横条 140 × 6，圆点直径 18）。
 * 地平线上下每 10° 一道俯仰刻度，跟着地平线一起转、一起移，离中心远了淡掉，不和全屏下面的数字叠在一起。
 *
 * @param alpha 天空多浓，还没有读数时为 0。
 * @param scale 整个图形放大几倍，1 时俯仰每度 4 dp。
 */
private fun DrawScope.drawHorizon(paint: HorizonPaint, attitude: Attitude?, alpha: Float, scale: Float) {
    fun Dp.scaled() = toPx() * scale
    val c = center
    drawRect(paint.ground)
    if (attitude != null) {
        val perDegree = AttitudeMath.HORIZON_DP_PER_DEGREE.dp.scaled()
        val shift = attitude.pitch * perDegree
        // 天空是地平线以上的一大块：边长取对角线加上平移量，转到任何角度都盖得住
        val reach = hypot(size.width, size.height) + abs(shift)
        rotate(-attitude.roll, pivot = c) {
            val line = c.y + shift
            drawRect(paint.sky, topLeft = Offset(c.x - reach, line - reach * 2), size = Size(reach * 2, reach * 2), alpha = alpha)
            // 俯仰刻度：天空里用深色，地面里用浅色
            val half = 28.dp.scaled()
            val stroke = 2.dp.scaled()
            val gap = 8.dp.scaled()
            LadderDegrees.forEachIndexed { i, degrees ->
                val label = paint.labels[i]
                for (side in intArrayOf(-1, 1)) {
                    val y = line + side * degrees * perDegree
                    val near = ((LadderEnd.toPx() - abs(y - c.y)) / LadderFade.toPx()).coerceIn(0f, 1f)
                    if (near == 0f) continue
                    val color = (if (side < 0) paint.ink else paint.sky).copy(alpha = 0.35f * alpha * near)
                    drawRect(color, topLeft = Offset(c.x - half, y - stroke / 2), size = Size(half * 2, stroke))
                    drawText(label, color = color, topLeft = Offset(c.x + half + gap, y - label.size.height / 2f))
                }
            }
        }
    }
    val bar = Size(140.dp.scaled(), 6.dp.scaled())
    drawRoundRect(
        paint.accent,
        topLeft = Offset(c.x - bar.width / 2, c.y - bar.height / 2),
        size = bar,
        cornerRadius = CornerRadius(bar.height / 2),
    )
    drawCircle(paint.accent, radius = 9.dp.scaled(), center = c)
}

/** 全屏时图形放大几倍。 */
private const val FULL_SCALE = 1.5f

/** 刻度离中心这么远就看不见了，从差 [LadderFade] 时开始淡。页面上的画布一半高 170，碰不到。 */
private val LadderEnd = 230.dp
private val LadderFade = 40.dp

private val HorizonHeight = 340.dp

/** 俯仰刻度画在地平线上下各这几度。 */
private val LadderDegrees = intArrayOf(10, 20, 30)

// ── 预览 ──

@Composable
private fun AttitudePreviewFrame(state: AttitudeUiState, horizon: Attitude?, fullscreen: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        AttitudeScreen(rememberUpdatedState(state), horizon = { horizon }, onBack = {}, onToggleHold = {}, onRawData = {}, fullscreen = fullscreen)
    }
}

private val previewAttitude = Attitude(pitch = 6.3f, roll = -12.4f, heading = 247f)

@Preview(name = "实时", widthDp = 390, heightDp = 844)
@Composable
private fun AttitudeLivePreview() = AttitudePreviewFrame(AttitudeUiState(attitude = previewAttitude), previewAttitude)

@Preview(name = "全屏", widthDp = 390, heightDp = 844)
@Composable
private fun AttitudeFullPreview() = AttitudePreviewFrame(AttitudeUiState(attitude = previewAttitude), previewAttitude, fullscreen = true)

@Preview(name = "全屏 · 地平线穿过数字", widthDp = 390, heightDp = 844)
@Composable
private fun AttitudeFullCrossingPreview() {
    val a = Attitude(pitch = 46.8f, roll = -14f, heading = 90f)
    AttitudePreviewFrame(AttitudeUiState(attitude = a), a, fullscreen = true)
}

@Preview(name = "全屏 · 两个长数字", widthDp = 390, heightDp = 844)
@Composable
private fun AttitudeFullLongPreview() {
    val a = Attitude(pitch = -28.8f, roll = -168.8f, heading = 90f)
    AttitudePreviewFrame(AttitudeUiState(attitude = a), a, fullscreen = true)
}

@Preview(name = "已锁定 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun AttitudeHeldPreview() =
    AttitudePreviewFrame(AttitudeUiState(attitude = previewAttitude, held = true), previewAttitude)

@Preview(name = "接近竖直", widthDp = 390, heightDp = 844)
@Composable
private fun AttitudeVerticalPreview() {
    val a = Attitude(pitch = 84.2f, roll = 3f, heading = null)
    AttitudePreviewFrame(AttitudeUiState(attitude = a), a)
}

@Preview(name = "等待读数", widthDp = 390, heightDp = 844)
@Composable
private fun AttitudeWaitingPreview() = AttitudePreviewFrame(AttitudeUiState(), null)

@Preview(name = "没有旋转向量", widthDp = 390, heightDp = 844)
@Composable
private fun AttitudeNoSensorPreview() = AttitudePreviewFrame(AttitudeUiState(available = false), null)
