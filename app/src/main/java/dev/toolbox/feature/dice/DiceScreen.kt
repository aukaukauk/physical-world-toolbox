package dev.toolbox.feature.dice

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CircleIconButton
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PlainStepper
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.LocalToolboxHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 骰子入口。签名固定，导航图直接调用。 */
@Composable
fun DiceRoute(nav: AppNavigator) {
    val resources = LocalContext.current.applicationContext.resources
    val vm = appViewModel { c ->
        DiceViewModel(c.sources, c.options.of(ToolId.DICE), seed = { resources.openRawResource(R.raw.noiserng_seed).use { it.readBytes() } })
    }
    val state by vm.state.collectAsStateWhenSettled()
    val haptics by rememberUpdatedState(LocalToolboxHaptics.current)
    // 摇的时候骰子撞盒壁，一下一下传到手上
    LaunchedEffect(vm) {
        vm.knocks.collect { hard -> haptics.perform(if (hard) HapticKind.KNOCK_HARD else HapticKind.KNOCK, "dice.knock") }
    }
    val actions = remember(vm, nav) {
        DiceActions(
            onBack = nav::back,
            onRoll = vm::roll,
            onFling = vm::fling,
            // 停住、出结果的那一刻确认一下。动画只在前台走，不会在后台补振
            onStopped = { number ->
                vm.onStopped(number)
                haptics.perform(HapticKind.CONFIRM, "dice")
            },
            onAdd = vm::add,
            onRemove = vm::remove,
            onToggleHeld = vm::toggleHeld,
            onModifier = vm::changeModifier,
            onPick = vm::select,
            onClear = vm::clear,
            onUndo = vm::undo,
        )
    }
    DiceScreen(state, actions)
}

/** 骰子页的动作。 */
class DiceActions(
    val onBack: () -> Unit,
    val onRoll: () -> Unit,
    val onFling: (angle: Float, strength: Float) -> Unit,
    val onStopped: (throwNumber: Int) -> Unit,
    val onAdd: (DieKind) -> Unit,
    val onRemove: (id: Int) -> Unit,
    val onToggleHeld: (id: Int) -> Unit,
    val onModifier: (delta: Int) -> Unit,
    val onPick: (DicePick) -> Unit,
    val onClear: () -> Unit,
    val onUndo: () -> Unit,
)

/**
 * 骰子页（无状态）。上面是盘，点下面的骰子栏往盘里加；再下面是加减的数和怎么取。
 * 只说几颗、几面、加减多少，不带任何一种游戏的说法。
 */
