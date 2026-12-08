package dev.toolbox.feature.irlibrary

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.feature.irremote.countdownSeconds
import dev.toolbox.feature.irremote.formatCarrier
import dev.toolbox.feature.irremote.formatClock
import dev.toolbox.feature.irremote.formatKhz
import dev.toolbox.feature.irremote.formatMillis
import dev.toolbox.feature.irremote.formatRanges
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

// 遥控器这一层：页签、按键格（或倒计时）、页签下面的卡片。

@Composable
internal fun RemotePane(state: IrLibraryUiState, open: OpenRemote, actions: IrLibraryActions) {
    val gap = ToolboxDimens.SectionGapCompact
    SegmentedToggle(
        labels = stringArrayResource(R.array.irlibrary_tabs).toList(),
        selectedIndex = state.tab.ordinal,
        onSelect = { actions.onSelectTab(RemoteTab.entries[it]) },
        disabledIndices = state.disabledTabs,
    )
    // 定时在走时读数区换成倒计时；只按「在不在倒计时」过渡，每秒的数字不触发
    PanelSwap(target = state.timer.running, key = { it }, label = "irlibrary-panel") { counting ->
        if (counting) TimerPanel(state) else KeysPanel(state, open, actions)
    }
    val motion = ToolboxTheme.motion
    // 发射失败的说明连同上面的间距一起展开、收起
    FollowedBy(
        value = state.failure,
        gap = gap,
        above = {
            // 切页签：旧的卡片淡出、新的淡入，高度跟着过渡
            AnimatedContent(
                targetState = state.tab,
                modifier = Modifier.fillMaxWidth(),
                transitionSpec = { motion.contentSwap() },
                label = "irlibrary-tab",
            ) { tab ->
                SwapPane(gap) {
                    when (tab) {
                        RemoteTab.KEYS -> KeysSection(state, open, actions)
                        RemoteTab.MACROS -> MacrosSection(state, open, actions)
                        RemoteTab.TIMER -> TimerSection(state, actions)
                    }
                }
            }
        },
    ) {
        NoteBar(text = stringResource(R.string.irlibrary_failure, it), tone = NoteTone.Caution)
    }
}

/** 平时的读数区：遥控器名、发送状态、一句随页签变的提示、按键格。 */
@Composable
private fun KeysPanel(state: IrLibraryUiState, open: OpenRemote, actions: IrLibraryActions) {
    val category = Category.LIGHT_COLOR.color
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // 遥控器名可以用到右边状态以外的全部宽度，放不下才折行；状态贴右
            StatusChip(open.title, modifier = Modifier.weight(1f, fill = false))
            val run = state.macroRun
            Text(
                text = when {
                    run != null -> stringResource(R.string.irlibrary_macro_progress, run.shot + 1, run.total)
                    state.sending -> stringResource(R.string.irlibrary_sending)
                    else -> ""
                },
                style = typography.bodyStrong,
                color = category.onContainerSecondary,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        val hint = when (state.tab) {
            RemoteTab.KEYS -> R.string.irlibrary_hint_keys
            RemoteTab.MACROS -> when {
                state.draft != null -> R.string.irlibrary_hint_editing
                state.macros.isEmpty() -> R.string.irlibrary_hint_no_macros
                else -> R.string.irlibrary_hint_macros
            }
            RemoteTab.TIMER -> R.string.irlibrary_hint_timer
        }
        Text(stringResource(hint), style = typography.label, color = category.onContainerSecondary)
        SignalGrid(state, actions.onCell)
    }
}

/** 定时在走时的读数区：「定时中」、剩余时间、到时发什么。 */
@Composable
private fun TimerPanel(state: IrLibraryUiState) {
    val category = Category.LIGHT_COLOR.color
    val typography = ToolboxTheme.typography
    val seconds = countdownSeconds(state.timer.remainingMillis ?: 0)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(R.string.irlibrary_timer_chip))
        val description = stringResource(R.string.irlibrary_timer_description, (seconds / 60).toInt(), (seconds % 60).toInt())
        HeroReading(
            value = formatClock(seconds),
            unit = null,
            style = typography.readingPanelCompact,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        targetName(state)?.let {
            Text(stringResource(R.string.irlibrary_timer_target, it), style = typography.bodyStrong, color = category.onContainerSecondary)
        }
    }
}

/** 定时要发的东西的名字；宏的名字前加「宏：」。 */
@Composable
private fun targetName(state: IrLibraryUiState): String? {
    val cell = state.targetCell() ?: return null
    return if (cell.key is CellKey.Macro) stringResource(R.string.irlibrary_macro_prefix, cell.name) else cell.name
}

