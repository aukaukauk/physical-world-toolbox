package dev.toolbox.feature.attitude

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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberArrival
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.theme.SmoothCornerCovers
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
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
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    val held by rememberStructure(state) { state.value.held }
    val available by rememberStructure(state) { state.value.available }
    val present by rememberStructure(state) { state.value.attitude != null }
    val canHold = held || present
    ToolScaffold(
        title = stringResource(R.string.tool_attitude),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.attitude_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = held,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (held) R.string.attitude_held else R.string.attitude_hold),
                        onClick = onToggleHold,
                        modifier = Modifier.fillMaxWidth(),
                        active = held,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = canHold,
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.attitude_info_title),
                closeContentDescription = stringResource(R.string.attitude_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.attitude_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.attitude_reference)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.attitude_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.attitude_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.attitude_info_failure)),
                ),
            )
        },
    ) {
        if (!available) {
            InstrumentPanel(category.container) {
                Text(stringResource(R.string.attitude_no_sensor), style = ToolboxTheme.typography.cardTitle, color = colors.ink)
            }
            return@ToolScaffold
        }
        // 接近竖直时横滚没有意义，写「—」
        val pitch = { state.value.attitude?.let { AttitudeMath.formatAngle(it.pitch) } ?: missing }
        val roll = { state.value.run { attitude?.takeUnless { nearVertical } }?.let { AttitudeMath.formatAngle(it.roll) } ?: missing }
        val resources = LocalResources.current
        InstrumentPanel(category.container) {
            Horizon(
                horizon = horizon,
                live = present,
                // 等待读数、接近竖直时都不另外提示：下面三格已经显示「—」，原因写在说明卡里
                description = {
                    val what = resources.getString(R.string.attitude_horizon_description)
                    if (state.value.attitude == null) what else what + " " + resources.getString(R.string.attitude_horizon_reading, pitch(), roll())
                },
            )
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

/**
 * 人工地平线：深色地面、白色天空，按横滚反向转、按俯仰上下移（每度 4 dp），中间固定一个分类色的「飞机」。
 * 地平线上下每 10° 一道俯仰刻度，跟着地平线一起转、一起移。
 * 姿态在绘制阶段读取，每帧只重画，不重组。还没有读数时整块是深色，[live] 变成 true 时天空淡入。尺寸：高 [HorizonHeight]、圆角 26，横条 140 × 6，圆点直径 18。
 */
@Composable
private fun Horizon(horizon: () -> Attitude?, live: Boolean, description: () -> String) {
    val presence = rememberPresence(live)
    val arrival = rememberArrival(live)
    // 最后的姿态，淡出时还画成那样；只在绘制阶段读写，不是状态
    val last = remember { arrayOfNulls<Attitude>(1) }
    val colors = ToolboxTheme.colors
    val accent = Category.MOTION.color.container
    val measurer = rememberTextMeasurer()
    val labelStyle = ToolboxTheme.typography.numericAxis
    // 刻度上的数字只有三种，量一次
    val labels = remember(measurer, labelStyle) { LadderDegrees.map { measurer.measure(it.toString(), labelStyle) } }
    // 天空和地面铺满到四个角，画完用面板的底色把角盖圆
    val corners = remember { SmoothCornerCovers() }
    val shape = ToolboxTheme.shapes.viewfinder
    LiveCanvas(
        Modifier
            .fillMaxWidth()
            .height(HorizonHeight)
            .spoken(clear = false, text = description),
    ) {
        clipRect {
            val c = center
            drawRect(colors.inkFill)
            // 从放平的样子转到位
            val part = arrival.value
            val a = (horizon()?.also { last[0] = it } ?: last[0])?.let { if (part == 1f) it else it.copy(pitch = it.pitch * part, roll = it.roll * part) }
            val alpha = presence.value
            if (a != null) {
                val perDegree = AttitudeMath.HORIZON_DP_PER_DEGREE.dp.toPx()
                val shift = a.pitch * perDegree
                // 天空是地平线以上的一大块：边长取对角线加上平移量，转到任何角度都盖得住
                val reach = hypot(size.width, size.height) + abs(shift)
                rotate(-a.roll, pivot = c) {
                    val line = c.y + shift
                    drawRect(colors.card, topLeft = Offset(c.x - reach, line - reach * 2), size = Size(reach * 2, reach * 2), alpha = alpha)
                    // 俯仰刻度：天空里用深色，地面里用浅色
                    val half = 28.dp.toPx()
                    val stroke = 2.dp.toPx()
                    val gap = 8.dp.toPx()
                    LadderDegrees.forEachIndexed { i, degrees ->
                        val label = labels[i]
                        for (side in intArrayOf(-1, 1)) {
                            val y = line + side * degrees * perDegree
                            val color = (if (side < 0) colors.ink else colors.card).copy(alpha = 0.35f * alpha)
                            drawRect(color, topLeft = Offset(c.x - half, y - stroke / 2), size = Size(half * 2, stroke))
                            drawText(label, color = color, topLeft = Offset(c.x + half + gap, y - label.size.height / 2f))
                        }
                    }
                }
            }
            val bar = Size(140.dp.toPx(), 6.dp.toPx())
            drawRoundRect(
                accent,
                topLeft = Offset(c.x - bar.width / 2, c.y - bar.height / 2),
                size = bar,
                cornerRadius = CornerRadius(bar.height / 2),
            )
            drawCircle(accent, radius = 9.dp.toPx(), center = c)
        }
        corners.draw(this, shape, accent)
    }
}

private val HorizonHeight = 340.dp

/** 俯仰刻度画在地平线上下各这几度。 */
private val LadderDegrees = intArrayOf(10, 20, 30)

// ── 预览 ──

@Composable
private fun AttitudePreviewFrame(state: AttitudeUiState, horizon: Attitude?) {
    ToolboxTheme(reducedMotion = true) {
        AttitudeScreen(rememberUpdatedState(state), horizon = { horizon }, onBack = {}, onToggleHold = {}, onRawData = {})
    }
}

private val previewAttitude = Attitude(pitch = 6.3f, roll = -12.4f, heading = 247f)

@Preview(name = "实时", widthDp = 390, heightDp = 844)
@Composable
private fun AttitudeLivePreview() = AttitudePreviewFrame(AttitudeUiState(attitude = previewAttitude), previewAttitude)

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