@Composable
fun DiceScreen(state: DiceUiState, actions: DiceActions) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    ToolScaffold(
        title = stringResource(R.string.tool_dice),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.dice_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.anyHeld && state.canRoll) R.string.dice_roll_rest else R.string.dice_roll),
                        onClick = actions.onRoll,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = state.canRoll,
                    )
                },
                secondary = {
                    SecondaryActionButton(stringResource(R.string.dice_undo), actions.onUndo, enabled = state.canUndo)
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = Category.OTHER.color.container,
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
        TrayPanel(state, actions)
        DiceDock(state, actions)
        Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap), verticalAlignment = Alignment.CenterVertically) {
            PlainStepper(
                value = DiceMath.formatModifier(state.modifier),
                onDecrement = { actions.onModifier(-1) },
                onIncrement = { actions.onModifier(1) },
                modifier = Modifier.weight(1f),
                canDecrement = state.modifier > -DiceMath.MAX_MODIFIER,
                canIncrement = state.modifier < DiceMath.MAX_MODIFIER,
            )
            OptionGroup(
                labels = stringArrayResource(R.array.dice_picks).toList(),
                selectedIndex = state.pick.ordinal,
                onSelect = { actions.onPick(DicePick.entries[it]) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 主读数区：左上角是结果和盘里有什么，下面整块是盘。 */
@Composable
private fun TrayPanel(state: DiceUiState, actions: DiceActions) {
    val category = Category.OTHER.color
    val description = trayDescription(state)
    val names = stringArrayResource(R.array.dice_kind_descriptions)
    val holdLabel = stringResource(R.string.dice_action_hold)
    val releaseLabel = stringResource(R.string.dice_action_release)
    // 读屏点不中盘里的某一颗：每颗给一个动作
    val holdActions = if (state.phase != DicePhase.RESTING) {
        emptyList()
    } else {
        state.dice.filter { it.face != null }.map { die ->
            CustomAccessibilityAction("${if (die.held) releaseLabel else holdLabel} ${names[die.kind.ordinal]} ${die.face}") {
                actions.onToggleHeld(die.id)
                true
            }
        }
    }
    // 底色和圆角由盘自己画
    Box(Modifier.fillMaxWidth().height(PanelHeight)) {
        DiceTray(
            state = state,
            topInset = ReadingHeight,
            onToggleHeld = actions.onToggleHeld,
            onRemove = actions.onRemove,
            onFling = actions.onFling,
            onStopped = actions.onStopped,
            modifier = Modifier.fillMaxSize().clearAndSetSemantics {
                contentDescription = description
                liveRegion = LiveRegionMode.Polite
                customActions = holdActions
            },
        )
        Column(Modifier.padding(start = 22.dp, top = 18.dp, end = 22.dp).clearAndSetSemantics { }) {
            Total(state)
            NumericText(
                DiceMath.formula(state.dice.map { it.kind }, state.modifier),
                style = ToolboxTheme.typography.readingRow,
                color = category.onContainerSecondary,
                // 和大字的字形左边对齐
                modifier = Modifier.padding(start = 3.dp),
            )
        }
        // 离「撤回」远远的，免得两个按错；半透明，不和结果抢
        AnimatedVisibility(
            visible = state.canClear,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 16.dp),
            enter = ToolboxTheme.motion.fadeEnter(),
            exit = ToolboxTheme.motion.fadeExit(),
        ) {
            CircleIconButton(
                icon = ToolboxIcons.Trash,
                onClick = actions.onClear,
                contentDescription = stringResource(R.string.dice_clear),
                containerColor = ToolboxTheme.colors.card.copy(alpha = 0.5f),
                iconSize = 24.dp,
            )
        }
    }
}

/** 结果。掷出去时旧的淡掉，停住了新的淡进来；滚着的时候什么都不写。 */
@Composable
private fun Total(state: DiceUiState) {
    val resting = state.phase == DicePhase.RESTING
    val alpha by animateFloatAsState(if (resting) 1f else 0f, ToolboxTheme.motion.controlColor(), label = "dice-total")
    val text = state.total?.let(DiceMath::formatTotal) ?: stringResource(R.string.value_missing)
    // 淡出的过程中还是旧的数
    val last = remember { arrayOf(text) }
    if (resting) last[0] = text
    HeroReading(
        value = last[0],
        unit = null,
        style = ToolboxTheme.typography.readingPanelCompact,
        modifier = Modifier.graphicsLayer { this.alpha = alpha },
    )
}

@Composable
private fun trayDescription(state: DiceUiState): String {
    val names = stringArrayResource(R.array.dice_kind_descriptions)
    val total = state.total
    return when {
        state.phase != DicePhase.RESTING -> stringResource(R.string.dice_description_rolling)
        state.dice.isEmpty() -> stringResource(R.string.dice_description_empty)
        total == null -> stringResource(R.string.dice_description_waiting, state.dice.joinToString("、") { names[it.kind.ordinal] })
        else -> stringResource(
            R.string.dice_description_result,
            // 点数一样的两把念的话也不一样，读屏才会再念一遍
            state.lastThrow?.number ?: 1,
            DiceMath.formatTotal(total),
            state.dice.joinToString("、") { "${names[it.kind.ordinal]} ${it.face}" },
        )
    }
}

/** 骰子栏：点一下往盘里加一颗，长按拿掉一颗，角上是盘里有几颗。 */
@Composable
private fun DiceDock(state: DiceUiState, actions: DiceActions) {
    val palette = rememberDicePalette()
    Row(
        Modifier
            .fillMaxWidth()
            .height(DockHeight)
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.card)
            .padding(horizontal = 6.dp),
    ) {
        DieKind.entries.forEach { kind ->
            DockCell(
                kind = kind,
                count = state.count(kind),
                enabled = state.canAdd,
                palette = palette,
                onAdd = { actions.onAdd(kind) },
                onRemoveOne = { state.dice.lastOrNull { it.kind == kind }?.let { actions.onRemove(it.id) } },
            )
        }
    }
}

@Composable
private fun RowScope.DockCell(
    kind: DieKind,
    count: Int,
    enabled: Boolean,
    palette: DicePalette,
    onAdd: () -> Unit,
    onRemoveOne: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val name = stringArrayResource(R.array.dice_kind_descriptions)[kind.ordinal]
    val countText = stringResource(R.string.dice_dock_count, count)
    val lit by animateFloatAsState(if (count > 0) 1f else 0f, ToolboxTheme.motion.controlColor(), label = "dock-lit")
    val spent by animateFloatAsState(if (enabled) 0f else 1f, ToolboxTheme.motion.controlColor(), label = "dock-spent")
    val badge by animateFloatAsState(if (count > 0) 1f else 0f, ToolboxTheme.motion.control(), label = "dock-badge")
    val last = remember { intArrayOf(count) }
    if (count > 0) last[0] = count
    Box(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .pressable(
                onClickLabel = stringResource(R.string.dice_dock_add),
                onLongClickLabel = stringResource(R.string.dice_dock_remove),
                onLongClick = onRemoveOne,
                onClick = { if (enabled) onAdd() },
            )
            .clearAndSetSemantics {
                contentDescription = name
                stateDescription = countText
            },
        contentAlignment = Alignment.Center,
    ) {
        val mark = stringArrayResource(R.array.dice_kinds)[kind.ordinal]
        Spacer(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val round = DockRound.toPx()
                    val path = Path()
                    DockShape.corners(kind, DockSide.toPx(), round).forEachIndexed { i, (x, y) ->
                        if (i == 0) path.moveTo(size.width / 2 + x, size.height / 2 + y) else path.lineTo(size.width / 2 + x, size.height / 2 + y)
                    }
                    path.close()
                    val rim = Stroke(2 * round, join = StrokeJoin.Round)
                    onDrawBehind {
                        val color = lerp(lerp(palette.container, colors.card, spent * DOCK_SPENT), palette.held.light, lit)
                        drawPath(path, color)
                        drawPath(path, color, style = rim)
                    }
                },
        )
        NumericText(
            mark,
            // 三角形上窄下宽，数字放低一点才在中间
            Modifier.offset(y = if (kind == DieKind.D4) 4.5.dp else 0.dp),
            style = if (mark.length > 2) ToolboxTheme.typography.numericLabel else ToolboxTheme.typography.readingInline,
            color = lerp(lerp(palette.deep, palette.container, spent * DOCK_SPENT), palette.held.ink, lit),
        )
        Box(
            Modifier
                .offset(x = 15.dp, y = (-17).dp)
                .graphicsLayer {
                    scaleX = badge
                    scaleY = badge
                }
                .size(21.dp)
                .border(1.5.dp, colors.card, CircleShape)
                .padding(1.5.dp)
                .background(colors.inkFill, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            NumericText(last[0].toString(), style = ToolboxTheme.typography.numericCaption, color = colors.onInk)
        }
    }
}

private val PanelHeight = 404.dp

/** 盘的上面给结果和算式留的高度，骰子不停在这里。 */
private val ReadingHeight = 124.dp
private val DockHeight = 72.dp

/** 骰子栏里每个图标的面积和这么大的方块一样。 */
private val DockSide = 31.dp
private val DockRound = 3.dp

/** 盘放满、加不进去时，骰子栏里没用到的几种淡下去多少。 */
private const val DOCK_SPENT = 0.6f

// ── 预览 ──

@Composable
private fun DicePreviewFrame(state: DiceUiState) = ToolboxTheme(reducedMotion = true) {
    DiceScreen(state, DiceActions({}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}))
}

