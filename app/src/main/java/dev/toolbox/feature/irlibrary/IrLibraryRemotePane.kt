package dev.toolbox.feature.irlibrary

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.feature.irremote.PanelSignal
import dev.toolbox.feature.irremote.formatCarrier
import dev.toolbox.feature.irremote.formatMillis
import dev.toolbox.feature.irremote.formatRanges
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.DeleteConfirm
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

// 打开的文件这一层（主读数区由红外发射页画在最上面，见 [librarySignal]）。
// 平时：白卡片里是按键格，标题是文件名，点键就发；下面是发不了的说明。
// 编辑时（底栏「编辑」）：上面一张卡片改文件名、改选中的键的名字、删键、删文件；按键格里点键是选中它。

@Composable
internal fun RemotePane(state: IrLibraryUiState, open: OpenRemote, actions: IrLibraryActions) {
    if (open.signals.isNotEmpty() || state.editing) {
        val motion = ToolboxTheme.motion
        val gap = ToolboxDimens.SectionGapCompact
        // 编辑卡收起时照旧画编辑中的样子
        val editing = rememberLastNonNull(state.takeIf { it.editing })
        val lines = open.blockSummary.map { (block, n) ->
            stringResource(R.string.irlibrary_block_count, blockText(block, state.carrierRanges), n)
        }
        // 编辑卡、发不了的说明连同间距一起展开、收起
        Column(Modifier.fillMaxWidth()) {
            AnimatedVisibility(visible = state.editing, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                if (editing != null) {
                    Box(Modifier.padding(bottom = gap)) { EditCard(editing, editing.open ?: open, actions) }
                }
            }
            FollowedBy(
                value = lines.joinToString("\n").takeIf { !state.editing && lines.isNotEmpty() },
                gap = gap,
                above = {
                    if (open.signals.isNotEmpty()) {
                        // 编辑时不写标题，卡片高度平滑变
                        ControlCard(
                            title = if (state.editing) null else open.title,
                            modifier = Modifier.animateContentSize(motion.layoutChange(IntSize.VisibilityThreshold)),
                        ) {
                            SignalGrid(state, open, actions.onSignal)
                        }
                    }
                },
            ) {
                NoteBar(text = it, label = stringResource(R.string.irlibrary_block_label), tone = NoteTone.Caution)
            }
        }
    }
    // 文件读不出来时不能编辑，只能在这里删掉
    if (open.lost) {
        ControlCard {
            DeleteFileButton(actions)
        }
    }
}

/**
 * 「文件」的主读数区：编辑时画选中的键，平时画最近一次发出去的键（回到列表也留着）。键名写在第一行最前面。
 * 发射失败、改动没存上、打开的文件读不出来时，最下面一行写原因。
 */
@Composable
internal fun librarySignal(state: IrLibraryUiState): PanelSignal {
    val signal = state.shown
    val last = state.lastSent
    return PanelSignal(
        view = remember(signal) { signal?.view() },
        protocol = signal?.let { it.protocol ?: stringResource(R.string.irlibrary_raw_protocol) },
        name = signal?.name,
        lead = when {
            state.editing && signal != null -> stringResource(R.string.irlibrary_panel_selected_description, signal.name)
            !state.editing && last != null -> stringResource(R.string.irlibrary_panel_sent_description, last.remoteTitle, last.signal.name)
            else -> stringResource(R.string.irlibrary_panel_idle_description)
        },
        note = when {
            state.failure != null -> stringResource(R.string.irlibrary_failure, state.failure)
            state.writeFailed -> stringResource(R.string.irlibrary_write_failed)
            state.open?.lost == true -> stringResource(R.string.irlibrary_lost)
            else -> null
        },
        // 不用键名认：改名时每打一个字都会变
        key = if (state.editing) state.selectedKey else last?.let { it.remoteId to it.signal.signal },
    )
}

