package dev.toolbox.feature.steps

import android.hardware.Sensor
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.util.Locale
import kotlin.math.roundToInt

/** 计步入口。签名固定，导航图直接调用。 */
@Composable
fun PedometerRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel { c ->
        // 步伐检测没有对应的 DataSourceId：按清单里的类型找默认实例
        val detector = c.hardware.sensors.firstOrNull { it.type == Sensor.TYPE_STEP_DETECTOR && it.isDefault }?.key
        PedometerViewModel(c.sources, detector, PreferencesStrideStore(appContext))
    }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.ACTIVITY_RECOGNITION)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    PedometerScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggleWalk = vm::toggleWalk,
        onReset = vm::reset,
        onStride = vm::changeStride,
        onRetry = vm::retry,
    )
}

/**
 * 计步页面（无状态）。
 *
 * @param onStride 步长加减（厘米）。
 */
@Composable
fun PedometerScreen(
    state: PedometerUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggleWalk: () -> Unit,
    onReset: () -> Unit,
    onStride: (Int) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val snap = state.snapshot
    val walking = snap.mode == StepMode.WALKING
    val counting = permission.isReady && state.available && !state.failure
    ToolScaffold(
        title = stringResource(R.string.tool_pedometer),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.steps_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (walking) R.string.steps_stop_walk else R.string.steps_start_walk),
                        onClick = onToggleWalk,
                        modifier = Modifier.fillMaxWidth(),
                        active = walking,
                        enabled = counting,
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.steps_reset), onReset, enabled = counting) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.steps_info_title),
                closeContentDescription = stringResource(R.string.steps_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.steps_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.steps_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.steps_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.steps_info_failure)),
                ),
            )
        },
    ) {
        // 权限提示 / 没有传感器 / 出错 / 计步表之间换：新的盖在旧的上面淡入，高度平滑过渡；只按种类换，步数变化不触发。
        // 带着当时的权限状态和读数，退场的那一份照旧画退场前的样子
        val panel = when {
            !permission.isReady -> StepsPanelKind.PROMPT
            !state.available -> StepsPanelKind.NO_SENSOR
            state.failure -> StepsPanelKind.FAILURE
            else -> StepsPanelKind.STEPS
        }
        PanelSwap(target = StepsPanelTarget(panel, permission, snap, state.strideCm), key = { it.kind }) { shown ->
            when (shown.kind) {
                StepsPanelKind.PROMPT -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.steps_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                StepsPanelKind.NO_SENSOR -> InstrumentPanel(category.container) {
                    Text(stringResource(R.string.steps_no_sensor), style = typography.cardTitle, color = colors.ink)
                }
                StepsPanelKind.FAILURE -> InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    Text(
                        stringResource(R.string.steps_failure),
                        style = typography.cardTitle,
                        color = colors.ink,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    PrimaryActionButton(text = stringResource(R.string.steps_retry), onClick = onRetry, modifier = Modifier.fillMaxWidth())
                }
                StepsPanelKind.STEPS -> StepsPanel(shown.snapshot, shown.strideCm)
            }
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.steps_cadence),
                value = snap.cadence?.takeIf { counting }?.roundToInt()?.toString() ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.steps_cadence_unit),
            )
            ReadingCard(
                label = stringResource(R.string.steps_elapsed),
                value = if (counting && snap.hasReading) StepTracker.formatDuration(snap.elapsedNanos) else missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.steps_source),
                value = stringResource(R.string.steps_source_counter),
                size = ReadingCardSize.Small,
                numeric = false,
                caption = if (state.hasDetector) stringResource(R.string.steps_source_detector) else null,
            )
        }
        ControlCard {
            StepperRow(
                value = StepTracker.formatStride(state.strideCm),
                caption = stringResource(R.string.steps_stride_caption),
                onDecrement = { onStride(-1) },
                onIncrement = { onStride(1) },
                canDecrement = state.canDecreaseStride,
                canIncrement = state.canIncreaseStride,
            )
        }
        NoteBar(text = stringResource(R.string.steps_limit_text), label = stringResource(R.string.ui_note_limit))
    }
}

