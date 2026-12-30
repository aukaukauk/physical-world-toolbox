package dev.toolbox.feature.gmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.FullDial
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ReasonPanel
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolInfo
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.fullUnitStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.physicalToSideways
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

/** G 值仪表入口。签名固定，导航图直接调用。 */
@Composable
fun GMeterRoute(nav: AppNavigator) {
    val vm = recordingViewModel { GMeterViewModel(it.sources, records = { it.records }, appScope = it.appScope) }
    // 读数每秒变几十次：只把 State 传下去，写数字的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
    // 小球的轨迹每秒换 60 次，位置每个显示帧都变：只把 State 传下去，在绘制阶段读
    val trajectory = vm.ball.collectAsStateWhenSettled()
    val ball = rememberTrajectoryValue { trajectory.value }
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val toolName = stringResource(R.string.tool_g_meter)
    GMeterScreen(
        state = state,
        ball = { ball.value },
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { nav.openDataSource(DataSourceId.ACCELEROMETER) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/** [GMeterUiState] 里决定版式的部分，变了才重组；读数由写它们的地方自己读。 */
private data class GMeterFrame(
    val available: Boolean,
    /** 有读数了。 */
    val present: Boolean,
)

/**
 * G 值仪表页面（无状态）。
 *
 * @param state 读数在写数字的地方才读，页面本身只看 [GMeterFrame] 里的那些。
 * @param ball 小球位置（g，x 右、y 上），每个显示帧都可能不同；只在绘制阶段调用。没有读数时为 null。
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun GMeterScreen(
    state: State<GMeterUiState>,
    ball: () -> Pair<Float, Float>?,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    modifier: Modifier = Modifier,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
    fullscreen: Boolean = false,
) {
    val category = Category.MOTION.color
    val full = rememberFullPanel(initial = fullscreen)
    val frame by rememberStructure(state) { state.value.run { GMeterFrame(available, present = total != null) } }
    ToolScaffold(
        title = stringResource(R.string.tool_g_meter),
        onBack = onBack,
        modifier = modifier,
        info = ToolInfo(Category.MOTION, R.string.gmeter_info_what, R.string.gmeter_info_principle, R.string.gmeter_info_usage),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                enabled = frame.available,
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(R.string.action_raw_data),
                        onClick = onRawData,
                        enabled = frame.available,
                    )
                },
            )
        },
        overlay = {
            FullPanelLayer(full, category.container, available = frame.available) {
                FullDial(
                    // 表盘横过来还是同一个圆，小球照样按手机真的往哪边加速走
                    dial = {
                        // 窗口本来就是横的时候内容不转
                        val turned = LocalWindowInfo.current.containerSize.run { width < height }
                        BigDial({ ball()?.let { (x, y) -> if (turned) physicalToSideways(x, y) else x to y } }, live = frame.present, Modifier, ToolboxTheme.typography.readingInline)
                    },
                    reading = { TotalReading(state, fullReadingStyle(140.dp), fullUnitStyle()) },
                )
            }
        },
    ) {
        if (!frame.available) {
            ReasonPanel(stringResource(R.string.gmeter_no_sensor), category.container)
            return@ToolScaffold
        }
        val shown = full.still(state)
        // 全屏盖住时这里不画，小球停在原处
        DialPanel(
            shown,
            frame.present,
            ball = { if (full.covered) null else ball() },
            Modifier.opensFull(full, ToolboxTheme.shapes.panel, category.container, enabled = frame.available),
        )
        AxisCards(shown)
    }
}

/** 三个方向各一张小卡。 */
@Composable
private fun AxisCards(state: State<GMeterUiState>) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.gmeter_longitudinal),
            value = { state.value.axes?.let { GMeterMath.format(it.y) } ?: missing },
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.gmeter_lateral),
            value = { state.value.axes?.let { GMeterMath.format(it.x) } ?: missing },
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.gmeter_vertical),
            value = { state.value.axes?.let { GMeterMath.format(it.z) } ?: missing },
            size = ReadingCardSize.Small,
        )
    }
}

/** 主读数区：左上角合成值，下面是大表盘。 */
@Composable
private fun DialPanel(state: State<GMeterUiState>, present: Boolean, ball: () -> Pair<Float, Float>?, modifier: Modifier) {
    val typography = ToolboxTheme.typography
    InstrumentPanel(Category.MOTION.color.container, modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TotalReading(state, typography.readingPanelCompact, typography.unitLarge, Modifier.fillMaxWidth())
        BigDial(ball, live = present, Modifier.align(Alignment.CenterHorizontally).widthIn(max = DialMaxSize), typography.numericAxis)
    }
}

/** 合成值，读屏念整句。 */
@Composable
private fun TotalReading(state: State<GMeterUiState>, style: TextStyle, unitStyle: TextStyle, modifier: Modifier = Modifier) {
    val resources = LocalResources.current
    val total = { state.value.total?.let(GMeterMath::format) }
    FadingReading(
        value = total,
        unit = stringResource(R.string.gmeter_unit),
        style = style,
        unitStyle = unitStyle,
        modifier = modifier.spoken {
            total()?.let { resources.getString(R.string.gmeter_total_description, it) }
                ?: resources.getString(R.string.gmeter_collecting)
        },
    )
}

