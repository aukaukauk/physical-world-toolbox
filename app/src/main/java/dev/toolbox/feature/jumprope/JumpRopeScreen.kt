package dev.toolbox.feature.jumprope

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.feature.actimer.StopWhenHidden
import dev.toolbox.feature.freefall.MotionSensorFailurePanel
import dev.toolbox.feature.freefall.MotionUnsupportedPanel
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.rememberHistoryBuffer
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.whenSettled
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** 跳绳计数入口。签名固定，导航图直接调用。 */
@Composable
fun JumpRopeRoute(nav: AppNavigator) {
    val vm = appViewModel { JumpRopeViewModel(it.sources) }
    val state by vm.state.collectAsStateWhenSettled()
    // 退到后台、熄屏、离开页面就停（数留着）；计数中保持亮屏（熄屏等于退后台，传感器会被注销）
    StopWhenHidden(state.counting, vm::stop)
    // 马达一振加速度计就能测到；计数中整个界面不出触感
    QuietHaptics(active = state.counting, reason = "jumprope-counting")
    JumpRopeScreen(
        state = state,
        history = vm.history.whenSettled(),
        onBack = nav::back,
        onToggle = vm::toggle,
        onClear = vm::clear,
        onSelectSensitivity = vm::selectSensitivity,
        onRetry = vm::retry,
    )
}

/**
 * 跳绳计数页面（无状态）。
 *
 * 手机在口袋里容易误触返回：计数中第一次返回（系统返回和顶栏返回都一样）只停止，不离开页面，数留着。
 *
 * @param history 最近 10 秒滤波后的合加速度（g）。
 * @param onToggle 主按钮：开始 / 继续 ↔ 停止。
 */
@Composable
fun JumpRopeScreen(
    state: JumpRopeUiState,
    history: Flow<HistorySnapshot>,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onClear: () -> Unit,
    onSelectSensitivity: (Int) -> Unit,
    onRetry: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = state.counting && !showInfo) { onToggle() }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    ToolScaffold(
        title = stringResource(R.string.tool_jump_rope),
        onBack = if (state.counting) onToggle else onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.jumprope_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.available) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(state.primaryLabel()),
                            onClick = onToggle,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.counting,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            textKey = state.primaryLabel(),
                        )
                    },
                    secondary = {
                        SecondaryActionButton(
                            text = stringResource(R.string.jumprope_clear),
                            onClick = onClear,
                            enabled = state.clearEnabled(),
                        )
                    },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.jumprope_info_title),
                closeContentDescription = stringResource(R.string.jumprope_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.jumprope_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.jumprope_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.jumprope_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.jumprope_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            MotionUnsupportedPanel(
                chip = stringResource(R.string.jumprope_status_unsupported),
                text = stringResource(R.string.jumprope_unsupported_text),
            )
            NoteBar(text = stringResource(R.string.jumprope_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }
        // 出错面板和读数区之间换：只按种类换，次数和说明的变化不触发过渡；退场的那一份画退场前的样子
        val kind = if (state.failure) JumpRopePanel.FAILURE else JumpRopePanel.READING
        PanelSwap(target = JumpRopePanelTarget(kind, state), key = { it.kind }, label = "jumprope-panel") { shown ->
            when (shown.kind) {
                JumpRopePanel.FAILURE -> MotionSensorFailurePanel(
                    text = stringResource(R.string.jumprope_failure),
                    retryLabel = stringResource(R.string.jumprope_retry),
                    onRetry = onRetry,
                )
                JumpRopePanel.READING -> ReadingPanel(shown.state)
            }
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.jumprope_card_cadence),
                value = state.cadenceValue() ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.unit_bpm),
            )
            ReadingCard(
                label = stringResource(R.string.jumprope_card_duration),
                value = state.durationValue() ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.jumprope_card_best),
                value = state.bestValue() ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.jumprope_unit_count),
            )
        }
        MagnitudeChart(state, history)
        ControlCard(title = stringResource(R.string.jumprope_sensitivity_title)) {
            OptionGroup(
                labels = stringArrayResource(R.array.jumprope_sensitivity_labels).toList(),
                selectedIndex = state.sensitivity.ordinal,
                onSelect = onSelectSensitivity,
            )
            Text(
                stringResource(
                    R.string.jumprope_sensitivity_note,
                    JumpRopeMath.formatG(state.sensitivity.highG),
                    JumpRopeMath.formatG(state.sensitivity.lowG),
                ),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
        NoteBar(text = stringResource(R.string.jumprope_limit), label = stringResource(R.string.ui_note_limit))
    }
}

