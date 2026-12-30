package dev.toolbox.feature.speed

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.FullContent
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.TickStrip
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.drawDialTick
import dev.toolbox.ui.components.drawPositionMark
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.fullUnitStyle
import dev.toolbox.ui.components.liveDrawWithCache
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.pointOnDial
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 速度表入口。签名固定，导航图直接调用。 */
@Composable
fun SpeedometerRoute(nav: AppNavigator) {
    val vm = recordingViewModel {
        SpeedometerViewModel(
            location = it.sources.location,
            pressure = it.sources.sensor(DataSourceId.PRESSURE),
            gnssPresent = it.hardware.has(Hardware.GNSS),
            records = { it.records },
            appScope = it.appScope,
            options = it.options.of(ToolId.SPEEDOMETER),
        )
    }
    val state = vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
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
 * @param state 垂直速度由写它的那一格自己读，别的跟着定位走，一秒一次。
 * @param onRecord 录制按钮：没在录就开始，在录就停止。没有卫星定位硬件、没有权限时不能开始。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 * @param fullscreen 一开始就全屏，预览用。
 */
@Composable
fun SpeedometerScreen(
    state: State<SpeedometerUiState>,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onSelectUnit: (SpeedUnit) -> Unit,
    onRecord: () -> Unit,
    onReset: () -> Unit,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
    fullscreen: Boolean = false,
) {
    val full = rememberFullPanel(initial = fullscreen)
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    // 除了垂直速度（跟着气压计，一秒最多变十次）和没写出来的「断了几秒」
    val calm by rememberStructure(state) { state.value.copy(verticalMps = null, lostSeconds = 0) }
    val unitLabel = stringResource(unitLabel(calm.unit))
    val ready = calm.gnssPresent && permission.isReady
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
                title = stringResource(R.string.tool_speedometer),
                what = stringResource(if (calm.barometerPresent) R.string.speed_info_what else R.string.speed_info_what_flat),
                principle = stringResource(if (calm.barometerPresent) R.string.speed_info_principle else R.string.speed_info_principle_flat),
                usage = stringResource(R.string.speed_info_usage),
            )
            FullPanelLayer(full, category.container, available = ready) { SpeedFull(calm, unitLabel) }
        },
    ) {
        // 没有硬件 / 权限提示 / 速度表之间换：新的盖在旧的上面淡入，高度平滑过渡；只按种类换，每秒的定位不触发。
        // 权限提示带着当时的权限状态，退场的那一份照旧画退场前的样子
        val panel = when {
            !calm.gnssPresent -> SpeedPanelKind.NO_GNSS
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
                SpeedPanelKind.GAUGE -> SpeedPanel(calm, unitLabel, full)
            }
        }
        // 三个单位自己说得清，不写标题；名称只读给读屏听
        val unitTitle = stringResource(R.string.speed_unit_title)
        SegmentedToggle(
            labels = SpeedUnit.entries.map { stringResource(unitLabel(it)) },
            selectedIndex = calm.unit.ordinal,
            onSelect = { onSelectUnit(SpeedUnit.entries[it]) },
            modifier = Modifier.semantics { contentDescription = unitTitle },
        )
        fun inUnit(mps: Double?): String? = mps?.takeIf { ready }?.let { SpeedMath.format(calm.unit.fromMetersPerSecond(it)) }
        ReadingCardRow {
            ReadingTile(stringResource(R.string.speed_max), inUnit(calm.maxMps), unitLabel)
            ReadingTile(stringResource(R.string.speed_avg), inUnit(calm.avgMps), unitLabel)
        }
        ReadingCardRow {
            // 垂直速度来自气压计，固定用 m/s；没有气压计时一直是「—」
            ReadingTile(
                label = stringResource(R.string.speed_vertical),
                value = { state.value.verticalMps?.let(SpeedMath::formatVertical) },
                unit = stringResource(R.string.speed_unit_ms),
            )
            // 系统给的速度精度：读数低于它时，可能只是静止时的漂移
            ReadingTile(
                label = stringResource(R.string.speed_accuracy),
                value = inUnit(calm.speedAccuracyMps)?.let { stringResource(R.string.speed_accuracy_value, it) },
                unit = unitLabel,
            )
        }
    }
}

/** 主读数区放什么。 */
private enum class SpeedPanelKind { NO_GNSS, PROMPT, GAUGE }

/**
 * 主读数区：从左下到右下的一圈刻度，走过的变深，圆点停在现在的速度，中间是读数和单位。
 * 圆点每秒随定位跳一次，用不回弹的弹簧接上，看着是连着走的，过渡时只重画表盘；换单位、满刻度变大时也这样转过去。
 * 没有新鲜定位（还在搜索、信号断了、这次定位没给速度）时圆点和深色刻度淡出，读数等久了才写「—」。
 */
