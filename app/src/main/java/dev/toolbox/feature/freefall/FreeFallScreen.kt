package dev.toolbox.feature.freefall

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.actimer.StopWhenHidden
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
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
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 自由落体测高入口。签名固定，导航图直接调用。 */
@Composable
fun FreeFallRoute(nav: AppNavigator) {
    val vm = appViewModel { FreeFallViewModel(it.sources) }
    val state by vm.state.collectAsStateWhenSettled()
    // 退到后台、熄屏、离开页面就取消；测量中保持亮屏（熄屏等于退后台，传感器会被注销）
    StopWhenHidden(state.armed, vm::cancel)
    // 测量中马达一振加速度计就能测到，整个界面不出触感
    QuietHaptics(active = state.armed, reason = "freefall-armed")
    FreeFallScreen(
        state = state,
        onBack = nav::back,
        onNext = vm::next,
        onConfirmBack = vm::back,
        onClear = vm::clear,
        onRetry = vm::retry,
    )
}

/**
 * 自由落体测高页面（无状态）。
 *
 * @param onNext 主按钮：开始 / 确认垫子后开始 / 取消 / 再来一次。
 * @param onConfirmBack 确认面板上的「返回」。
 */
@Composable
fun FreeFallScreen(
    state: FreeFallUiState,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onConfirmBack: () -> Unit,
    onClear: () -> Unit,
    onRetry: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    // 出结果确认一下、作废拒绝一下（规则见 FreeFallUiState.outcomeHaptic）
    TransitionHaptic(state.outcomeCount, origin = "freefall") { _, _ -> state.outcomeHaptic() }
    ToolScaffold(
        title = stringResource(R.string.tool_free_fall),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.freefall_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.available) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(primaryLabel(state)),
                            onClick = onNext,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.armed,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            textKey = state.stage,
                        )
                    },
                    secondary = {
                        if (state.stage == FreeFallStage.CONFIRM) {
                            SecondaryActionButton(text = stringResource(R.string.action_back), onClick = onConfirmBack)
                        } else {
                            SecondaryActionButton(
                                text = stringResource(R.string.freefall_clear),
                                onClick = onClear,
                                enabled = state.history.isNotEmpty() && !state.armed,
                            )
                        }
                    },
                )
            }
        },
        overlay = {
            val error = state.rateHz?.let { stringResource(R.string.freefall_info_error, it) }
                ?: stringResource(R.string.freefall_info_error_unknown)
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.freefall_info_title),
                closeContentDescription = stringResource(R.string.freefall_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.freefall_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.freefall_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), error),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.freefall_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.freefall_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            MotionUnsupportedPanel(
                chip = stringResource(R.string.freefall_status_unsupported),
                text = stringResource(R.string.freefall_unsupported_text),
            )
            NoteBar(text = stringResource(R.string.freefall_formula), label = stringResource(R.string.ui_note_formula))
            return@ToolScaffold
        }
        // 确认面板 / 出错面板 / 读数区之间换：只按种类换，阶段文字的变化不触发过渡；退场的那一份画退场前的样子
        val kind = when {
            state.stage == FreeFallStage.CONFIRM -> FreeFallPanel.CONFIRM
            state.failure -> FreeFallPanel.FAILURE
            else -> FreeFallPanel.READING
        }
        PanelSwap(target = FreeFallPanelTarget(kind, state), key = { it.kind }, label = "freefall-panel") { shown ->
            when (shown.kind) {
                FreeFallPanel.CONFIRM -> ConfirmPanel()
                FreeFallPanel.FAILURE -> MotionSensorFailurePanel(
                    text = stringResource(R.string.freefall_failure),
                    retryLabel = stringResource(R.string.freefall_retry),
                    onRetry = onRetry,
                )
                FreeFallPanel.READING -> ReadingPanel(shown.state)
            }
        }
        NoteBar(
            text = stringResource(R.string.freefall_caution),
            label = stringResource(R.string.ui_note_caution),
            tone = NoteTone.Caution,
        )
        val result = state.result
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.freefall_card_time),
                value = result?.let { FreeFallMath.formatThree(it.fallSeconds) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.freefall_unit_seconds),
            )
            ReadingCard(
                label = stringResource(R.string.freefall_card_speed),
                value = result?.let { FreeFallMath.formatTwo(it.impactSpeed) } ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.freefall_unit_speed),
            )
            ReadingCard(
                label = stringResource(R.string.freefall_card_error),
                value = result?.let { FreeFallMath.formatErrorCm(it.errorMeters) } ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.freefall_unit_cm),
            )
        }
        ResultHistoryCard(
            title = stringResource(R.string.freefall_history),
            emptyText = stringResource(R.string.freefall_history_empty),
            rows = state.history.map { record ->
                HistoryRow(
                    key = record.number,
                    label = stringResource(R.string.freefall_history_number, record.number, FreeFallMath.formatThree(record.fallSeconds)),
                    value = stringResource(R.string.freefall_history_value, FreeFallMath.formatTwo(record.heightMeters)),
                )
            },
            moreText = { n -> stringResource(R.string.freefall_history_more, n) },
        )
        NoteBar(text = stringResource(R.string.freefall_formula), label = stringResource(R.string.ui_note_formula))
    }
}

private enum class FreeFallPanel { CONFIRM, FAILURE, READING }

private data class FreeFallPanelTarget(val kind: FreeFallPanel, val state: FreeFallUiState)

private fun primaryLabel(state: FreeFallUiState): Int = when (state.stage) {
    FreeFallStage.IDLE -> if (state.outcome != null) R.string.freefall_again else R.string.freefall_start
    FreeFallStage.CONFIRM -> R.string.freefall_start_confirmed
    FreeFallStage.ARMED -> R.string.freefall_cancel
}