private enum class JumpRopePanel { FAILURE, READING }

private data class JumpRopePanelTarget(val kind: JumpRopePanel, val state: JumpRopeUiState)

@Composable
private fun ReadingPanel(state: JumpRopeUiState) {
    val category = Category.MOTION.color
    val typography = ToolboxTheme.typography
    val valueText = state.heroValue() ?: stringResource(R.string.value_missing)
    val description = stringResource(R.string.jumprope_reading_description, valueText)
    val note = state.panelNote()
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(state.statusLabel()), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        HeroReading(
            value = valueText,
            unit = stringResource(R.string.jumprope_unit_count),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        Text(
            text = stringResource(note.res, *note.args.toTypedArray()),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** 滤波后的合加速度和两条门限线：数错时能看出是不是没跳出峰。 */
@Composable
private fun MagnitudeChart(state: JumpRopeUiState, history: Flow<HistorySnapshot>) {
    val buffer = rememberHistoryBuffer(history, lineCount = 1, withMagnitude = false)
    ChartCard(
        title = stringResource(R.string.jumprope_chart_title),
        legend = { ChartLegend(stringResource(R.string.jumprope_chart_legend)) },
    ) {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.jumprope_chart_description),
            modifier = Modifier.fillMaxWidth(),
            range = ChartRange.Fixed(CHART_MIN_G, CHART_MAX_G),
            referenceLines = listOf(state.sensitivity.lowG.toFloat(), state.sensitivity.highG.toFloat()),
        )
    }
}

/** 曲线纵轴 0 到 4 g，和图例里写的一致。 */
private const val CHART_MIN_G = 0f
private const val CHART_MAX_G = 4f

// ---- 预览 ----

@Composable
private fun JumpRopePreview(state: JumpRopeUiState) {
    ToolboxTheme(reducedMotion = true) {
        JumpRopeScreen(state, flowOf(HistorySnapshot.empty(1)), {}, {}, {}, {})
    }
}

private val sampleRun = JumpSnapshot(
    count = 128,
    cadence = 148.0,
    activeNanos = 54_000_000_000L,
    streak = 42,
    best = 63,
    inRun = true,
)

@Preview(name = "跳绳计数 · 未开始", widthDp = 390, heightDp = 1000)
@Composable
private fun JumpRopeIdlePreview() = JumpRopePreview(JumpRopeUiState())

@Preview(name = "跳绳计数 · 等你起跳", widthDp = 390, heightDp = 1000)
@Composable
private fun JumpRopeWaitingPreview() = JumpRopePreview(JumpRopeUiState(counting = true))

@Preview(name = "跳绳计数 · 计数中", widthDp = 390, heightDp = 1000)
@Composable
private fun JumpRopeCountingPreview() = JumpRopePreview(JumpRopeUiState(counting = true, snapshot = sampleRun))

@Preview(name = "跳绳计数 · 已停止", widthDp = 390, heightDp = 1000)
@Composable
private fun JumpRopeStoppedPreview() = JumpRopePreview(JumpRopeUiState(snapshot = sampleRun))

@Preview(name = "跳绳计数 · 加速度计没有读数", widthDp = 390, heightDp = 1000)
@Composable
private fun JumpRopeFailurePreview() = JumpRopePreview(JumpRopeUiState(counting = true, snapshot = sampleRun, failure = true))

@Preview(name = "跳绳计数 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun JumpRopeUnsupportedPreview() = JumpRopePreview(JumpRopeUiState(available = false))

@Preview(name = "跳绳计数 · 360dp 大字体", widthDp = 360, heightDp = 1200, fontScale = 1.3f)
@Composable
private fun JumpRopeNarrowPreview() = JumpRopePreview(
    JumpRopeUiState(
        counting = true,
        snapshot = sampleRun.copy(count = 1_234, activeNanos = 3_725_000_000_000L, best = 999),
        sensitivity = Sensitivity.HIGH,
    ),
)
