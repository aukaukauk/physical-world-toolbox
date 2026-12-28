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
import androidx.compose.runtime.remember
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
 * 换信号时三行各自淡出、淡入，内容没变的那一行和波形底下的细线不动。手动和「文件」共用同一个调用点，来回切时才接得上。
 */
@Composable
internal fun SignalPanel(signal: PanelSignal, modifier: Modifier = Modifier) {
    val view = signal.view
    val note = signal.note
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val separator = stringResource(R.string.irremote_caption_separator)
    val caption = listOfNotNull(
        signal.protocol,
        view?.let { formatCarrier(it.pattern.carrierHz) },
        view?.let { stringResource(R.string.irremote_frame_millis, formatFrameMillis(it.frameMicros)) },
    ).joinToString(separator)
    val values = view?.valuesText
    val key = signal.key to (view == null)
    val head = SignalHead(signal.name, caption)
    val headSwap = rememberValueSwap(rememberChangeCount(key, head), head, waiting = view == null)
    val waveSwap = rememberValueSwap(rememberChangeCount(key, view), view)
    val valuesSwap = rememberValueSwap(rememberChangeCount(key, values), values)
    val description = listOfNotNull(
        signal.lead,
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
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(RowGap),
                ) {
                    // 键名 · 协议、载波、时长。行高定死：中文字体的行比西文高，换协议（NEC、索尼）时整页会跟着跳一下
                    val line = typography.bodyStrong.copy(
                        lineHeight = 1.5.em,
                        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
                    )
                    val shown = headSwap.shown
                    Row(
                        Modifier.graphicsLayer { alpha = headSwap.alpha() }.clearAndSetSemantics {},
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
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
                    Waveform(waveSwap.shown, waveSwap.alpha)
                    // 各段的值
                    Text(
                        valuesSwap.shown ?: missing,
                        style = typography.readingStat,
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.graphicsLayer { alpha = valuesSwap.alpha() }.clearAndSetSemantics {},
                    )
                }
            },
        ) {
            Text(it, style = typography.bodyStrong, color = colors.ink, modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

/**
 * 主读数区要画的一个信号。
 *
 * @property view 波形和各段的值；还没有信号时为 null。
 * @property protocol 协议名，写在说明的最前面；为 null 时不写。
 * @property key 画的是哪一个信号（换协议、换了一个键）。变了旧的淡出、新的淡入；同一个信号改几位码时直接换。
 * @property name 键名，写在第一行最前面；为 null 时不写。
 * @property lead 给读屏念的开头（「最近发送：Samsung TV 的 Vol_up」），接在信号说明前面。
 * @property note 最下面一行说明（发不了、发射失败），没有时为 null。
 */
internal data class PanelSignal(
    val view: SignalView?,
    val protocol: String?,
    val key: Any? = protocol,
    val name: String? = null,
    val lead: String? = null,
    val note: String? = null,
)

/** 第一行：键名和说明。 */
private data class SignalHead(val name: String?, val caption: String)

/** [key] 变了、[content] 也真的不一样时才加一。给 [rememberValueSwap] 当键：换了信号但这一行没变，就不用淡出再淡入。 */
@Composable
private fun rememberChangeCount(key: Any?, content: Any?): Int {
    val last = remember { LastContent(key, content) }
    if (last.key != key && last.content != content) last.count++
    last.key = key
    last.content = content
    return last.count
}

/** [rememberChangeCount] 上一次看到的。只在组合里写，不触发重组。 */
private class LastContent(var key: Any?, var content: Any?, var count: Int = 0)

private val RowGap = 14.dp

/** 第一帧的亮灭条：亮画成深色竖条，宽度按时长；底下一条细线是灭，一直在。没有信号时只画细线。[alpha] 是竖条的透明度，绘制时读。 */
@Composable
private fun Waveform(view: SignalView?, alpha: () -> Float) {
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
        val strength = alpha()
        var at = 0L
        for (k in 0 until view.frameEnd) {
            if (k % 2 == 0) drawRect(ink, Offset(at * scale, 0f), Size(maxOf(t[k] * scale, hair), size.height), alpha = strength)
            at += t[k]
        }
    }
}