/** 主读数区放什么。 */
private enum class StepsPanelKind { PROMPT, NO_SENSOR, FAILURE, STEPS }

/** 主读数区换内容时带上画这一份要用的数据，退场的那份照旧画旧的。 */
private data class StepsPanelTarget(
    val kind: StepsPanelKind,
    val permission: PermissionUiState,
    val snapshot: StepSnapshot,
    val strideCm: Int,
)

/** 主读数区：在数哪一段、步数大字、估算距离、最近 24 分钟每分钟的步数。 */
@Composable
private fun StepsPanel(snap: StepSnapshot, strideCm: Int) {
    val category = Category.MOTION.color
    val typography = ToolboxTheme.typography
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(
            stringResource(
                when (snap.mode) {
                    StepMode.FREE -> R.string.steps_mode_free
                    StepMode.WALKING -> R.string.steps_mode_walking
                    StepMode.DONE -> R.string.steps_mode_done
                },
            ),
        )
        val stepsText = if (snap.hasReading) StepTracker.formatSteps(snap.steps) else stringResource(R.string.value_missing)
        val description = stringResource(R.string.steps_reading_description, stepsText)
        HeroReading(
            value = stepsText,
            unit = stringResource(R.string.unit_steps),
            style = typography.readingPanelCompact,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        Text(
            text = if (snap.hasReading) {
                stringResource(R.string.steps_distance, StepTracker.formatStride(strideCm), distanceText(StepTracker.distanceMeters(snap.steps, strideCm)))
            } else {
                stringResource(R.string.steps_waiting)
            },
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
        val barsDescription = stringResource(R.string.steps_bars_description)
        MinuteBars(
            bars = snap.minuteBars,
            modifier = Modifier
                .fillMaxWidth()
                .height(90.dp)
                .semantics { contentDescription = barsDescription },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(R.string.steps_axis_start, R.string.steps_axis_middle, R.string.steps_axis_now).forEach {
                NumericText(stringResource(it), style = typography.numericAxis, color = category.onContainerSecondary)
            }
        }
    }
}

@Composable
private fun distanceText(meters: Double): String =
    if (meters < 1000) {
        stringResource(R.string.steps_meters, meters.roundToInt())
    } else {
        stringResource(R.string.steps_kilometers, String.format(Locale.ROOT, "%.2f", meters / 1000))
    }

/**
 * 每分钟一根柱：深色是走过的分钟，白色是当前这一分钟，打开以前的分钟是淡色的最矮一截。
 * 高度按「最近这些分钟里最多的一分钟」和 100 步（平常走路的步频）里大的那个比例画，柱高变化用读数过渡。
 */
@Composable
private fun MinuteBars(bars: List<Int?>, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val spec = remember(motion) { motion.readingSettle<Float>() }
    val n = bars.size
    val from = remember(n) { FloatArray(n) }
    val to = remember(n) { FloatArray(n) }
    val progress = remember { Animatable(1f) }
    val path = remember { Path() }
    LaunchedEffect(bars) {
        val p = progress.value
        val scale = maxOf(FULL_BAR_STEPS, bars.maxOf { it ?: 0 }).toFloat()
        for (i in 0 until n) {
            from[i] = from[i] + (to[i] - from[i]) * p
            to[i] = (bars[i] ?: 0) / scale
        }
        progress.snapTo(0f)
        progress.animateTo(1f, spec)
    }
    Canvas(modifier) {
        val gap = 3.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val minH = 4.dp.toPx()
        val top = CornerRadius(3.dp.toPx())
        val bottom = CornerRadius(2.dp.toPx())
        val p = progress.value
        for (i in 0 until n) {
            val v = from[i] + (to[i] - from[i]) * p
            val h = (v * size.height).coerceIn(minH, size.height)
            val x = i * (w + gap)
            path.reset()
            path.addRoundRect(
                RoundRect(
                    left = x, top = size.height - h, right = x + w, bottom = size.height,
                    topLeftCornerRadius = top, topRightCornerRadius = top,
                    bottomRightCornerRadius = bottom, bottomLeftCornerRadius = bottom,
                ),
            )
            val color = when {
                i == n - 1 -> colors.card
                bars[i] == null -> colors.ink.copy(alpha = 0.18f)
                else -> colors.ink
            }
            drawPath(path, color)
        }
    }
}

/** 柱子满高对应的每分钟步数下限：平常走路约 100 步 / 分。 */
private const val FULL_BAR_STEPS = 100

/**
 * 主读数区换一种内容（权限提示、说明、读数区）：新的盖在旧的上面淡入，高度平滑过渡（[swapOver]）。
 * 只在 [key] 变了时过渡，读数变化不触发；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 */
@Composable
private fun <S> PanelSwap(target: S, key: (S) -> Any?, content: @Composable (S) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        transitionSpec = { motion.swapOver() },
        contentKey = key,
        label = "steps-panel",
    ) { shown ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(if (leaving) Modifier.clearAndSetSemantics { } else Modifier) { content(shown) }
    }
}

