package dev.toolbox.feature.laserdistance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.FullContent
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.GraphicPanel
import dev.toolbox.ui.components.HoldButton
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.ReasonPanel
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolInfo
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.fullUnitStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.rememberArrival
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.still
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberTrajectoryValue
import kotlinx.coroutines.flow.map

/** 激光测距入口。签名固定，导航图直接调用。 */
@Composable
fun LaserDistanceRoute(nav: AppNavigator) {
    val vm = appViewModel { container ->
        val sensor = container.hardware.tof?.let { container.sources.sensor(it.key) }
        LaserDistanceViewModel(sensor?.readings?.map { it.values })
    }
    // 距离每秒变很多次：只把 State 传下去，写数字的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
    val trajectory = vm.distance.collectAsStateWhenSettled()
    val live = rememberTrajectoryValue { trajectory.value }
    val measuring by rememberStructure(state) { state.value.run { liveMm != null && !held } }
    KeepScreenOn(measuring)
    LaserDistanceScreen(
        state = state,
        liveMm = { live.value },
        onBack = nav::back,
        onToggleHold = vm::toggleHold,
        onResetShortest = vm::resetShortest,
    )
}

/** [LaserDistanceUiState] 里决定版式的部分，变了才重组；距离由写它的地方自己读。三个读数各有各的单位。 */
private data class LaserFrame(
    val available: Boolean,
    val held: Boolean,
    val present: Boolean,
    val lost: Boolean,
    val hasShortest: Boolean,
    val distanceUnit: Int,
    val shortestUnit: Int,
    val spotUnit: Int,
) {
    constructor(s: LaserDistanceUiState) : this(
        available = s.available,
        held = s.held,
        present = s.distanceMm != null,
        lost = s.distanceMm == null && s.signal == LaserSignal.LOST,
        hasShortest = s.shortestMm != null,
        distanceUnit = unitOf(s.distanceMm),
        shortestUnit = unitOf(s.shortestMm),
        spotUnit = unitOf(s.spotMm),
    )
}

/**
 * 激光测距页面（无状态）。
 *
 * @param state 距离在写数字的地方才读，页面本身只看 [LaserFrame] 里的那些。
 * @param liveMm 平滑后的距离，每个显示帧都可能变；只在绘制阶段调用（刻度上的游标）。
 */
@Composable
fun LaserDistanceScreen(
    state: State<LaserDistanceUiState>,
    liveMm: () -> Float?,
    onBack: () -> Unit,
    onToggleHold: () -> Unit,
    onResetShortest: () -> Unit,
    modifier: Modifier = Modifier,
    fullscreen: Boolean = false,
) {
    val full = rememberFullPanel(initial = fullscreen)
    val category = Category.LIGHT_COLOR.color
    val resources = LocalResources.current
    val frame by rememberStructure(state) { LaserFrame(state.value) }
    val position = { state.value.heldMm ?: liveMm() }
    val description = {
        val now = state.value
        val distance = now.distanceMm
        when {
            distance != null -> resources.getString(
                R.string.laserdistance_description,
                TofMath.format(distance),
                resources.getString(unitOf(distance)),
            )
            now.signal == LaserSignal.LOST -> resources.getString(R.string.laserdistance_lost)
            else -> resources.getString(R.string.laserdistance_none)
        }
    }
    val sentence = if (frame.lost) stringResource(R.string.laserdistance_lost) else null
    ToolScaffold(
        title = stringResource(R.string.tool_laser_distance),
        onBack = onBack,
        modifier = modifier,
        info = ToolInfo(
            Category.LIGHT_COLOR,
            R.string.laserdistance_info_what,
            R.string.laserdistance_info_principle,
            R.string.laserdistance_info_usage,
        ),
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = frame.held,
        bottomBar = {
            ToolActionRow(
                primary = {
                    HoldButton(frame.held, onToggleHold, category.container, enabled = frame.present)
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(R.string.laserdistance_reset_shortest),
                        onClick = onResetShortest,
                        enabled = frame.hasShortest && !frame.held,
                    )
                },
            )
        },
        overlay = {
            FullPanelLayer(full, category.container, available = frame.available, keepScreenOn = !frame.held) {
                FullContent(Modifier.spoken(text = description)) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        FadingReading(
                            value = { state.value.distanceMm?.let(TofMath::format) },
                            unit = stringResource(frame.distanceUnit),
                            style = fullReadingStyle(200.dp),
                            unitStyle = fullUnitStyle(),
                            sentence = sentence,
                            sentenceScale = FULL_SENTENCE_SCALE,
                        )
                    }
                    DistanceScale(position, present = frame.present, full = true)
                }
            }
        },
    ) {
        if (!frame.available) {
            ReasonPanel(stringResource(R.string.laserdistance_no_sensor), category.container)
            return@ToolScaffold
        }
        val shown = full.still(state)
        GraphicPanel(
            containerColor = category.container,
            value = { shown.value.distanceMm?.let(TofMath::format) },
            unit = stringResource(frame.distanceUnit),
            description = description,
            modifier = Modifier.opensFull(full, ToolboxTheme.shapes.panel, category.container),
            sentence = sentence,
            // 刻度左右留了 28、底下留了 30 以上，画不到圆角上
            clipContent = false,
        ) {
            // 全屏盖住时停在最后的位置
            DistanceScale({ if (full.covered) null else position() }, present = frame.present)
        }
        ReadingCardRow {
            ReadingTile(
                label = stringResource(R.string.laserdistance_shortest),
                value = { state.value.shortestMm?.let(TofMath::format) },
                unit = stringResource(frame.shortestUnit),
            )
            ReadingTile(
                label = stringResource(R.string.laserdistance_spot),
                value = { state.value.spotMm?.let(TofMath::format) },
                unit = stringResource(frame.spotUnit),
            )
        }
    }
}

