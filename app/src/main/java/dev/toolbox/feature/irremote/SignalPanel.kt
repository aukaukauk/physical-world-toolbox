package dev.toolbox.feature.irremote

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.ir.toPronto
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay

/** 「已复制」留多久。 */
private const val COPIED_MILLIS = 2_000L

/** 把 Pronto 码放进剪贴板。Android 13 起系统自己会提示一下。 */
fun copyPronto(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * 分类色的主读数区：把一个红外信号画出来。
 *
 * 第一行是协议、载波两个小标签，右边是第一帧的时长和亮了几次；中间是第一帧的亮灭条，底下按协议标出前导、地址、
 * 反码、命令各占哪一段；最下面是各段的值连成的十六进制和「复制 Pronto」。
 * 还没有信号（[view] 为 null）时整块照样占着位置，读数写「—」，复制不能点。
 *
 * @param protocol 协议小标签上的字；为 null 时不显示这个标签。
 * @param top 放在最上面的几行（导入的遥控器在这里写遥控器名和刚发的键）。
 * @param topDescription [top] 那几行给读屏念的话，接在信号说明前面。
 * @param note 最下面一行说明（发不了、发射失败），没有时为 null。
 * @param segmented 信号图底下要不要留分段那一行的高度。默认看 [view] 有没有分段；
 *   自定义协议码还没填好时也传 true，填好后整块不变高。
 * @param onCopy 点「复制 Pronto」：参数是整段波形的 Pronto 码。
 */
@Composable
internal fun SignalPanel(
    view: SignalView?,
    protocol: String?,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
    top: (@Composable ColumnScope.() -> Unit)? = null,
    topDescription: String? = null,
    note: String? = null,
    segmented: Boolean = view?.segments?.isNotEmpty() == true,
) {
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val labels = view?.segments?.map { segmentLabel(it) }.orEmpty()
    val carrier = view?.let { formatCarrier(it.pattern.carrierHz) }
    val stats = view?.let {
        if (it.frames > 1) {
            stringResource(R.string.irremote_frame_stats_frames, formatFrameMillis(it.frameMicros), it.marks, it.frames)
        } else {
            stringResource(R.string.irremote_frame_stats, formatFrameMillis(it.frameMicros), it.marks)
        }
    }
    val signalDescription = if (view == null) {
        stringResource(R.string.irremote_signal_empty_description)
    } else {
        val separator = stringResource(R.string.irremote_list_separator)
        stringResource(R.string.irremote_signal_description, listOfNotNull(protocol, carrier).joinToString(separator), stats.orEmpty()) +
            if (labels.isEmpty()) "" else stringResource(R.string.irremote_signal_segments, labels.joinToString(separator))
    }
    val description = listOfNotNull(topDescription, signalDescription, note).joinToString(stringResource(R.string.irremote_sentence_separator))

    InstrumentPanel(
        containerColor = category.container,
        modifier = modifier.semantics {
            contentDescription = description
            liveRegion = LiveRegionMode.Polite
        },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TopLines(top)
        // 协议、载波 · 时长、脉冲数
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 28.dp)
                .clearAndSetSemantics {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (protocol != null) PanelTag(protocol)
            if (carrier != null) PanelTag(carrier)
            // 窄屏大字放不下时右对齐折成两行，不截断
            Text(
                stats ?: missing,
                style = typography.numericLabel,
                color = colors.ink,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
        Waveform(view, labels, segmented)
        // 各段的值 · 复制 Pronto
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                view?.valuesText ?: missing,
                style = typography.readingRow,
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics {},
            )
            Spacer(Modifier.width(8.dp))
            CopyButton(view, onCopy)
        }
        if (note != null) {
            Text(note, style = typography.bodyStrong, color = colors.ink, modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

@Composable
private fun TopLines(top: (@Composable ColumnScope.() -> Unit)?) {
    if (top == null) return
    Column(
        modifier = Modifier.clearAndSetSemantics {},
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = top,
    )
}

/** 主读数区里的小标签：浅一层的深色底。 */
@Composable
private fun PanelTag(text: String) {
    Text(
        text,
        style = ToolboxTheme.typography.chip,
        color = ToolboxTheme.colors.ink,
        maxLines = 1,
        modifier = Modifier
            .clip(ToolboxTheme.shapes.pill)
            .background(ToolboxTheme.colors.ink.copy(alpha = 0.08f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** 「复制 Pronto」，点了之后两秒内写「已复制」。没有信号时不能点。 */
@Composable
private fun CopyButton(view: SignalView?, onCopy: (String) -> Unit) {
    var copied by remember(view) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_MILLIS)
            copied = false
        }
    }
    SmallPillButton(
        text = stringResource(if (copied) R.string.irremote_copied else R.string.irremote_copy_pronto),
        onClick = {
            val text = view?.pattern?.let { runCatching { it.toPronto() }.getOrNull() } ?: return@SmallPillButton
            onCopy(text)
            copied = true
        },
        enabled = view != null,
        containerColor = ToolboxTheme.colors.ink.copy(alpha = 0.08f),
    )
}

/**
 * 第一帧的亮灭条：亮画成深色竖条，宽度按时长；底下一条细线是灭。再往下按段画括号和字，
 * 字放不下那一段时只画括号。没有信号时只画细线。
 */
@Composable
private fun Waveform(view: SignalView?, labels: List<String>, segmented: Boolean) {
    val ink = ToolboxTheme.colors.ink
    val secondary = Category.LIGHT_COLOR.color.onContainerSecondary
    val measurer = rememberTextMeasurer()
    val labelStyle = ToolboxTheme.typography.labelSmall.copy(color = secondary)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(if (segmented) 92.dp else 64.dp)
            .clearAndSetSemantics {},
    ) {
        val barHeight = 56.dp.toPx()
        val hair = 1.dp.toPx()
        drawRect(secondary.copy(alpha = 0.5f), Offset(0f, barHeight - hair), Size(size.width, hair))
        if (view == null || view.frameMicros <= 0) return@Canvas
        val scale = size.width / view.frameMicros
        val t = view.pattern.timingsMicros
        var at = 0L
        for (k in 0 until view.frameEnd) {
            if (k % 2 == 0) {
                val x = at * scale
                drawRect(ink, Offset(x, 0f), Size(maxOf(t[k] * scale, hair), barHeight))
            }
            at += t[k]
        }
        val y = barHeight + 8.dp.toPx()
        val tick = 4.dp.toPx()
        val inset = 2.dp.toPx()
        view.segments.forEachIndexed { i, s ->
            val x0 = s.startMicros * scale + inset
            val x1 = s.endMicros * scale - inset
            if (x1 <= x0) return@forEachIndexed
            drawRect(secondary, Offset(x0, y), Size(x1 - x0, hair * 1.5f))
            drawRect(secondary, Offset(x0, y - tick), Size(hair * 1.5f, tick))
            drawRect(secondary, Offset(x1 - hair * 1.5f, y - tick), Size(hair * 1.5f, tick))
            val label = labels.getOrNull(i) ?: return@forEachIndexed
            val measured = measurer.measure(label, labelStyle)
            if (measured.size.width <= x1 - x0 + 2 * inset) {
                drawText(measured, topLeft = Offset((x0 + x1 - measured.size.width) / 2f, y + 5.dp.toPx()))
            }
        }
    }
}

/** 一段底下的字：「前导」「地址 04」「反码 FB」。 */
@Composable
private fun segmentLabel(s: WaveSegment): String {
    val v = s.value?.let { hex(it) }.orEmpty()
    return when (s.kind) {
        SegmentKind.LEADER -> stringResource(R.string.irremote_seg_leader)
        SegmentKind.START -> stringResource(R.string.irremote_seg_start)
        SegmentKind.TOGGLE -> stringResource(R.string.irremote_seg_toggle)
        SegmentKind.ADDRESS -> stringResource(R.string.irremote_seg_address, v)
        SegmentKind.ADDRESS_LOW -> stringResource(R.string.irremote_seg_address_low, v)
        SegmentKind.ADDRESS_HIGH -> stringResource(R.string.irremote_seg_address_high, v)
        SegmentKind.ADDRESS_INVERSE, SegmentKind.COMMAND_INVERSE -> stringResource(R.string.irremote_seg_inverse, v)
        SegmentKind.EXTENDED -> stringResource(R.string.irremote_seg_extended, v)
        SegmentKind.COMMAND -> stringResource(R.string.irremote_seg_command, v)
        SegmentKind.DATA -> v
    }
}