@Composable
private fun SpeedPanel(state: SpeedometerUiState, unitLabel: String, full: FullPanel) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val speed = state.speedMps?.let(state.unit::fromMetersPerSecond)
    val value = speed?.let(SpeedMath::format)
    val fullScale = state.fullScale
    val fraction = rememberSpeedFraction(speed, fullScale)
    val presence = rememberPresence(speed != null)
    val measurer = rememberTextMeasurer()
    val labelStyle = typography.readingInline.copy(color = colors.ink)
    val description = speedDescription(value, unitLabel, fullScale)
    InstrumentStage(
        containerColor = Category.POSITION.color.container,
        modifier = Modifier
            .opensFull(full, ToolboxTheme.shapes.stage, Category.POSITION.color.container)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        Spacer(
            Modifier
                .fillMaxSize()
                .liveDrawWithCache {
                    val s = size.minDimension / 350f
                    // 弧口朝下，下面空着一截：圆心往下挪一点，整圈看起来才居中
                    val c = Offset(size.width / 2, size.height / 2 + DIAL_DROP * s)
                    val section = fullScale / SpeedMath.DIAL_SECTIONS
                    val labels = List(SpeedMath.DIAL_SECTIONS + 1) { measurer.measure((it * section).toString(), labelStyle) }
                    onDrawBehind {
                        val shown = presence.value
                        val at = fraction.value * TICKS
                        for (i in 0..TICKS) {
                            val degrees = START_DEGREES + i * SWEEP_DEGREES / TICKS
                            val lit = (at - i + 1).coerceIn(0f, 1f) * shown
                            val big = i % (TICKS / SpeedMath.DIAL_SECTIONS) == 0
                            drawDialTick(colors, c, TICK_OUTER * s, (if (big) 22 else 14) * s, degrees, lit, s)
                            if (big) {
                                val label = labels[i * SpeedMath.DIAL_SECTIONS / TICKS]
                                val p = pointOnDial(c, LABEL_RADIUS * s, degrees)
                                drawText(
                                    label,
                                    topLeft = Offset(p.x - label.size.width / 2f, p.y - label.size.height / 2f),
                                    alpha = FAINT_LABEL_ALPHA + (1f - FAINT_LABEL_ALPHA) * lit,
                                )
                            }
                        }
                        if (shown > 0f) {
                            drawPositionMark(colors, pointOnDial(c, MARK_RADIUS * s, START_DEGREES + SWEEP_DEGREES * fraction.value), MARK_SCALE, shown)
                        }
                    }
                },
        )
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(top = 44.dp).width(NUMBER_WIDTH),
        ) {
            FadingReading(value, null, typography.readingDial, typography.unitMedium)
            // 和圆点一起出现，没有读数时不单独留着单位
            Text(unitLabel, style = typography.unitMedium, color = colors.ink, modifier = Modifier.graphicsLayer { alpha = presence.value })
        }
    }
}

/** 走到满刻度的几成。没有读数、正在淡出的时候停在最后一次的位置。 */
@Composable
private fun rememberSpeedFraction(speed: Double?, fullScale: Int): State<Float> = animateFloatAsState(
    SpeedMath.fraction(rememberLastNonNull(speed) ?: 0.0, fullScale),
    ToolboxTheme.motion.readingSettle(),
    label = "speed-dial",
)

@Composable
private fun speedDescription(value: String?, unitLabel: String, fullScale: Int): String = stringResource(
    R.string.speed_gauge_description,
    value ?: stringResource(R.string.value_missing),
    unitLabel,
    fullScale.toString(),
)

/** 横过来的大图：铺满的读数，表盘拉直成下面一排刻度。 */
@Composable
private fun SpeedFull(state: SpeedometerUiState, unitLabel: String) {
    val speed = state.speedMps?.let(state.unit::fromMetersPerSecond)
    val value = speed?.let(SpeedMath::format)
    val fullScale = state.fullScale
    val fraction = rememberSpeedFraction(speed, fullScale)
    val presence = rememberPresence(speed != null)
    val description = speedDescription(value, unitLabel, fullScale)
    FullContent(Modifier.clearAndSetSemantics { contentDescription = description }) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            FadingReading(value, unitLabel, fullReadingStyle(220.dp), fullUnitStyle())
        }
        TickStrip(
            ticks = TICKS,
            at = { fraction.value * TICKS },
            shown = { presence.value },
            labels = remember(fullScale) { List(SpeedMath.DIAL_SECTIONS + 1) { (it * fullScale / SpeedMath.DIAL_SECTIONS).toString() } },
            labelColor = Category.POSITION.color.onContainerSecondary,
        )
    }
}

/** 数字限制在刻度数里面，三四位数时自动缩小，不压到刻度数上。 */
private val NUMBER_WIDTH = 176.dp

// 表盘的尺寸按直径 350 的设计图算
private const val TICKS = 60
private const val START_DEGREES = 150f
private const val SWEEP_DEGREES = 240f
private const val DIAL_DROP = 28f
private const val TICK_OUTER = 156f
private const val MARK_RADIUS = 149f
private const val MARK_SCALE = 1.15f
private const val LABEL_RADIUS = 114f
private const val FAINT_LABEL_ALPHA = 0.55f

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
    fullscreen: Boolean = false,
) {
    ToolboxTheme(reducedMotion = true) {
        SpeedometerScreen(rememberUpdatedState(state), permission, {}, {}, {}, {}, {}, recording = recording, fullscreen = fullscreen)
    }
}

@Preview(name = "速度表 · 行驶中", widthDp = 390, heightDp = 1000)
@Composable
private fun SpeedDrivingPreview() = SpeedPreview(
    SpeedometerUiState(
        speedMps = 11.8, speedAccuracyMps = 0.3, hasFix = true, maxMps = 16.2, avgMps = 10.5, verticalMps = 0.2,
    ),
)

@Preview(name = "速度表 · 全屏", widthDp = 390, heightDp = 844)
@Composable
private fun SpeedFullPreview() = SpeedPreview(
    SpeedometerUiState(speedMps = 11.8, speedAccuracyMps = 0.3, hasFix = true, maxMps = 16.2, avgMps = 10.5, verticalMps = 0.2),
    fullscreen = true,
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