/** 两列的按键格。格子里放什么由页签定（[IrLibraryUiState.cells]）。 */
@Composable
private fun SignalGrid(state: IrLibraryUiState, onCell: (CellKey) -> Unit) {
    val cells = state.cells
    if (cells.isEmpty()) return
    val draft = state.draft
    // 能不能点：宏在执行、定时在走时都不能；编辑中的宏满了也不能再加
    val interactive = when {
        state.busy -> false
        state.tab == RemoteTab.MACROS && draft != null -> draft.canAdd
        else -> true
    }
    val action = stringResource(
        when (state.tab) {
            RemoteTab.KEYS -> R.string.irlibrary_cell_send
            RemoteTab.MACROS -> if (draft != null) R.string.irlibrary_cell_add else R.string.irlibrary_cell_run
            RemoteTab.TIMER -> R.string.irlibrary_cell_pick
        },
    )
    val run = state.macroRun
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
        cells.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                row.forEach { cell ->
                    Box(Modifier.weight(1f)) {
                        val highlighted = when (val k = cell.key) {
                            is CellKey.Signal -> state.tab == RemoteTab.KEYS && state.sendingSignal == k.index ||
                                state.tab == RemoteTab.TIMER && state.timer.target == k
                            is CellKey.Macro -> run?.position == k.position && state.tab == RemoteTab.MACROS ||
                                state.tab == RemoteTab.TIMER && state.timer.target == k
                        }
                        val label = if (cell.key is CellKey.Macro && state.tab == RemoteTab.TIMER) {
                            stringResource(R.string.irlibrary_macro_prefix, cell.name)
                        } else {
                            cell.name
                        }
                        SignalKey(
                            label = label,
                            block = cell.block,
                            ranges = state.carrierRanges,
                            interactive = interactive,
                            highlighted = highlighted,
                            action = action,
                            onClick = { onCell(cell.key) },
                        )
                    }
                }
                if (row.size == 1) Box(Modifier.weight(1f)) {}
            }
        }
    }
}

/**
 * 一个键。可点：浅一层的深色底、深色字；发不了：更淡的底和字，读屏念出原因；正在发、被选中：深底白字。
 * 只点按，不做按住连发。
 */
