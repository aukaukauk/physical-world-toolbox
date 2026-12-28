package dev.toolbox.feature.irremote

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxTheme

/** 把 Pronto 码放进剪贴板。Android 13 起系统自己会提示一下。 */
fun copyPronto(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * 分类色的主读数区：把一个红外信号画出来。页面最上面一块，来源切换在它下面。三行：
 *
 * 1. 键名（「文件」才有）和一行说明「NEC · 38 kHz · 67.8 ms」；
 * 2. 第一帧的亮灭条，宽度按时长；
 * 3. 各段的值连成的十六进制（「04 FB 08 F7」）。
 *
 * 还没有信号（[view] 为 null）时整块照样占着位置，读数写「—」；换来源、换格式时这一块不变高。
 * 「复制 Pronto」在底栏右边，复制的就是这里画的信号。
 *
 * @param name 键名，写在第一行最前面；为 null 时不写。
 * @param protocol 协议名，写在说明的最前面；为 null 时不写。
 * @param lead 给读屏念的开头（「最近发送：Samsung TV 的 Vol_up」），接在信号说明前面。
 * @param contentKey 画的是哪一个信号（换协议、换了一个键）。变了旧的淡出、新的淡入；同一个信号改几位码时直接换。
 * @param note 最下面一行说明（发不了、发射失败），没有时为 null。
 */
@Composable
internal fun SignalPanel(
    view: SignalView?,
    protocol: String?,
    modifier: Modifier = Modifier,
    name: String? = null,
    lead: String? = null,
    note: String? = null,
    contentKey: Any? = protocol,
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
    val swap = rememberValueSwap(contentKey to (view == null), SignalContent(name, caption, view, values), waiting = view == null)
    val shown = swap.shown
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
    ) {
        FollowedBy(
            value = note,
            gap = RowGap,
            above = {
                Column(
                    Modifier.fillMaxWidth().graphicsLayer { alpha = swap.alpha() },
                    verticalArrangement = Arrangement.spacedBy(RowGap),
                ) {
                    // 键名 · 协议、载波、时长。行高定死：中文字体的行比西文高，换协议（NEC、索尼）时整页会跟着跳一下
                    val line = typography.bodyStrong.copy(
                        lineHeight = 1.5.em,
                        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
                    )
                    Row(Modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
                        if (shown.name != null) {
                            Text(
                                shown.name,
                                style = line,
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(
                            shown.caption.ifEmpty { missing },
                            style = line,
                            color = category.onContainerSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Waveform(shown.view)
                    // 各段的值
                    Text(
                        shown.values ?: missing,
                        style = typography.readingStat,
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            },
        ) {
            Text(it, style = typography.bodyStrong, color = colors.ink, modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

/** 主读数区画的一个信号：换信号时三行一起淡出、淡入。 */
private class SignalContent(val name: String?, val caption: String, val view: SignalView?, val values: String?)

private val RowGap = 14.dp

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
