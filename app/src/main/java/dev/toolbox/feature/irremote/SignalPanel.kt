package dev.toolbox.feature.irremote

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
 * 分类色的主读数区：把一个红外信号画出来。页面最上面一块，来源切换在它下面。三行：
 *
 * 1. 键名（「文件」才有）和一行说明「NEC · 38 kHz · 67.8 ms」；
 * 2. 第一帧的亮灭条，宽度按时长；
 * 3. 各段的值连成的十六进制（「04 FB 08 F7」）和「复制 Pronto」。
 *
 * 还没有信号（[view] 为 null）时整块照样占着位置，读数写「—」，复制不能点；换来源、换格式时这一块不变高。
 *
 * @param name 键名，写在第一行最前面；为 null 时不写。
 * @param protocol 协议名，写在说明的最前面；为 null 时不写。
 * @param lead 给读屏念的开头（「最近发送：Samsung TV 的 Vol_up」），接在信号说明前面。
 * @param note 最下面一行说明（发不了、发射失败），没有时为 null。
 * @param onCopy 点「复制 Pronto」：参数是整段波形的 Pronto 码。
 */
@Composable
internal fun SignalPanel(
    view: SignalView?,
    protocol: String?,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
    name: String? = null,
    lead: String? = null,
    note: String? = null,
) {
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val separator = stringResource(R.string.irremote_caption_separator)
    val caption = listOfNotNull(
        protocol,
        view?.let { formatCarrier(it.pattern.carrierHz) },
        view?.let { stringResource(R.string.irremote_frame_millis, formatFrameMillis(it.frameMicros)) },
    ).joinToString(separator)
    val values = view?.valuesText
    val description = listOfNotNull(
        lead,
        if (view == null) stringResource(R.string.irremote_signal_empty_description) else caption,
        values,
        note,
    ).joinToString(stringResource(R.string.irremote_sentence_separator))

    InstrumentPanel(
        containerColor = category.container,
        modifier = modifier.semantics {
            contentDescription = description
            liveRegion = LiveRegionMode.Polite
        },
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 键名 · 协议、载波、时长
        Row(Modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
            if (name != null) {
                Text(
                    name,
                    style = typography.bodyStrong,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(10.dp))
            }
            Text(
                caption.ifEmpty { missing },
                style = typography.bodyStrong,
                color = category.onContainerSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Waveform(view)
        // 各段的值 · 复制 Pronto
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                values ?: missing,
                style = typography.readingStat,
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

/** 第一帧的亮灭条：亮画成深色竖条，宽度按时长；底下一条细线是灭。没有信号时只画细线。 */
@Composable
private fun Waveform(view: SignalView?) {
    val ink = ToolboxTheme.colors.ink
    val secondary = Category.LIGHT_COLOR.color.onContainerSecondary
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clearAndSetSemantics {},
    ) {
        val hair = 1.dp.toPx()
        drawRect(secondary.copy(alpha = 0.4f), Offset(0f, size.height - hair), Size(size.width, hair))
        if (view == null || view.frameMicros <= 0) return@Canvas
        val scale = size.width / view.frameMicros
        val t = view.pattern.timingsMicros
        var at = 0L
        for (k in 0 until view.frameEnd) {
            if (k % 2 == 0) drawRect(ink, Offset(at * scale, 0f), Size(maxOf(t[k] * scale, hair), size.height))
            at += t[k]
        }
    }
}