/** 编辑卡片：文件名、键名并排两格，下面删键、删文件。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditCard(state: IrLibraryUiState, open: OpenRemote, actions: IrLibraryActions) {
    val colors = ToolboxTheme.colors
    val selectedIndex = state.selectedKey
    val selected = state.selected
    ControlCard {
        Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
            // 打开另一个文件时重建，里面是那个文件的名字
            key(open.id) {
                IrNameField(
                    label = stringResource(R.string.irlibrary_title_field),
                    text = open.title,
                    placeholder = open.title,
                    onText = actions.onRenameRemote,
                    maxLength = MAX_TITLE,
                    modifier = Modifier.weight(1f),
                )
            }
            // 换了选中的键就重建，里面是那个键的名字
            key(open.id, selectedIndex) {
                IrNameField(
                    label = stringResource(R.string.irlibrary_key_field),
                    text = selected?.name.orEmpty(),
                    placeholder = selected?.name ?: stringResource(R.string.value_missing),
                    onText = { text -> if (selectedIndex != null) actions.onRenameSignal(selectedIndex, text) },
                    maxLength = MAX_SIGNAL_NAME,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SmallPillButton(
                text = stringResource(R.string.irlibrary_delete_key),
                onClick = { actions.onAskDelete(DeleteTarget.KEY) },
                enabled = selected != null && open.signals.size > 1,
                containerColor = colors.track,
            )
            DeleteFileButton(actions)
        }
    }
}

@Composable
private fun DeleteFileButton(actions: IrLibraryActions) =
    SmallPillButton(stringResource(R.string.irlibrary_delete), { actions.onAskDelete(DeleteTarget.REMOTE) }, containerColor = ToolboxTheme.colors.track)

/** 删文件、删键前再问一次。放在红外发射页的弹层里。 */
@Composable
internal fun LibraryDeleteConfirm(state: IrLibraryUiState, actions: IrLibraryActions) = DeleteConfirm(
    visible = state.asking != null,
    question = when (state.asking) {
        DeleteTarget.KEY -> stringResource(R.string.irlibrary_delete_key_question, state.selected?.name.orEmpty())
        else -> stringResource(R.string.irlibrary_delete_question, state.open?.title.orEmpty())
    },
    onDelete = actions.onDelete,
    onDismiss = { actions.onAskDelete(null) },
)

/** 两列的按键格，一个信号一格。平时点一下发一次；编辑时点一下选中。 */
@Composable
private fun SignalGrid(state: IrLibraryUiState, open: OpenRemote, onSignal: (Int) -> Unit) {
    val signals = open.signals
    if (signals.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
        signals.withIndex().chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                row.forEach { (index, signal) ->
                    Box(Modifier.weight(1f)) {
                        SignalKey(
                            label = signal.name,
                            block = signal.block,
                            ranges = state.carrierRanges,
                            editing = state.editing,
                            highlighted = if (state.editing) state.selectedKey == index else state.sendingSignal == index,
                            onClick = { onSignal(index) },
                        )
                    }
                }
                if (row.size == 1) Box(Modifier.weight(1f)) {}
            }
        }
    }
}

/**
 * 一个键。可点：灰底深色字；发不了：更淡的底和字，读屏念出原因；正在发、编辑时选中：深底白字。
 * 只点按，不做按住连发。编辑时发不了的键也能选中（可以改名、删掉）。
 */
@Composable
private fun SignalKey(
    label: String,
    block: CellBlock?,
    ranges: List<IntRange>,
    editing: Boolean,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val faded = block != null && !highlighted
    val description = if (block != null) stringResource(R.string.irlibrary_cell_unavailable, label, blockText(block, ranges)) else label
    val bg by animateColorAsState(
        targetValue = when {
            highlighted -> colors.inkFill
            faded -> colors.track.copy(alpha = 0.5f)
            else -> colors.track
        },
        animationSpec = ToolboxTheme.motion.controlColor(),
        label = "irlibrary-key",
    )
    val fg by animateColorAsState(
        targetValue = when {
            highlighted -> colors.onInk
            faded -> colors.ink.copy(alpha = 0.3f)
            else -> colors.ink
        },
        animationSpec = ToolboxTheme.motion.controlColor(),
        label = "irlibrary-key-text",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .pressable(
                enabled = editing || block == null,
                onClickLabel = stringResource(if (editing) R.string.irlibrary_cell_select else R.string.irlibrary_cell_send),
                onClick = onClick,
            )
            .semantics {
                contentDescription = description
                if (editing) selected = highlighted
            }
            .background(bg, ToolboxTheme.shapes.row)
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
    is CellBlock.TooLong -> stringResource(R.string.irlibrary_block_too_long, formatMillis(block.totalMicros / 1000))
    is CellBlock.Carrier -> if (ranges.isEmpty()) {
        stringResource(R.string.irlibrary_block_carrier_band, formatCarrier(block.hz))
    } else {
        stringResource(R.string.irlibrary_block_carrier, formatCarrier(block.hz), formatRanges(ranges))
    }
    CellBlock.NoEmitter -> stringResource(R.string.irlibrary_block_no_emitter)
    CellBlock.NoRanges -> stringResource(R.string.irlibrary_block_no_ranges)
}