/** 本次打开第一次点开始时的确认：手机会真的掉下去。 */
@Composable
private fun ConfirmPanel() {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(Category.MOTION.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.freefall_confirm_title),
            style = typography.cardTitle,
            color = colors.ink,
            modifier = Modifier.semantics { heading() },
        )
        Text(stringResource(R.string.freefall_confirm_text), style = typography.bodyStrong, color = colors.ink)
    }
}

@Composable
private fun ReadingPanel(state: FreeFallUiState) {
    val category = Category.MOTION.color
    val typography = ToolboxTheme.typography
    val result = state.result
    val valueText = result?.let { FreeFallMath.formatTwo(it.heightMeters) } ?: stringResource(R.string.value_missing)
    val description = stringResource(R.string.freefall_reading_description, valueText)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(statusLabel(state)), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        HeroReading(
            value = valueText,
            unit = stringResource(R.string.freefall_unit_meters),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        Text(
            text = panelNote(state),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

private fun statusLabel(state: FreeFallUiState): Int {
    if (state.armed) {
        return when (state.live?.phase) {
            null -> R.string.freefall_status_starting
            FallPhase.SETTLING -> R.string.freefall_status_settling
            FallPhase.READY -> R.string.freefall_status_ready
            FallPhase.FALLING -> R.string.freefall_status_falling
        }
    }
    return when (state.outcome) {
        is FallOutcome.Measured -> R.string.freefall_status_result
        is FallOutcome.Discarded -> R.string.freefall_status_discarded
        null -> R.string.freefall_status_idle
    }
}

@Composable
private fun panelNote(state: FreeFallUiState): String {
    if (state.armed) {
        val phase = state.live?.phase
        return stringResource(
            if (phase == FallPhase.READY || phase == FallPhase.FALLING) R.string.freefall_hint_release else R.string.freefall_hint_settling,
        )
    }
    return when (val outcome = state.outcome) {
        is FallOutcome.Measured -> stringResource(
            R.string.freefall_hint_result,
            FreeFallMath.formatThree(outcome.record.fallSeconds),
            FreeFallMath.formatTwo(outcome.record.impactSpeed),
        )
        is FallOutcome.Discarded -> stringResource(
            when (outcome.reason) {
                FallReject.THROWN -> R.string.freefall_reject_thrown
                FallReject.NO_IMPACT -> R.string.freefall_reject_no_impact
                FallReject.TOO_LONG -> R.string.freefall_reject_too_long
                FallReject.TIMEOUT -> R.string.freefall_reject_timeout
            },
        )
        null -> stringResource(R.string.freefall_hint_idle)
    }
}

// ---- 预览 ----

private val sampleHistory = listOf(
    FallRecord(4, 451_600_000L, 2_500_000L),
    FallRecord(3, 319_400_000L, 2_500_000L),
    FallRecord(2, 247_100_000L, 2_500_000L),
    FallRecord(1, 452_300_000L, 2_500_000L),
)

@Composable
private fun FreeFallPreview(state: FreeFallUiState) {
    ToolboxTheme(reducedMotion = true) {
        FreeFallScreen(state, {}, {}, {}, {})
    }
}

@Preview(name = "自由落体 · 未开始", widthDp = 390, heightDp = 844)
@Composable
private fun FreeFallIdlePreview() = FreeFallPreview(FreeFallUiState())

@Preview(name = "自由落体 · 确认垫子", widthDp = 390, heightDp = 844)
@Composable
private fun FreeFallConfirmPreview() = FreeFallPreview(FreeFallUiState(stage = FreeFallStage.CONFIRM))

@Preview(name = "自由落体 · 可以松手", widthDp = 390, heightDp = 844)
@Composable
private fun FreeFallReadyPreview() = FreeFallPreview(
    FreeFallUiState(
        stage = FreeFallStage.ARMED,
        history = sampleHistory,
        live = FallLive(FallPhase.READY, 400),
        rateHz = 400,
    ),
)

@Preview(name = "自由落体 · 结果和历史", widthDp = 390, heightDp = 1100)
@Composable
private fun FreeFallResultPreview() = FreeFallPreview(
    FreeFallUiState(
        history = sampleHistory,
        outcome = FallOutcome.Measured(sampleHistory.first()),
        outcomeCount = 4,
        rateHz = 400,
    ),
)

@Preview(name = "自由落体 · 作废", widthDp = 390, heightDp = 844)
@Composable
private fun FreeFallDiscardedPreview() = FreeFallPreview(
    FreeFallUiState(history = sampleHistory, outcome = FallOutcome.Discarded(FallReject.NO_IMPACT), outcomeCount = 5),
)

@Preview(name = "自由落体 · 加速度计没有读数", widthDp = 390, heightDp = 844)
@Composable
private fun FreeFallFailurePreview() = FreeFallPreview(FreeFallUiState(stage = FreeFallStage.ARMED, failure = true))

@Preview(name = "自由落体 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun FreeFallUnsupportedPreview() = FreeFallPreview(FreeFallUiState(available = false))

@Preview(name = "自由落体 · 360dp 大字体", widthDp = 360, heightDp = 1100, fontScale = 1.3f)
@Composable
private fun FreeFallNarrowPreview() = FreeFallPreview(
    FreeFallUiState(
        history = (1..9).map { FallRecord(10 - it, 300_000_000L + it * 20_000_000L, 5_000_000L) },
        outcome = FallOutcome.Measured(FallRecord(9, 320_000_000L, 5_000_000L)),
        outcomeCount = 9,
    ),
)