/** 这个距离写什么单位（字符串资源）；还没有读数时先按近的算。 */
private fun unitOf(mm: Float?): Int =
    if (mm == null || TofMath.usesCentimeters(mm)) R.string.laserdistance_unit_cm else R.string.laserdistance_unit_m

/** 0–3 m 的刻度：深色填到当前距离，末端是游标。位置在绘制阶段读，没有读数时淡出，停在最后的位置。[full] 是全屏里那条，整条放大、两头贴边。 */
@Composable
private fun DistanceScale(positionMm: () -> Float?, present: Boolean, full: Boolean = false) {
    if (full) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density * FULL_SCALE, fontScale = 1f)) {
            DistanceScale(positionMm, present, inset = CursorRadius, height = FullScaleHeight)
        }
    } else {
        DistanceScale(positionMm, present, inset = ScaleInset, height = ScaleHeight)
    }
}

@Composable
private fun DistanceScale(positionMm: () -> Float?, present: Boolean, inset: Dp, height: Dp) {
    val colors = ToolboxTheme.colors
    val presence = rememberPresence(present)
    val arrival = rememberArrival(present)
    val measurer = rememberTextMeasurer()
    val axis = ToolboxTheme.typography.numericAxis.copy(color = colors.ink)
    val labels = remember(measurer, axis) { (0..SCALE_METERS).map { measurer.measure("$it", axis) } }
    // 最后画过的位置；只在绘制阶段读写，不是状态
    val last = remember { floatArrayOf(0f) }
    Box(Modifier.fillMaxWidth().height(height)) {
        Canvas(Modifier.fillMaxSize()) {
            val left = inset.toPx()
            val width = size.width - 2 * left
            val railY = RailY.toPx()
            drawLine(colors.card.copy(alpha = RAIL_ALPHA), Offset(left, railY), Offset(left + width, railY), RailWidth.toPx(), StrokeCap.Round)

            val tickTop = railY + 26.dp.toPx()
            for (i in 0..SCALE_METERS * TICKS_PER_METER) {
                val x = left + width * i / (SCALE_METERS * TICKS_PER_METER)
                val length = when {
                    i % TICKS_PER_METER == 0 -> 18.dp
                    i % (TICKS_PER_METER / 2) == 0 -> 11.dp
                    else -> 6.dp
                }
                drawLine(colors.ink, Offset(x, tickTop), Offset(x, tickTop + length.toPx()), 2.dp.toPx(), StrokeCap.Round)
            }
            labels.forEachIndexed { i, label ->
                drawText(label, topLeft = Offset(left + width * i / SCALE_METERS - label.size.width / 2f, tickTop + 24.dp.toPx()))
            }
        }
        // 跟着距离动的只有上面这一条，碰不到下面的刻度和数字：单独一张，动的时候只重画它
        LiveCanvas(Modifier.fillMaxWidth().height(RailY + CursorRadius)) {
            val left = inset.toPx()
            val width = size.width - 2 * left
            val railY = RailY.toPx()
            positionMm()?.let { last[0] = TofMath.scalePosition(it) }
            val end = Offset(left + width * last[0] * arrival.value, railY)
            val alpha = presence.value
            drawLine(colors.ink, Offset(left, railY), end, RailWidth.toPx(), StrokeCap.Round, alpha = alpha)
            drawCircle(colors.ink, CursorRadius.toPx(), end, alpha = alpha)
            drawCircle(colors.card, 8.dp.toPx(), end, alpha = alpha)
        }
    }
}

