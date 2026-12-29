package dev.toolbox.feature.laserdistance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.GraphicPanel
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberArrival
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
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
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val resources = LocalResources.current
    val frame by rememberStructure(state) { LaserFrame(state.value) }
    ToolScaffold(
        title = stringResource(R.string.tool_laser_distance),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.laserdistance_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = frame.held,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (frame.held) R.string.laserdistance_resume else R.string.laserdistance_hold),
                        onClick = onToggleHold,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = frame.present,
                    )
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
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.laserdistance_info_title),
                closeContentDescription = stringResource(R.string.laserdistance_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.laserdistance_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.laserdistance_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.laserdistance_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.laserdistance_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.laserdistance_info_failure)),
                ),
            )
        },
    ) {
        if (!frame.available) {
            InstrumentPanel(containerColor = category.container) {
                Text(
                    stringResource(R.string.laserdistance_no_sensor),
                    style = ToolboxTheme.typography.cardTitle,
                    color = ToolboxTheme.colors.ink,
                )
            }
            return@ToolScaffold
        }
        GraphicPanel(
            containerColor = category.container,
            value = { state.value.distanceMm?.let(TofMath::format) },
            unit = stringResource(frame.distanceUnit),
            description = {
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
            },
            sentence = if (frame.lost) stringResource(R.string.laserdistance_lost) else null,
            // 刻度左右留了 28、底下留了 30 以上，画不到圆角上
            clipContent = false,
        ) {
            DistanceScale(positionMm = { state.value.heldMm ?: liveMm() }, present = frame.present)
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

/** 0–3 m 的刻度：深色填到当前距离，末端是游标。位置在绘制阶段读，没有读数时淡出，停在最后的位置。 */
@Composable
private fun DistanceScale(positionMm: () -> Float?, present: Boolean) {
    val colors = ToolboxTheme.colors
    val presence = rememberPresence(present)
    val arrival = rememberArrival(present)
    val measurer = rememberTextMeasurer()
    val axis = ToolboxTheme.typography.numericAxis.copy(color = colors.ink)
    val labels = remember(measurer, axis) { (0..SCALE_METERS).map { measurer.measure("$it", axis) } }
    // 最后画过的位置；只在绘制阶段读写，不是状态
    val last = remember { floatArrayOf(0f) }
    Box(Modifier.fillMaxWidth().height(ScaleHeight)) {
        Canvas(Modifier.fillMaxSize()) {
            val left = ScaleInset.toPx()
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
            val left = ScaleInset.toPx()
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
private fun LaserPreviewFrame(state: LaserDistanceUiState) {
    ToolboxTheme(reducedMotion = true) {
        LaserDistanceScreen(
            state = rememberUpdatedState(state),
            liveMm = { state.liveMm },
            onBack = {},
            onToggleHold = {},
            onResetShortest = {},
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
