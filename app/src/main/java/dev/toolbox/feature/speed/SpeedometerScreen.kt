package dev.toolbox.feature.speed

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.max

/** 速度表入口。签名固定，导航图直接调用。 */
@Composable
fun SpeedometerRoute(nav: AppNavigator) {
    val vm = appViewModel {
        SpeedometerViewModel(
            location = it.sources.location,
            pressure = it.sources.sensor(DataSourceId.PRESSURE),
            gnssPresent = it.hardware.has(Hardware.GNSS),
            records = { it.records },
            appScope = it.appScope,
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（定位这时也关了）
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_speedometer)
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    SpeedometerScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onSelectUnit = vm::selectUnit,
        onRecord = { vm.toggleRecording(toolName) },
        onReset = vm::reset,
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/**
 * 速度表页面（无状态）。
 *
 * 录制固定按 m/s 记速度，切换显示单位不影响录下的数，所以录制中单位照常可以切换。
 *
 * @param onRecord 录制按钮：没在录就开始，在录就停止。没有卫星定位硬件、没有权限时不能开始。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun SpeedometerScreen(
    state: SpeedometerUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onSelectUnit: (SpeedUnit) -> Unit,
    onRecord: () -> Unit,
    onReset: () -> Unit,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    val unitLabel = stringResource(unitLabel(state.unit))
    val ready = state.gnssPresent && permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_speedometer),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.speed_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                enabled = ready,
                secondary = { SecondaryActionButton(stringResource(R.string.speed_reset), onClick = onReset) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.speed_info_title),
                closeContentDescription = stringResource(R.string.speed_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.speed_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.speed_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.speed_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.speed_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.speed_reference)),
                ),
            )
        },
    ) {
        // 没有硬件 / 权限提示 / 速度表之间换：新的盖在旧的上面淡入，高度平滑过渡；只按种类换，每秒的定位不触发。
        // 权限提示带着当时的权限状态，退场的那一份照旧画退场前的样子
        val panel = when {
            !state.gnssPresent -> SpeedPanelKind.NO_GNSS
            !permission.isReady -> SpeedPanelKind.PROMPT
            else -> SpeedPanelKind.GAUGE
        }
        PanelSwap(target = panel to permission, key = { it.first }) { (shown, shownPermission) ->
            when (shown) {
                SpeedPanelKind.NO_GNSS -> InstrumentPanel(containerColor = category.container) {
                    Text(stringResource(R.string.speed_no_gnss), style = ToolboxTheme.typography.cardTitle, color = colors.ink)
                }
                SpeedPanelKind.PROMPT -> PermissionPrompt(
                    state = shownPermission,
                    rationale = stringResource(R.string.speed_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                SpeedPanelKind.GAUGE -> SpeedPanel(state, unitLabel)
            }
        }
        fun inUnit(mps: Double?): String = mps?.takeIf { ready }?.let { SpeedMath.format(state.unit.fromMetersPerSecond(it)) } ?: missing
        ReadingCardRow {
            ReadingCard(stringResource(R.string.speed_max), inUnit(state.maxMps), size = ReadingCardSize.Small, caption = unitLabel)
            ReadingCard(stringResource(R.string.speed_avg), inUnit(state.avgMps), size = ReadingCardSize.Small, caption = unitLabel)
        }
        ReadingCardRow {
            // 系统给的速度精度：读数低于它时，可能只是静止时的漂移
            ReadingCard(
                label = stringResource(R.string.speed_accuracy),
                value = state.speedAccuracyMps?.takeIf { ready }
                    ?.let { SpeedMath.format(state.unit.fromMetersPerSecond(it)) }
                    ?.let { stringResource(R.string.speed_accuracy_value, it) }
                    ?: missing,
                size = ReadingCardSize.Small,
                caption = unitLabel,
            )
            // 垂直速度来自气压计，固定用 m/s；没有气压计时一直是「—」
            ReadingCard(
                label = stringResource(R.string.speed_vertical),
                value = state.verticalMps?.let(SpeedMath::formatVertical) ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.speed_unit_ms),
            )
        }
        // 三个单位自己说得清，不写标题；名称只读给读屏听
        ControlCard(description = stringResource(R.string.speed_unit_title)) {
            OptionGroup(
                labels = SpeedUnit.entries.map { stringResource(unitLabel(it)) },
                selectedIndex = state.unit.ordinal,
                onSelect = { onSelectUnit(SpeedUnit.entries[it]) },
            )
        }
    }
}

/** 主读数区放什么。 */
private enum class SpeedPanelKind { NO_GNSS, PROMPT, GAUGE }

/** 主读数区：只有弧形表和读数。没有新鲜定位（还在搜索、信号断了、这次定位没给速度）时读数是「—」，弧不画。 */
@Composable
private fun SpeedPanel(state: SpeedometerUiState, unitLabel: String) {
    val category = Category.POSITION.color
    val missing = stringResource(R.string.value_missing)
    val scale = SpeedMath.formatScale(state.unit.fromMetersPerSecond(state.fullScaleKmh / SpeedUnit.KMH.perMeterPerSecond))
    InstrumentPanel(containerColor = category.container) {
        val speed = state.speedMps
        val value = speed?.let { SpeedMath.format(state.unit.fromMetersPerSecond(it)) } ?: missing
        val fraction = speed?.let { SpeedMath.fraction(it * SpeedUnit.KMH.perMeterPerSecond, state.fullScaleKmh) }
        SpeedGauge(
            fraction = fraction,
            value = value,
            unit = unitLabel,
            scale = scale,
            description = stringResource(R.string.speed_gauge_description, value, unitLabel, scale),
        )
    }
}

/**
 * 弧形速度表（设计稿 230 × 230，半径 95、线宽 16，从左下 150° 顺时针扫 240°）。
 * 指针每秒随定位跳一次，用 130 ms 的读数过渡（不回弹）接上；弧长在绘制阶段读，不重组。
 * 弧的两端下面标 0 和满刻度 [scale]，是表盘的一部分；弧口下面那截空白不占高度。
 */
@Composable
private fun SpeedGauge(fraction: Float?, value: String, unit: String, scale: String, description: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val secondary = Category.POSITION.color.onContainerSecondary
    val sweep = animateFloatAsState(fraction ?: 0f, ToolboxTheme.motion.readingSettle(), label = "speed-arc")
    val visible = fraction != null
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // 里面仍按 230 高排（数字对着圆心），对外少报弧口下面的一截
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val trim = GAUGE_BOTTOM_TRIM.roundToPx()
                layout(placeable.width, (placeable.height - trim).coerceAtLeast(0)) { placeable.place(0, 0) }
            }
            .height(GAUGE_SIZE)
            .clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        // 弧在读数过渡中每帧重画：线样、外接框只跟尺寸有关，放进绘制缓存，不每帧新建 Stroke
        Spacer(
            Modifier
                .size(GAUGE_SIZE)
                .drawWithCache {
                    val stroke = Stroke(width = 16.dp.toPx(), cap = StrokeCap.Round)
                    val r = size.minDimension * GAUGE_RADIUS_FRACTION
                    val c = size.center
                    val topLeft = Offset(c.x - r, c.y - r)
                    val arc = Size(r * 2, r * 2)
                    onDrawBehind {
                        drawArc(colors.scaleTrack, START_DEGREES, SWEEP_DEGREES, false, topLeft, arc, style = stroke)
                        if (visible) {
                            drawArc(colors.ink, START_DEGREES, max(1f, SWEEP_DEGREES * sweep.value), false, topLeft, arc, style = stroke)
                        }
                    }
                },
        )
        // 数字限制在弧的内圈里（内半径 87，留点边），三四位数时自动缩小，不压到弧上
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .padding(top = 10.dp)
                .width(GAUGE_TEXT_WIDTH),
        ) {
            NumericText(
                value,
                style = typography.readingPanelCompact,
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(unit, style = typography.unitMedium, color = colors.ink)
        }
        // 刻度数：各自对着弧的一端
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = GAUGE_BOTTOM_TRIM)
                .width(GAUGE_LABEL_SPAN),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(Modifier.width(GAUGE_LABEL_WIDTH), contentAlignment = Alignment.Center) {
                NumericText(stringResource(R.string.speed_scale_zero), style = typography.numericAxis, color = secondary)
            }
            Box(Modifier.width(GAUGE_LABEL_WIDTH), contentAlignment = Alignment.Center) {
                NumericText(scale, style = typography.numericAxis, color = secondary)
            }
        }
    }
}

