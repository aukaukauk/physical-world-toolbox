package dev.toolbox.feature.friction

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
import dev.toolbox.feature.actimer.StopWhenHidden
import dev.toolbox.feature.freefall.HISTORY_ROWS
import dev.toolbox.feature.freefall.HistoryRow
import dev.toolbox.feature.freefall.MotionSensorFailurePanel
import dev.toolbox.feature.freefall.MotionUnsupportedPanel
import dev.toolbox.feature.freefall.ResultHistoryCard
import dev.toolbox.ui.color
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
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 摩擦系数入口。签名固定，导航图直接调用。 */
@Composable
fun FrictionRoute(nav: AppNavigator) {
    val vm = appViewModel { FrictionViewModel(it.sources) }
    val state by vm.state.collectAsStateWhenSettled()
    // 退到后台、熄屏、离开页面就停；抬高中保持亮屏（熄屏等于退后台，传感器会被注销）
    StopWhenHidden(state.lifting, vm::stop)
    // 抬高中马达一振可能直接把手机振滑，整个界面不出触感
    QuietHaptics(active = state.lifting, reason = "friction-lifting")
    FrictionScreen(
        state = state,
        onBack = nav::back,
        onToggle = vm::toggle,
        onLock = vm::lockManual,
        onClear = vm::clear,
        onSelectSensitivity = vm::selectSensitivity,
        onRetry = vm::retry,
    )
}

/**
 * 摩擦系数页面（无状态）。
 *
 * @param onToggle 主按钮：开始 / 停止 / 再测一次。
 * @param onLock 抬高中的「手动锁定」。
 */
@Composable
fun FrictionScreen(
    state: FrictionUiState,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onLock: () -> Unit,
    onClear: () -> Unit,
    onSelectSensitivity: (Int) -> Unit,
    onRetry: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    ToolScaffold(
        title = stringResource(R.string.tool_friction),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.friction_show_info),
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
                            active = state.lifting,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            textKey = state.primaryLabel(),
                        )
                    },
                    secondary = {
                        SecondaryActionButton(
                            text = stringResource(state.secondaryLabel()),
                            onClick = if (state.lifting) onLock else onClear,
                            enabled = state.secondaryEnabled(),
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
                title = stringResource(R.string.friction_info_title),
                closeContentDescription = stringResource(R.string.friction_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.friction_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.friction_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.friction_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.friction_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            MotionUnsupportedPanel(
                chip = stringResource(R.string.friction_status_unsupported),
                text = stringResource(R.string.friction_unsupported_text),
            )
            NoteBar(text = stringResource(R.string.friction_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }
        // 出错面板和读数区之间换：只按种类换，阶段文字的变化不触发过渡；退场的那一份画退场前的样子
        val kind = if (state.failure) FrictionPanel.FAILURE else FrictionPanel.READING
        PanelSwap(target = FrictionPanelTarget(kind, state), key = { it.kind }, label = "friction-panel") { shown ->
            when (shown.kind) {
                FrictionPanel.FAILURE -> MotionSensorFailurePanel(
                    text = stringResource(R.string.friction_failure),
                    retryLabel = stringResource(R.string.friction_retry),
                    onRetry = onRetry,
                )
                FrictionPanel.READING -> ReadingPanel(shown.state)
            }
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.friction_card_angle),
                value = state.angleValue() ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.friction_card_rate),
                value = state.rateValue() ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.friction_unit_rate),
            )
            ReadingCard(
                label = stringResource(R.string.friction_card_kinetic),
                value = state.kineticValue() ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.friction_kinetic_caption),
            )
        }
        ControlCard(title = stringResource(R.string.friction_sensitivity_title)) {
            OptionGroup(
                labels = stringArrayResource(R.array.friction_sensitivity_labels).toList(),
                selectedIndex = state.sensitivity.ordinal,
                onSelect = onSelectSensitivity,
            )
            Text(stringResource(R.string.friction_sensitivity_note), style = typography.label, color = colors.inkSecondary)
        }
        ResultHistoryCard(
            title = stringResource(R.string.friction_history),
            emptyText = stringResource(R.string.friction_history_empty),
            // 只给要画的那几行取字符串；总数另给，用来写「还有几条」
            rows = state.history.take(HISTORY_ROWS).map { record ->
                val angle = FrictionMath.formatAngle(record.angleDeg)
                val kinetic = record.kineticMu
                HistoryRow(
                    key = record.number,
                    label = if (kinetic != null) {
                        stringResource(R.string.friction_history_number_kinetic, record.number, angle, FrictionMath.formatMu(kinetic))
                    } else {
                        stringResource(R.string.friction_history_number, record.number, angle)
                    },
                    value = FrictionMath.formatMu(record.mu),
                )
            },
            total = state.history.size,
            moreText = { n -> stringResource(R.string.friction_history_more, n) },
            trailing = state.average?.let { stringResource(R.string.friction_history_average, FrictionMath.formatMu(it)) },
        )
        NoteBar(text = stringResource(R.string.friction_limit), label = stringResource(R.string.ui_note_limit))
        NoteBar(text = stringResource(R.string.friction_caution), label = stringResource(R.string.ui_note_caution))
    }
}

