package dev.toolbox.feature.dice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.freefall.HISTORY_ROWS
import dev.toolbox.feature.freefall.HistoryRow
import dev.toolbox.feature.freefall.MotionUnsupportedPanel
import dev.toolbox.feature.freefall.ResultHistoryCard
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.LocalToolboxHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 物理骰子入口。签名固定，导航图直接调用。 */
@Composable
fun DiceRoute(nav: AppNavigator) {
    val vm = appViewModel { DiceViewModel(it.sources) }
    val state by vm.state.collectAsStateWhenSettled()
    // 「减少动态效果」时不乱跳、不滚，直接出结果
    val reduced = ToolboxTheme.motion.reduced
    LaunchedEffect(reduced) { vm.setReducedMotion(reduced) }
    // 出结果那一刻确认一下。只在前台收：在后台滚完的那次回来时不补振，否则振动和任何操作都对不上
    val haptics by rememberUpdatedState(LocalToolboxHaptics.current)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.settled.collect { haptics.perform(HapticKind.CONFIRM, "dice") }
        }
    }
    DiceScreen(
        state = state,
        onBack = nav::back,
        onRoll = vm::roll,
        onSelectKind = vm::selectKind,
        onCount = vm::changeCount,
        onClear = vm::clear,
    )
}

/**
 * 物理骰子页面（无状态）。
 *
 * @param onSelectKind 选了第几种（下标和 [DieKind.entries] 一致）。
 * @param onCount 个数加一或减一。
 */
@Composable
fun DiceScreen(
    state: DiceUiState,
    onBack: () -> Unit,
    onRoll: () -> Unit,
    onSelectKind: (Int) -> Unit,
    onCount: (Int) -> Unit,
    onClear: () -> Unit,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val missing = stringResource(R.string.value_missing)
    val kindLabels = stringArrayResource(R.array.dice_kinds).toList()
    val kindDescriptions = stringArrayResource(R.array.dice_kind_descriptions).toList()
    ToolScaffold(
        title = stringResource(R.string.tool_dice),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.dice_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.available) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(R.string.dice_roll),
                            onClick = onRoll,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                    secondary = {
                        SecondaryActionButton(
                            text = stringResource(R.string.dice_clear),
                            onClick = onClear,
                            enabled = state.history.isNotEmpty(),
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
                title = stringResource(R.string.dice_info_title),
                closeContentDescription = stringResource(R.string.dice_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.dice_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.dice_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.dice_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.dice_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            MotionUnsupportedPanel(
                chip = stringResource(R.string.dice_status_unsupported),
                text = stringResource(R.string.dice_unsupported_text),
            )
            NoteBar(text = stringResource(R.string.dice_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }
        ReadingPanel(state, kindLabels, kindDescriptions)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.dice_card_intensity),
                value = state.intensity?.let(DiceMath::formatIntensityG) ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.dice_unit_g),
            )
            ReadingCard(
                label = stringResource(R.string.dice_card_tumble),
                value = state.tumbleMillis?.let(DiceMath::formatSeconds) ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.dice_unit_seconds),
            )
            ReadingCard(
                label = stringResource(R.string.dice_card_rolls),
                value = state.rollCount.toString(),
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.dice_unit_times),
            )
        }
        ControlCard(title = stringResource(R.string.dice_control_title)) {
            ScrollingOptionGroup(
                labels = kindLabels,
                selectedIndex = state.kind.ordinal,
                onSelect = onSelectKind,
                descriptions = kindDescriptions,
            )
            StepperRow(
                value = state.shownCount.toString(),
                caption = stringResource(R.string.dice_count_caption),
                onDecrement = { onCount(-1) },
                onIncrement = { onCount(1) },
                canDecrement = state.canDecreaseCount,
                canIncrement = state.canIncreaseCount,
            )
        }
        ResultHistoryCard(
            title = stringResource(R.string.dice_history),
            emptyText = stringResource(R.string.dice_history_empty),
            // 只给要画的那几行取字符串；总数另给，用来写「还有几条」
            rows = state.history.take(HISTORY_ROWS).map { roll ->
                val name = kindLabels[roll.kind.ordinal]
                HistoryRow(
                    key = roll.number,
                    label = if (roll.faces.size > 1) {
                        stringResource(R.string.dice_history_multiple, roll.number, name, roll.faces.size)
                    } else {
                        stringResource(R.string.dice_history_single, roll.number, name)
                    },
                    value = when (val v = roll.historyValue()) {
                        is DiceValue.Face -> stringResource(v.res)
                        is DiceValue.Number -> v.text
                        null -> missing
                    },
                    detail = roll.historyDetail(),
                )
            },
            // 历史只存最近 50 条，总数按已掷次数算，和编号、「已掷」对得上
            total = state.rollCount,
            moreText = { n -> stringResource(R.string.dice_history_more, n) },
        )
        NoteBar(text = stringResource(R.string.dice_limit), label = stringResource(R.string.ui_note_limit))
    }
}

/**
 * 主读数区：状态、点数（硬币是正面 / 反面）、一句说明。
 *
 * @param kindDescriptions 读屏念的种类名（「六面骰」），屏幕上写的是 [kindLabels]（「D6」）。
 */