private fun rolled(vararg dice: Pair<DieKind, Int>, held: Set<Int> = emptySet()) =
    dice.mapIndexed { i, (kind, face) -> TrayDie(i, kind, face, i in held) }

@Preview(name = "混着掷", widthDp = 390, heightDp = 844)
@Composable
private fun DiceMixedPreview() = DicePreviewFrame(
    DiceUiState(rolled(DieKind.D8 to 7, DieKind.D6 to 5, DieKind.D6 to 2, DieKind.D4 to 3), modifier = 4),
)

@Preview(name = "留下几颗", widthDp = 390, heightDp = 844)
@Composable
private fun DiceHeldPreview() = DicePreviewFrame(
    DiceUiState(rolled(DieKind.D6 to 6, DieKind.D6 to 6, DieKind.D6 to 3, DieKind.D6 to 5, DieKind.D6 to 2, held = setOf(0, 1))),
)

@Preview(name = "取最高", widthDp = 390, heightDp = 844)
@Composable
private fun DiceHighestPreview() = DicePreviewFrame(
    DiceUiState(rolled(DieKind.D20 to 8, DieKind.D20 to 14), modifier = -2, pick = DicePick.HIGHEST),
)

@Preview(name = "放满 · 有百面骰", widthDp = 390, heightDp = 844)
@Composable
private fun DiceFullPreview() = DicePreviewFrame(
    DiceUiState(
        rolled(
            DieKind.D4 to 1, DieKind.D6 to 4, DieKind.D8 to 8, DieKind.D10 to 10, DieKind.D10 to 6, DieKind.D12 to 9,
            DieKind.D12 to 12, DieKind.D20 to 20, DieKind.D20 to 1, DieKind.D20 to 11, DieKind.D100 to 90,
        ),
    ),
)

@Preview(name = "百面骰", widthDp = 390, heightDp = 844)
@Composable
private fun DiceHundredPreview() = DicePreviewFrame(
    DiceUiState(rolled(DieKind.D100 to 73, DieKind.D20 to 14, DieKind.D100 to 100, DieKind.D100 to 6, held = setOf(3))),
)

@Preview(name = "还没掷", widthDp = 390, heightDp = 844)
@Composable
private fun DiceWaitingPreview() = DicePreviewFrame(DiceUiState.restore(null, 0, DicePick.SUM))

@Preview(name = "盘是空的", widthDp = 390, heightDp = 844)
@Composable
private fun DiceEmptyPreview() = DicePreviewFrame(DiceUiState())

@Preview(name = "360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun DiceLargeFontPreview() = DicePreviewFrame(
    DiceUiState(rolled(DieKind.D20 to 17, DieKind.D12 to 6, DieKind.D100 to 100), modifier = 12),
)
