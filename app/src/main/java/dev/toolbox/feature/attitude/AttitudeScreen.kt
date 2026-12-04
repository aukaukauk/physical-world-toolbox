package dev.toolbox.feature.attitude

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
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
    val state by vm.state.collectAsStateWhenSettled()
    // 地平线每个显示帧都可能变：只把 State 传下去，在绘制阶段读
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
 * @param horizon 地平线用的姿态，每个显示帧都可能不同；只在绘制阶段调用。没有读数时为 null。
 */
@Composable
fun AttitudeScreen(
    state: AttitudeUiState,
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
    val held = state.held
    val canHold = held || state.attitude != null
    ToolScaffold(
        title = stringResource(R.string.tool_attitude),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.attitude_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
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
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.attitude_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.attitude_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.attitude_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(category.container) {
                Text(stringResource(R.string.attitude_no_sensor), style = ToolboxTheme.typography.cardTitle, color = colors.ink)
            }
            return@ToolScaffold
        }
        val a = state.attitude
        val vertical = state.nearVertical
        InstrumentPanel(category.container) {
            Horizon(
                horizon = horizon,
                status = when {
                    a == null -> stringResource(R.string.attitude_waiting)
                    vertical -> stringResource(R.string.attitude_near_vertical)
                    else -> null
                },
                description = if (a == null) {
                    stringResource(R.string.attitude_horizon_description)
                } else {
                    stringResource(R.string.attitude_horizon_description) + " " + stringResource(
                        R.string.attitude_horizon_reading,
                        AttitudeMath.formatAngle(a.pitch),
                        if (vertical) missing else AttitudeMath.formatAngle(a.roll),
                    )
                },
            )
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.attitude_pitch),
                value = a?.let { AttitudeMath.formatAngle(it.pitch) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.attitude_roll),
                value = a?.takeUnless { vertical }?.let { AttitudeMath.formatAngle(it.roll) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.attitude_heading),
                value = a?.heading?.let(AttitudeMath::formatHeading) ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        NoteBar(text = stringResource(R.string.attitude_reference), label = stringResource(R.string.ui_note_reference))
    }
}

/**
 * 人工地平线：深色地面、白色天空，按横滚反向转、按俯仰上下移（每度 4 dp），中间固定一个分类色的「飞机」。
 * 姿态在绘制阶段读取，每帧只重画，不重组。尺寸按原型：高 300、圆角 26，横条 140 × 6，圆点直径 18。
 */
@Composable
private fun Horizon(horizon: () -> Attitude?, status: String?, description: String) {
    val colors = ToolboxTheme.colors
    val accent = Category.MOTION.color.container
    Box(
        Modifier
            .fillMaxWidth()
            .height(300.dp)
            .clip(ToolboxTheme.shapes.viewfinder)
            .background(colors.inkFill),
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = description },
        ) {
            val c = center
            val a = horizon()
            if (a != null) {
                val perDegree = 4.dp.toPx()
                val shift = a.pitch * perDegree
                // 天空是地平线以上的一大块：边长取对角线加上平移量，转到任何角度都盖得住
                val reach = hypot(size.width, size.height) + abs(shift)
                rotate(-a.roll, pivot = c) {
                    val line = c.y + shift
                    drawRect(colors.card, topLeft = Offset(c.x - reach, line - reach * 2), size = Size(reach * 2, reach * 2))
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
        if (status != null) {
            StatusChip(
                text = status,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(14.dp),
                containerColor = accent,
                contentColor = colors.ink,
            )
        }
    }
}

// ── 预览 ──

@Composable
private fun AttitudePreviewFrame(state: AttitudeUiState, horizon: Attitude?) {
    ToolboxTheme(reducedMotion = true) {
        AttitudeScreen(state, horizon = { horizon }, onBack = {}, onToggleHold = {}, onRawData = {})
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