@Composable
private fun SignalKey(
    label: String,
    block: CellBlock?,
    ranges: List<IntRange>,
    interactive: Boolean,
    highlighted: Boolean,
    action: String,
    onClick: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val blocked = block != null
    val description = if (block != null) stringResource(R.string.irlibrary_cell_unavailable, label, blockText(block, ranges)) else label
    val bg by animateColorAsState(
        targetValue = when {
            blocked -> colors.ink.copy(alpha = 0.05f)
            highlighted -> colors.inkFill
            else -> colors.ink.copy(alpha = 0.1f)
        },
        animationSpec = ToolboxTheme.motion.controlColor(),
        label = "irlibrary-key",
    )
    val fg = when {
        blocked -> colors.ink.copy(alpha = 0.3f)
        highlighted -> colors.onInk
        else -> colors.ink
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .pressable(enabled = interactive && !blocked, onClickLabel = action, onClick = onClick)
            .semantics { contentDescription = description }
            .clip(ToolboxTheme.shapes.row)
            .background(bg)
            .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = ToolboxTheme.typography.secondaryButton,
            color = fg,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/** 发不了的原因，一句话。 */
@Composable
internal fun blockText(block: CellBlock, ranges: List<IntRange>): String = when (block) {
    is CellBlock.UnknownProtocol -> stringResource(R.string.irlibrary_block_unknown, block.label)
    is CellBlock.OutOfRange -> stringResource(R.string.irlibrary_block_range, block.label)
    is CellBlock.TooLong -> stringResource(R.string.irlibrary_block_too_long, formatSeconds(block.totalMicros))
    is CellBlock.Carrier -> if (ranges.isEmpty()) {
        stringResource(R.string.irlibrary_block_carrier_band, formatCarrier(block.hz))
    } else {
        stringResource(R.string.irlibrary_block_carrier, formatCarrier(block.hz), formatRanges(ranges))
    }
    CellBlock.NoEmitter -> stringResource(R.string.irlibrary_block_no_emitter)
    CellBlock.NoRanges -> stringResource(R.string.irlibrary_block_no_ranges)
    is CellBlock.MacroStep -> stringResource(R.string.irlibrary_block_macro_step, block.stepIndex + 1)
}

/** 微秒写成秒，一位小数：2 400 000 →「2.4」。 */
private fun formatSeconds(micros: Long): String = formatMillis(micros / 1000)

// ── 按键页签 ──

@Composable
private fun KeysSection(state: IrLibraryUiState, open: OpenRemote, actions: IrLibraryActions) {
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(stringResource(R.string.irlibrary_reading_keys), open.signals.size.toString(), size = ReadingCardSize.Small)
        ReadingCard(
            stringResource(R.string.irlibrary_reading_protocol),
            when {
                open.signals.isEmpty() -> missing
                else -> open.protocol ?: stringResource(R.string.irlibrary_raw_protocol)
            },
            numeric = false,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            stringResource(R.string.irlibrary_reading_carrier),
            open.carriers.joinToString(" / ") { formatKhz(it) }.ifEmpty { missing },
            caption = stringResource(R.string.irlibrary_caption_khz),
            size = ReadingCardSize.Small,
        )
    }
    if (open.lost) {
        NoteBar(text = stringResource(R.string.irlibrary_lost), tone = NoteTone.Caution)
    }
    if (open.blockSummary.isNotEmpty()) {
        val lines = open.blockSummary.map { (block, n) ->
            stringResource(R.string.irlibrary_block_count, blockText(block, state.carrierRanges), n)
        }
        NoteBar(text = lines.joinToString("\n"), label = stringResource(R.string.irlibrary_block_label), tone = NoteTone.Caution)
    }
    ControlCard(
        title = stringResource(R.string.irlibrary_remote_title),
        trailing = {
            SmallPillButton(
                text = stringResource(if (state.deleteArmed) R.string.irlibrary_delete_confirm else R.string.irlibrary_delete),
                onClick = actions.onDeleteRemote,
                enabled = !state.busy,
                containerColor = colors.track,
            )
        },
    ) {
        val file = open.entry.fileName
        Text(
            if (file.isEmpty()) {
                stringResource(R.string.irlibrary_remote_source_unknown)
            } else {
                stringResource(R.string.irlibrary_remote_source, file)
            },
            style = ToolboxTheme.typography.note,
            color = colors.inkSecondary,
        )
    }
}

// ── 宏页签 ──

@Composable
private fun MacrosSection(state: IrLibraryUiState, open: OpenRemote, actions: IrLibraryActions) {
    val draft = state.draft
    if (draft != null) {
        DraftCard(draft, open, actions)
    } else {
        MacroListCard(state, actions)
    }
}

@Composable
private fun MacroListCard(state: IrLibraryUiState, actions: IrLibraryActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.irlibrary_macros_title)) {
        val summaries = state.macroSummaries
        if (summaries.isEmpty()) {
            Text(stringResource(R.string.irlibrary_macros_empty), style = typography.note, color = colors.inkSecondary)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                summaries.forEachIndexed { position, summary ->
                    MacroRow(
                        summary = summary,
                        armed = state.macroDeleteArmed == position,
                        enabled = !state.busy,
                        ranges = state.carrierRanges,
                        onDelete = { actions.onDeleteMacro(position) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MacroRow(summary: MacroSummary, armed: Boolean, enabled: Boolean, ranges: List<IntRange>, onDelete: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val divider = colors.background
    val estimate = summary.estimatedMillis
    val caption = when {
        estimate != null -> stringResource(R.string.irlibrary_macro_caption, summary.steps, formatEstimateSeconds(estimate))
        summary.block != null -> stringResource(R.string.irlibrary_macro_caption_blocked, summary.steps, blockText(summary.block, ranges))
        else -> ""
    }
    // 点过一次以后按钮写着「确认删除」，读屏也要念出再点就真删
    val deleteDescription = stringResource(
        if (armed) R.string.irlibrary_macro_delete_confirm_description else R.string.irlibrary_macro_delete_description,
        summary.name,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .padding(top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(summary.name, style = typography.bodyStrong, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        SmallPillButton(
            text = stringResource(if (armed) R.string.irlibrary_delete_confirm else R.string.irlibrary_delete),
            onClick = onDelete,
            enabled = enabled,
            containerColor = colors.track,
            modifier = Modifier.semantics { contentDescription = deleteDescription },
        )
    }
}

/** 编辑中的宏：名字、已加的步骤、最后一步的次数和等待、撤销。 */
@Composable
private fun DraftCard(draft: MacroDraft, open: OpenRemote, actions: IrLibraryActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.irlibrary_draft_title)) {
        NameField(draft.name, actions.onDraftName)
        if (draft.steps.isEmpty()) {
            Text(stringResource(R.string.irlibrary_draft_empty), style = typography.note, color = colors.inkSecondary)
        } else {
            draft.steps.forEachIndexed { i, step ->
                Text(
                    stringResource(
                        R.string.irlibrary_draft_step,
                        i + 1,
                        open.signals.getOrNull(step.signalIndex)?.name.orEmpty(),
                        step.times,
                        formatGapSeconds(step.gapMillis),
                    ),
                    style = typography.note,
                    color = colors.ink,
                )
            }
        }
        if (!draft.canAdd) {
            Text(stringResource(R.string.irlibrary_draft_full, MAX_MACRO_STEPS), style = typography.note, color = colors.inkSecondary)
        }
        val last = draft.last
        if (last != null) {
            StepperRow(
                value = last.times.toString(),
                caption = stringResource(R.string.irlibrary_draft_times_caption),
                onDecrement = { actions.onDraftTimes(false) },
                onIncrement = { actions.onDraftTimes(true) },
                canDecrement = last.times > 1,
                canIncrement = last.times < MAX_STEP_TIMES,
                decrementContentDescription = stringResource(R.string.irlibrary_draft_times_fewer),
                incrementContentDescription = stringResource(R.string.irlibrary_draft_times_more),
            )
            StepperRow(
                value = formatGapSeconds(last.gapMillis),
                caption = stringResource(R.string.irlibrary_draft_gap_caption),
                onDecrement = { actions.onDraftGap(false) },
                onIncrement = { actions.onDraftGap(true) },
                canDecrement = draft.lastGapIndex > 0,
                canIncrement = draft.lastGapIndex < GAP_LADDER_MILLIS.lastIndex,
                decrementContentDescription = stringResource(R.string.irlibrary_draft_gap_shorter),
                incrementContentDescription = stringResource(R.string.irlibrary_draft_gap_longer),
            )
        }
        PillRow {
            SmallPillButton(
                text = stringResource(R.string.irlibrary_draft_undo),
                onClick = actions.onDraftUndo,
                enabled = draft.steps.isNotEmpty(),
                containerColor = colors.track,
            )
        }
    }
}

/** 宏名的输入框（写法同蓝牙扫描的搜索框），最多 [MAX_MACRO_NAME] 个字。 */
@Composable
private fun NameField(initial: String, onName: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(initial)
    val latest by rememberUpdatedState(onName)
    val focus = LocalFocusManager.current
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { latest(it) }
    }
    val description = stringResource(R.string.irlibrary_draft_name_description)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .clip(ToolboxTheme.shapes.card)
            .background(colors.track)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (field.text.isEmpty()) {
            Text(stringResource(R.string.irlibrary_draft_name_hint), style = typography.bodyStrong, color = colors.inkSecondary)
        }
        BasicTextField(
            state = field,
            textStyle = typography.bodyStrong.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = NameLimit,
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            onKeyboardAction = KeyboardActionHandler { focus.clearFocus() },
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        )
    }
}

/** 宏名最多 [MAX_MACRO_NAME] 个字，换行换成空格。 */
private object NameLimit : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = original.replace('\n', ' ').take(MAX_MACRO_NAME)
        if (clean != original) replace(0, length, clean)
    }
}

// ── 定时页签 ──

@Composable
private fun TimerSection(state: IrLibraryUiState, actions: IrLibraryActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val timer = state.timer
    ControlCard(title = stringResource(R.string.irlibrary_timer_title)) {
        val name = targetName(state)
        Text(
            if (name != null) stringResource(R.string.irlibrary_timer_target, name) else stringResource(R.string.irlibrary_timer_none),
            style = typography.bodyStrong,
            color = if (name != null) colors.ink else colors.inkSecondary,
        )
        StepperRow(
            value = timer.minutes.toString(),
            caption = stringResource(R.string.irlibrary_timer_minutes_caption),
            onDecrement = { actions.onTimerMinutes(false) },
            onIncrement = { actions.onTimerMinutes(true) },
            canDecrement = !timer.running && timer.minutesIndex > 0,
            canIncrement = !timer.running && timer.minutesIndex < TIMER_MINUTES_LADDER.lastIndex,
            decrementContentDescription = stringResource(R.string.irlibrary_timer_earlier),
            incrementContentDescription = stringResource(R.string.irlibrary_timer_later),
        )
        if (timer.outcome == TimerOutcome.SENT) {
            Text(stringResource(R.string.irlibrary_timer_sent), style = typography.note, color = colors.inkSecondary)
        }
    }
    if (timer.outcome == TimerOutcome.CANCELLED) {
        NoteBar(text = stringResource(R.string.irlibrary_timer_cancelled), tone = NoteTone.Caution)
    }
    NoteBar(text = stringResource(R.string.irlibrary_timer_caution), label = stringResource(R.string.ui_note_caution))
}