@Composable
private fun ReadingPanel(state: DiceUiState, kindLabels: List<String>, kindDescriptions: List<String>) {
    val category = Category.MOTION.color
    val typography = ToolboxTheme.typography
    val faces = state.faces
    val spokenName = kindDescriptions[state.kind.ordinal]
    val value = when {
        faces.isNullOrEmpty() -> stringResource(R.string.value_missing)
        state.isCoin -> stringResource(DiceUiState.coinFace(faces.first()))
        else -> DiceMath.total(faces).toString()
    }
    // 乱跳时描述固定是「滚动中」，读屏不会跟着每一次跳动念；停下才念结果
    val result = when {
        state.rolling -> stringResource(R.string.dice_description_rolling)
        faces.isNullOrEmpty() -> stringResource(R.string.dice_description_none)
        state.isCoin -> stringResource(R.string.dice_description_coin, value)
        faces.size == 1 -> stringResource(R.string.dice_description_single, spokenName, faces.first())
        else -> stringResource(
            R.string.dice_description_multiple,
            faces.size,
            spokenName,
            DiceMath.formatTerms(faces),
            DiceMath.total(faces),
        )
    }
    // 结果前面带上第几次：同样的点数连着出也会再念一遍
    val description = state.spokenNumber()?.let { stringResource(R.string.dice_description_numbered, it, result) } ?: result
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(state.statusLabel()))
        HeroReading(
            value = value,
            unit = null,
            style = typography.readingPanelCompact,
            modifier = Modifier.semantics(mergeDescendants = true) {
                contentDescription = description
                liveRegion = LiveRegionMode.Polite
            },
        )
        val n = state.note()
        val note = when (n) {
            is DiceNote.Text -> stringResource(n.res)
            is DiceNote.Terms -> n.text
            is DiceNote.KindName -> kindLabels[n.kind.ordinal]
        }
        // 写的是「D6」，读屏念「六面骰」
        val spokenNote = if (n is DiceNote.KindName) kindDescriptions[n.kind.ordinal] else note
        Text(
            text = note,
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
            modifier = Modifier.semantics {
                contentDescription = spokenNote
                liveRegion = LiveRegionMode.Polite
            },
        )
    }
}

// ---- 预览 ----

private val sampleHistory = listOf(
    DiceRoll(4, DieKind.D6, listOf(4, 2, 6)),
    DiceRoll(3, DieKind.COIN, listOf(2)),
    DiceRoll(2, DieKind.D20, listOf(17)),
    DiceRoll(1, DieKind.D6, listOf(3, 3)),
)

@Composable
private fun DicePreview(state: DiceUiState) {
    ToolboxTheme(reducedMotion = true) {
        DiceScreen(state, {}, {}, {}, {}, {})
    }
}

@Preview(name = "骰子 · 等你摇", widthDp = 390, heightDp = 1000)
@Composable
private fun DiceIdlePreview() = DicePreview(DiceUiState())

@Preview(name = "骰子 · 滚动中", widthDp = 390, heightDp = 1000)
@Composable
private fun DiceTumblingPreview() = DicePreview(
    DiceUiState(
        count = 3,
        phase = DicePhase.TUMBLING,
        faces = listOf(5, 1, 3),
        history = sampleHistory.drop(1),
        rollCount = 3,
        intensity = 11.2f,
        tumbleMillis = 1460L,
    ),
)

@Preview(name = "骰子 · 结果（3 个 D6）", widthDp = 390, heightDp = 1100)
@Composable
private fun DiceResultPreview() = DicePreview(
    DiceUiState(
        count = 3,
        phase = DicePhase.SETTLED,
        faces = listOf(4, 2, 6),
        history = sampleHistory,
        rollCount = 4,
        intensity = 11.2f,
        tumbleMillis = 1460L,
    ),
)

@Preview(name = "骰子 · 硬币", widthDp = 390, heightDp = 1100)
@Composable
private fun DiceCoinPreview() = DicePreview(
    DiceUiState(
        kind = DieKind.COIN,
        count = 3,
        phase = DicePhase.SETTLED,
        faces = listOf(1),
        history = listOf(DiceRoll(5, DieKind.COIN, listOf(1))) + sampleHistory,
        rollCount = 5,
        tumbleMillis = 600L,
    ),
)

@Preview(name = "骰子 · 加速度计没有读数", widthDp = 390, heightDp = 1000)
@Composable
private fun DiceSensorFailedPreview() = DicePreview(DiceUiState(sensorFailed = true))

@Preview(name = "骰子 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun DiceUnsupportedPreview() = DicePreview(DiceUiState(available = false))

@Preview(name = "骰子 · 360dp 大字体", widthDp = 360, heightDp = 1400, fontScale = 1.5f)
@Composable
private fun DiceNarrowPreview() = DicePreview(
    DiceUiState(
        kind = DieKind.COIN,
        phase = DicePhase.SETTLED,
        faces = listOf(2),
        history = (1..9).map { DiceRoll(10 - it, DieKind.D100, listOf(it * 11, 100 - it)) },
        rollCount = 9,
        intensity = 6.4f,
        tumbleMillis = 900L,
    ),
)

// 历史行最长的情况：六个 D100，明细换行，总和不被挤掉
@Preview(name = "骰子 · 360dp 大字体 · 六个 D100", widthDp = 360, heightDp = 1400, fontScale = 1.5f)
@Composable
private fun DiceNarrowManyPreview() = DicePreview(
    DiceUiState(
        kind = DieKind.D100,
        count = 6,
        phase = DicePhase.SETTLED,
        faces = listOf(37, 82, 5, 91, 64, 100),
        history = (1..9).map { n -> DiceRoll(60 - n, DieKind.D100, List(6) { 100 - n * it }) },
        rollCount = 59,
        intensity = 6.4f,
        tumbleMillis = 900L,
        resultNumber = 59,
    ),
)