private val ScaleHeight = 132.dp

/** 全屏里底下不留边。 */
private val FullScaleHeight = 104.dp
private const val FULL_SCALE = 1.5f
private const val FULL_SENTENCE_SCALE = 0.32f

/** 刻度两头留的边，和那条粗线的高度、粗细，游标多大。 */
private val ScaleInset = 28.dp
private val RailY = 34.dp
private val RailWidth = 14.dp
private val CursorRadius = 15.dp
private const val SCALE_METERS = (TofMath.SCALE_MAX_MM / 1000f).toInt()
private const val TICKS_PER_METER = 10
private const val RAIL_ALPHA = 0.6f

// ── 预览 ──

@Composable
private fun LaserPreviewFrame(state: LaserDistanceUiState, fullscreen: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        LaserDistanceScreen(
            state = rememberUpdatedState(state),
            liveMm = { state.liveMm },
            onBack = {},
            onToggleHold = {},
            onResetShortest = {},
            fullscreen = fullscreen,
        )
    }
}

@Preview(name = "远处", widthDp = 390, heightDp = 844)
@Composable
private fun LaserFarPreview() =
    LaserPreviewFrame(LaserDistanceUiState(signal = LaserSignal.OK, liveMm = 2327f, shortestMm = 2261f))

@Preview(name = "已锁定 · 近处", widthDp = 390, heightDp = 844)
@Composable
private fun LaserHeldPreview() =
    LaserPreviewFrame(LaserDistanceUiState(signal = LaserSignal.OK, liveMm = 1500f, heldMm = 684f, shortestMm = 663f))

@Preview(name = "全屏", widthDp = 390, heightDp = 844)
@Composable
private fun LaserFullPreview() =
    LaserPreviewFrame(LaserDistanceUiState(signal = LaserSignal.OK, liveMm = 1684f, shortestMm = 663f), fullscreen = true)

@Preview(name = "全屏 · 测不到", widthDp = 390, heightDp = 844)
@Composable
private fun LaserFullLostPreview() = LaserPreviewFrame(LaserDistanceUiState(signal = LaserSignal.LOST), fullscreen = true)

@Preview(name = "等读数", widthDp = 390, heightDp = 844)
@Composable
private fun LaserWaitingPreview() = LaserPreviewFrame(LaserDistanceUiState())

@Preview(name = "测不到", widthDp = 390, heightDp = 844)
@Composable
private fun LaserLostPreview() = LaserPreviewFrame(LaserDistanceUiState(signal = LaserSignal.LOST, shortestMm = 2261f))

@Preview(name = "没有传感器", widthDp = 390, heightDp = 844)
@Composable
private fun LaserNoSensorPreview() = LaserPreviewFrame(LaserDistanceUiState(available = false))

@Preview(name = "360 dp 大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun LaserNarrowPreview() =
    LaserPreviewFrame(LaserDistanceUiState(signal = LaserSignal.OK, liveMm = 684f, shortestMm = 663f))
