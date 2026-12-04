package dev.toolbox.feature.gmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberTrajectoryValue
import java.util.Locale

/** G 值仪表入口。签名固定，导航图直接调用。 */
@Composable
fun GMeterRoute(nav: AppNavigator) {
    val vm = appViewModel { GMeterViewModel(it.sources, records = { it.records }, appScope = it.appScope) }
    val state by vm.state.collectAsStateWhenSettled()
    // 小球的轨迹每秒换 60 次，位置每个显示帧都变：只把 State 传下去，在绘制阶段读
    val trajectory = vm.ball.collectAsStateWhenSettled()
    val ball = rememberTrajectoryValue { trajectory.value }
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（加速度计这时也注销了）
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_g_meter)
    GMeterScreen(
        state = state,
        ball = { ball.value },
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onResetPeak = vm::resetPeak,
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/**
 * G 值仪表页面（无状态）。
 *
 * @param ball 小球位置（g，x 右、y 上），每个显示帧都可能不同；只在绘制阶段调用。没有读数时为 null。
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun GMeterScreen(
    state: GMeterUiState,
    ball: () -> Pair<Float, Float>?,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onResetPeak: () -> Unit,
    modifier: Modifier = Modifier,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val missing = stringResource(R.string.value_missing)
    val rangeG = state.rangeG
    ToolScaffold(
        title = stringResource(R.string.tool_g_meter),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.gmeter_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                enabled = state.available,
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(R.string.gmeter_reset_peak),
                        onClick = onResetPeak,
                        enabled = state.available,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.gmeter_info_title),
                closeContentDescription = stringResource(R.string.gmeter_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.gmeter_info_what)),
                    InfoSheetRow(
                        stringResource(R.string.ui_info_range),
                        if (rangeG != null) {
                            stringResource(R.string.gmeter_info_range, formatRange(rangeG))
                        } else {
                            stringResource(R.string.gmeter_info_range_unknown)
                        },
                    ),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.gmeter_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.gmeter_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(category.container) {
                Text(stringResource(R.string.gmeter_no_sensor), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
            }
            return@ToolScaffold
        }
        GPanel(total = state.total, peak = state.peak, ball = ball)
        val axes = state.axes
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.gmeter_longitudinal),
                value = axes?.let { GMeterMath.format(it.y) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.gmeter_lateral),
                value = axes?.let { GMeterMath.format(it.x) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.gmeter_vertical),
                value = axes?.let { GMeterMath.format(it.z) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        NoteBar(text = stringResource(R.string.gmeter_reference), label = stringResource(R.string.ui_note_reference))
    }
}

/** 主读数区：峰值标签、圈的说明、合成值大字、小球。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GPanel(total: Float?, peak: GPeak, ball: () -> Pair<Float, Float>?) {
    val category = Category.MOTION.color
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = SpaceBetweenMinGap,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(stringResource(R.string.gmeter_peak, peak.maxG?.let(GMeterMath::format) ?: missing))
            if (peak.saturated) {
                StatusChip(stringResource(R.string.gmeter_saturated), tone = ChipTone.Alert)
            } else {
                Text(
                    text = stringResource(R.string.gmeter_rings),
                    style = typography.sectionLabel,
                    color = category.onContainerSecondary,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
        }
        val totalText = total?.let(GMeterMath::format) ?: missing
        val description = stringResource(R.string.gmeter_total_description, totalText)
        HeroReading(
            value = totalText,
            unit = stringResource(R.string.gmeter_unit),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        GBall(ball)
    }
}

/**
 * 两圈参考环（内圈 0.5 g、外圈 1 g）、十字线和小球。小球位置每帧直接画平滑后的值，在绘制阶段读取，不引起重组。
 * 尺寸按原型：外圈直径 150、内圈 76、线宽 3、小球直径 24。
 */
@Composable
private fun GBall(ball: () -> Pair<Float, Float>?) {
    val ink = ToolboxTheme.colors.ink
    val description = stringResource(R.string.gmeter_ball_description)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(150.dp)
            .semantics { contentDescription = description },
    ) {
        val c = center
        val perG = 75.dp.toPx()
        val line = 3.dp.toPx()
        val guide = ink.copy(alpha = 0.25f)
        drawCircle(guide, radius = perG - line / 2, center = c, style = Stroke(line))
        drawCircle(guide, radius = 38.dp.toPx() - line / 2, center = c, style = Stroke(line))
        drawRect(guide, topLeft = Offset(c.x - perG, c.y - line / 2), size = Size(perG * 2, line))
        drawRect(guide, topLeft = Offset(c.x - line / 2, c.y - perG), size = Size(line, perG * 2))
        val (x, y) = ball() ?: return@Canvas
        drawCircle(ink, radius = 12.dp.toPx(), center = Offset(c.x + x * perG, c.y - y * perG))
    }
}

/** 一行放得下时两端对齐、间距至少 8 dp；放不下时换行，换下去的那项靠左。 */
private val SpaceBetweenMinGap = object : Arrangement.Horizontal {
    override val spacing = 8.dp

    override fun Density.arrange(totalSize: Int, sizes: IntArray, layoutDirection: LayoutDirection, outPositions: IntArray) =
        with(Arrangement.SpaceBetween) { arrange(totalSize, sizes, layoutDirection, outPositions) }
}

/** 量程（g）：整数显示整数，否则一位小数。 */
private fun formatRange(g: Float): String {
    val rounded = Math.round(g * 10f) / 10f
    return if (rounded % 1f == 0f) rounded.toInt().toString() else String.format(Locale.ROOT, "%.1f", rounded)
}

// ── 预览 ──

@Composable
private fun GMeterPreviewFrame(
    state: GMeterUiState,
    ball: Pair<Float, Float>?,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        GMeterScreen(state, ball = { ball }, onBack = {}, onRecord = {}, onResetPeak = {}, recording = recording)
    }
}

@Preview(name = "手持晃动", widthDp = 390, heightDp = 844)
@Composable
private fun GMeterLivePreview() = GMeterPreviewFrame(
    GMeterUiState(axes = GVector(0.21f, -0.28f, 1.02f), total = 1.08f, peak = GPeak(1.42f), rangeG = 8f),
    0.21f to -0.28f,
)

@Preview(name = "顶到量程 · 录制中 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun GMeterSaturatedPreview() = GMeterPreviewFrame(
    GMeterUiState(
        axes = GVector(0.02f, 0.01f, 0.99f),
        total = 0.99f,
        peak = GPeak(7.86f, saturated = true),
        rangeG = 8f,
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