private val GAUGE_SIZE = 230.dp
private val GAUGE_TEXT_WIDTH = 150.dp

/** 弧的两端在圆心下方 47.5（加半个线宽到 170.5），刻度数写在它下面；再往下的 30 不占高度。 */
private val GAUGE_BOTTOM_TRIM = 30.dp

/** 两个刻度数各占 60 宽、居中对着弧的两端（两端相距 164）。 */
private val GAUGE_LABEL_WIDTH = 60.dp
private val GAUGE_LABEL_SPAN = 224.dp
private const val GAUGE_RADIUS_FRACTION = 95f / 230f
private const val START_DEGREES = 150f
private const val SWEEP_DEGREES = 240f

private fun unitLabel(unit: SpeedUnit): Int = when (unit) {
    SpeedUnit.KMH -> R.string.speed_unit_kmh
    SpeedUnit.MS -> R.string.speed_unit_ms
    SpeedUnit.MPH -> R.string.speed_unit_mph
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

@Composable
private fun SpeedPreview(
    state: SpeedometerUiState,
    permission: PermissionUiState = granted,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        SpeedometerScreen(state, permission, {}, {}, {}, {}, {}, recording = recording)
    }
}

@Preview(name = "速度表 · 行驶中", widthDp = 390, heightDp = 1000)
@Composable
private fun SpeedDrivingPreview() = SpeedPreview(
    SpeedometerUiState(
        speedMps = 11.8, speedAccuracyMps = 0.3, hasFix = true, maxMps = 16.2, avgMps = 10.5, verticalMps = 0.2,
    ),
)

@Preview(name = "速度表 · 静止 · m/s · 录制中 · 360 dp 大字", widthDp = 360, heightDp = 1100, fontScale = 1.3f)
@Composable
private fun SpeedDriftPreview() = SpeedPreview(
    SpeedometerUiState(
        speedMps = 0.2, speedAccuracyMps = 0.5, hasFix = true, maxMps = 0.6, avgMps = 0.1, verticalMps = -0.04,
        unit = SpeedUnit.MS,
    ),
    recording = RecorderState.Recording("p", 95_000_000_000, 95, 7_168),
)

@Preview(name = "速度表 · 搜索中 · 没有气压计", widthDp = 390, heightDp = 1000)
@Composable
private fun SpeedSearchingPreview() = SpeedPreview(SpeedometerUiState(barometerPresent = false))

@Preview(name = "速度表 · 未授权", widthDp = 390, heightDp = 1000)
@Composable
private fun SpeedPermissionPreview() = SpeedPreview(
    SpeedometerUiState(verticalMps = 0.0),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)