/**
 * 同一个位置换两块底色相同的内容（权限提示和读数区都是分类色底）：新的盖在旧的上面淡入，旧的等新的完全不透明再拿掉，
 * 尺寸用 layoutChange 过渡、过渡中按当前尺寸裁切。[ToolboxMotion.contentSwap] 是先淡出再淡入，同色的大色块中间会闪一下页面底色。
 * 「减少动态效果」时和 contentSwap 一样瞬间换。私有规格，建议收进 Motion.kt。
 */
private fun ToolboxMotion.swapOver(): ContentTransform =
    if (reduced) {
        contentSwap()
    } else {
        ContentTransform(
            targetContentEnter = fadeIn(tween(ToolboxDurations.ContentFadeIn, easing = ToolboxEasing.EaseOut)),
            initialContentExit = fadeOut(snap(ToolboxDurations.ContentFadeIn)),
            sizeTransform = SizeTransform(clip = true) { _, _ -> layoutChange(IntSize.VisibilityThreshold) },
        )
    }

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.ACTIVITY_RECOGNITION, PermissionStatus.Granted)

private fun sampleSnapshot(mode: StepMode = StepMode.FREE): StepSnapshot {
    val profile = listOf(null, null, null, null, null, null, null, null, null, 0, 12, 96, 104, 110, 87, 0, 0, 34, 108, 115, 112, 98, 64, 41)
    return StepSnapshot(
        hasReading = true,
        mode = mode,
        steps = if (mode == StepMode.FREE) 1_021 else 486,
        elapsedNanos = 14L * 60 * 1_000_000_000 + 12_000_000_000,
        cadence = 108f,
        minuteBars = profile,
    )
}

@Composable
private fun PedometerPreviewFrame(state: PedometerUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        PedometerScreen(
            state = state,
            permission = permission,
            onPermissionAction = {},
            onBack = {},
            onToggleWalk = {},
            onReset = {},
            onStride = {},
            onRetry = {},
        )
    }
}

@Preview(name = "本次打开以来", widthDp = 390, heightDp = 1000)
@Composable
private fun PedometerFreePreview() =
    PedometerPreviewFrame(PedometerUiState(hasDetector = true, snapshot = sampleSnapshot()))

@Preview(name = "步行记录中 · 360 dp 大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun PedometerWalkingPreview() =
    PedometerPreviewFrame(PedometerUiState(snapshot = sampleSnapshot(StepMode.WALKING), strideCm = 74))

@Preview(name = "等第一个读数", widthDp = 390, heightDp = 1000)
@Composable
private fun PedometerWaitingPreview() = PedometerPreviewFrame(PedometerUiState())

@Preview(name = "需要身体活动权限", widthDp = 390, heightDp = 1000)
@Composable
private fun PedometerPermissionPreview() = PedometerPreviewFrame(
    PedometerUiState(),
    PermissionUiState(AppPermission.ACTIVITY_RECOGNITION, PermissionStatus.NotRequested),
)

@Preview(name = "计步器打不开", widthDp = 390, heightDp = 844)
@Composable
private fun PedometerFailurePreview() = PedometerPreviewFrame(PedometerUiState(failure = true))
