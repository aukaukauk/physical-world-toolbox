package dev.toolbox.feature.irlibrary

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.feature.irremote.formatCarrier
import dev.toolbox.feature.irremote.formatMillis
import dev.toolbox.feature.irremote.formatRanges
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

// 遥控器这一层：分类色读数区显示遥控器名和刚发的键（出错、文件丢了也在这里说），
// 下面白卡片里是按键格，再下面是发不了的说明和「这个遥控器」卡片（来源文件、删除）。

@Composable
internal fun RemotePane(state: IrLibraryUiState, open: OpenRemote, actions: IrLibraryActions) {
    SentPanel(state, open)
    if (open.signals.isNotEmpty()) {
        ControlCard(description = stringResource(R.string.irlibrary_keys_description)) {
            SignalGrid(state, open, actions.onSignal)
        }
    }
    if (open.blockSummary.isNotEmpty()) {
        val lines = open.blockSummary.map { (block, n) ->
            stringResource(R.string.irlibrary_block_count, blockText(block, state.carrierRanges), n)
        }
        NoteBar(text = lines.joinToString("\n"), label = stringResource(R.string.irlibrary_block_label), tone = NoteTone.Caution)
    }
    RemoteCard(state, open, actions)
}

/**
 * 主读数区：上面一行是遥控器名，中间大字是最近一次发出去的键（没发过是「—」），
 * 下面一行是这个键的协议和载波；没发过时是遥控器的键数和协议。发射失败、文件读不出来时这一行换成原因。
 */
@Composable
private fun SentPanel(state: IrLibraryUiState, open: OpenRemote) {
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val last = state.lastSignal?.let { open.signals.getOrNull(it) }
    val name = last?.name ?: stringResource(R.string.value_missing)
    val detail = if (last != null) {
        signalCaption(last)
    } else {
        stringResource(
            R.string.irlibrary_row_caption,
            open.entry.count,
            open.entry.protocol ?: stringResource(R.string.irlibrary_raw_protocol),
        )
    }
    val problem = when {
        state.failure != null -> stringResource(R.string.irlibrary_failure, state.failure)
        open.lost -> stringResource(R.string.irlibrary_lost)
        else -> null
    }
    val description = if (last != null) {
        stringResource(R.string.irlibrary_panel_sent_description, open.title, last.name, detail)
    } else {
        stringResource(R.string.irlibrary_panel_idle_description, open.title, detail)
    } + (problem?.let { "，$it" } ?: "")
    InstrumentPanel(
        containerColor = category.container,
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = description
            liveRegion = LiveRegionMode.Polite
        },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(open.title, style = typography.bodyStrong, color = category.onContainerSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            name,
            style = typography.displayTitle,
            color = colors.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 6.dp),
        )
        Text(
            problem ?: detail,
            style = typography.bodyStrong,
            color = if (problem != null) colors.ink else category.onContainerSecondary,
        )
    }
}

/** 一个键的协议和载波：「NEC · 38 kHz」；原始码写「原始码」。 */
@Composable
private fun signalCaption(info: SignalInfo): String {
    val protocol = info.protocol ?: stringResource(R.string.irlibrary_raw_protocol)
    val hz = info.carrierHz ?: return protocol
    return stringResource(R.string.irlibrary_signal_caption, protocol, formatCarrier(hz))
}

/** 这个遥控器从哪个文件来，和删除。 */
@Composable
private fun RemoteCard(state: IrLibraryUiState, open: OpenRemote, actions: IrLibraryActions) {
    val colors = ToolboxTheme.colors
    ControlCard(
        title = stringResource(R.string.irlibrary_remote_title),
        trailing = {
            SmallPillButton(
                text = stringResource(if (state.deleteArmed) R.string.irlibrary_delete_confirm else R.string.irlibrary_delete),
                onClick = actions.onDeleteRemote,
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

/** 两列的按键格，一个信号一格，点一下发一次。 */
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
                            highlighted = state.sendingSignal == index,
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
 * 一个键。可点：灰底深色字；发不了：更淡的底和字，读屏念出原因；正在发：深底白字。
 * 只点按，不做按住连发。
 */
@Composable
private fun SignalKey(
    label: String,
    block: CellBlock?,
    ranges: List<IntRange>,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val blocked = block != null
    val description = if (block != null) stringResource(R.string.irlibrary_cell_unavailable, label, blockText(block, ranges)) else label
    val bg by animateColorAsState(
        targetValue = when {
            highlighted -> colors.inkFill
            blocked -> colors.track.copy(alpha = 0.5f)
            else -> colors.track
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
            .pressable(enabled = !blocked, onClickLabel = stringResource(R.string.irlibrary_cell_send), onClick = onClick)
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
    is CellBlock.TooLong -> stringResource(R.string.irlibrary_block_too_long, formatMillis(block.totalMicros / 1000))
    is CellBlock.Carrier -> if (ranges.isEmpty()) {
        stringResource(R.string.irlibrary_block_carrier_band, formatCarrier(block.hz))
    } else {
        stringResource(R.string.irlibrary_block_carrier, formatCarrier(block.hz), formatRanges(ranges))
    }
    CellBlock.NoEmitter -> stringResource(R.string.irlibrary_block_no_emitter)
    CellBlock.NoRanges -> stringResource(R.string.irlibrary_block_no_ranges)
}