private enum class FrictionPanel { FAILURE, READING }

private data class FrictionPanelTarget(val kind: FrictionPanel, val state: FrictionUiState)

@Composable
private fun ReadingPanel(state: FrictionUiState) {
    val category = Category.MOTION.color
    val typography = ToolboxTheme.typography
    val valueText = state.heroValue() ?: stringResource(R.string.value_missing)
    val description = stringResource(R.string.friction_reading_description, valueText)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(state.statusLabel()), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        HeroReading(
            value = valueText,
            unit = null,
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        val notes = state.panelNotes()
        if (notes.isNotEmpty()) {
            Text(
                text = notes.map { stringResource(it.res, *it.args.toTypedArray()) }.joinToString(separator = ""),
                style = typography.bodyStrong,
                color = category.onContainerSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

// ---- 预览 ----

private val sampleHistory = listOf(
    FrictionRecord(4, 25.3, 0.47, kineticMu = 0.35),
    FrictionRecord(3, 24.1, 0.45),
    FrictionRecord(2, 26.0, 0.49, kineticMu = 0.37, fast = true),
    FrictionRecord(1, 23.5, 0.43, manual = true),
)

@Composable
private fun FrictionPreview(state: FrictionUiState) {
    ToolboxTheme(reducedMotion = true) {
        FrictionScreen(state, {}, {}, {}, {}, {})
    }
}

@Preview(name = "摩擦系数 · 未开始", widthDp = 390, heightDp = 844)
@Composable
private fun FrictionIdlePreview() = FrictionPreview(FrictionUiState())

@Preview(name = "摩擦系数 · 抬高中", widthDp = 390, heightDp = 844)
@Composable
private fun FrictionLiftingPreview() = FrictionPreview(
    FrictionUiState(
        stage = FrictionStage.LIFTING,
        history = sampleHistory,
        live = FrictionLive(angleDeg = 18.4, mu = 0.33, liftRate = 2.1, sliding = false),
    ),
)

@Preview(name = "摩擦系数 · 已锁定和历史", widthDp = 390, heightDp = 1100)
@Composable
private fun FrictionLockedPreview() = FrictionPreview(
    FrictionUiState(history = sampleHistory, outcome = FrictionOutcome.Locked(sampleHistory.first())),
)

@Preview(name = "摩擦系数 · 太陡了", widthDp = 390, heightDp = 844)
@Composable
private fun FrictionTooSteepPreview() = FrictionPreview(
    FrictionUiState(history = sampleHistory, outcome = FrictionOutcome.TooSteep),
)

@Preview(name = "摩擦系数 · 先放平", widthDp = 390, heightDp = 844)
@Composable
private fun FrictionNotFlatPreview() = FrictionPreview(FrictionUiState(outcome = FrictionOutcome.NotFlat))

@Preview(name = "摩擦系数 · 加速度计没有读数", widthDp = 390, heightDp = 844)
@Composable
private fun FrictionFailurePreview() = FrictionPreview(FrictionUiState(stage = FrictionStage.LIFTING, failure = true))

@Preview(name = "摩擦系数 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun FrictionUnsupportedPreview() = FrictionPreview(FrictionUiState(available = false))

@Preview(name = "摩擦系数 · 360dp 大字体", widthDp = 360, heightDp = 1100, fontScale = 1.3f)
@Composable
private fun FrictionNarrowPreview() = FrictionPreview(
    FrictionUiState(
        history = (1..9).map { FrictionRecord(10 - it, 20.0 + it, FrictionMath.mu(20.0 + it), kineticMu = 0.3) },
        outcome = FrictionOutcome.Locked(FrictionRecord(9, 21.0, FrictionMath.mu(21.0), kineticMu = 0.3, fast = true)),
        sensitivity = Sensitivity.HIGH,
    ),
)