/**
 * 大表盘：内圈 0.5 g、外圈 1 g，圈上直接标数；小球在绘制阶段读位置，不引起重组，[live] 变成 true（有读数）时淡入。
 * 正方形，占满给它的宽度，球跟着放大。圈上的数用 [labelStyle]。
 */
@Composable
private fun BigDial(ball: () -> Pair<Float, Float>?, live: Boolean, modifier: Modifier, labelStyle: TextStyle) {
    val presence = rememberPresence(live)
    val arrival = rememberArrival(live)
    // 小球最后的位置，淡出时还画在那里；只在绘制阶段读写，不是状态
    val last = remember { arrayOf(0f to 0f) }
    val ink = ToolboxTheme.colors.ink
    val secondary = Category.MOTION.color.onContainerSecondary
    val description = stringResource(R.string.gmeter_ball_description)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .aspectRatio(1f),
    ) {
        val ballRadius = maxWidth * BALL_SHARE
        val radius = maxWidth / 2 - ballRadius
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = description },
        ) {
            val c = center
            val perG = radius.toPx()
            val line = 3.dp.toPx()
            val guide = ink.copy(alpha = 0.25f)
            drawCircle(guide, radius = perG - line / 2, center = c, style = Stroke(line))
            drawCircle(guide, radius = perG / 2 - line / 2, center = c, style = Stroke(line))
            drawRect(guide, topLeft = Offset(c.x - perG, c.y - line / 2), size = Size(perG * 2, line))
            drawRect(guide, topLeft = Offset(c.x - line / 2, c.y - perG), size = Size(line, perG * 2))
        }
        // 圈和十字不动，只有小球单独重画
        LiveCanvas(Modifier.fillMaxSize()) {
            // 从正中走到位
            val perG = radius.toPx() * arrival.value
            val (x, y) = ball()?.also { last[0] = it } ?: last[0]
            drawCircle(ink, radius = ballRadius.toPx(), center = Offset(center.x + x * perG, center.y - y * perG), alpha = presence.value)
        }
        // 圈上的刻度数：写在竖线右边、圈的下沿
        Text(
            stringResource(R.string.gmeter_scale_half),
            style = labelStyle,
            color = secondary,
            modifier = Modifier
                .offset(x = maxWidth / 2 + 8.dp, y = maxWidth / 2 - radius / 2 + 6.dp)
                .clearAndSetSemantics {},
        )
        Text(
            stringResource(R.string.gmeter_scale_one),
            style = labelStyle,
            color = secondary,
            modifier = Modifier
                .offset(x = maxWidth / 2 + 8.dp, y = maxWidth / 2 - radius + 6.dp)
                .clearAndSetSemantics {},
        )
    }
}

private val DialMaxSize = 300.dp

/** 小球的半径是表盘宽度的几成：表盘最宽时 14 dp。 */
private const val BALL_SHARE = 14f / 300f

// ── 预览 ──

@Composable
private fun GMeterPreviewFrame(
    state: GMeterUiState,
    ball: Pair<Float, Float>?,
    recording: RecorderState = RecorderState.Idle,
    fullscreen: Boolean = false,
) {
    ToolboxTheme(reducedMotion = true) {
        GMeterScreen(
            rememberUpdatedState(state), ball = { ball }, onBack = {}, onRecord = {}, onRawData = {}, recording = recording,
            fullscreen = fullscreen,
        )
    }
}

private val liveState = GMeterUiState(axes = GVector(0.21f, -0.28f, 1.02f), total = 1.08f)

@Preview(name = "手持晃动", widthDp = 390, heightDp = 844)
@Composable
private fun GMeterLivePreview() = GMeterPreviewFrame(liveState, 0.21f to -0.28f)

@Preview(name = "全屏", widthDp = 390, heightDp = 844)
@Composable
private fun GMeterFullPreview() = GMeterPreviewFrame(liveState, 0.21f to -0.28f, fullscreen = true)

@Preview(name = "录制中 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun GMeterRecordingPreview() = GMeterPreviewFrame(
    GMeterUiState(
        axes = GVector(0.02f, 0.01f, 0.99f),
        total = 0.99f,
    ),
    0.02f to 0.01f,
    recording = RecorderState.Recording("p", 42_000_000_000, 2_520, 98_304),
)

@Preview(name = "等待读数", widthDp = 390, heightDp = 844)
@Composable
private fun GMeterWaitingPreview() = GMeterPreviewFrame(GMeterUiState(), null)

@Preview(name = "没有加速度计", widthDp = 390, heightDp = 844)
@Composable
private fun GMeterNoSensorPreview() = GMeterPreviewFrame(GMeterUiState(available = false), null)

