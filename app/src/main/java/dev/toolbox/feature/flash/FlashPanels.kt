package dev.toolbox.feature.flash

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.DragHeading
import dev.toolbox.ui.components.EditableHeroReading
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumberEntry
import dev.toolbox.ui.components.NumberPadState
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberFlingAlong
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** 主读数区多高：两种模式一样高，换模式时下面的控件不动。 */
private val PanelHeight = 372.dp

/** 直接输入频率时的高度：下边收上去一点，正好露在数字键盘上面，不被切掉；大数字和刻度不动。 */
private val PanelHeightTyping = 328.dp

/** 数字键盘在输哪个数：这一页只有频率能直接输入。 */
internal const val HZ_FIELD = "hz"

internal fun hzEntry(hz: Double): NumberEntry = NumberEntry(StrobeMath.format(hz), maxDecimals = 2, maxLength = 5)

/** 频闪：上面是频率，下面是可以拖的刻度。点频率可以直接输入，刻度留在原处不动。 */
@Composable
internal fun StrobePanel(hz: Double, maxHz: Double, pad: NumberPadState, onHz: (Double) -> Unit) {
    val entry = pad.entryFor(HZ_FIELD)
    val height by animateDpAsState(if (entry != null) PanelHeightTyping else PanelHeight, ToolboxTheme.motion.layoutChange(), label = "flash-panel")
    Box(Modifier.fillMaxWidth().height(height)) {
        EditableHeroReading(
            value = StrobeMath.format(hz),
            unit = stringResource(R.string.flash_hz),
            entry = entry,
            onEdit = { pad.open(HZ_FIELD, hzEntry(hz)) { typed -> typed.value?.let(onHz) } },
            description = stringResource(R.string.flash_hz_field),
            modifier = Modifier.padding(start = ToolboxDimens.PanelPadding, top = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding),
        )
        FrequencyRuler(
            hz = hz,
            maxHz = maxHz,
            onHz = {
                // 输到一半去拖刻度：以拖的为准
                if (pad.isOpen) pad.close()
                onHz(it)
            },
            modifier = Modifier.padding(top = RulerTop).fillMaxWidth().height(RulerHeight),
        )
    }
}

private val RulerTop = 174.dp
private val RulerHeight = 144.dp
private val TickTop = 14.dp
private val TickShort = 60.dp
private val TickLong = 94.dp
private val TickGap = 11.5.dp

/** 一小格是多少 Hz；每 5 格一条长线，每 10 格写一个数。 */
private const val TICK_HZ = 0.2

/**
 * 频率刻度：左右拖或甩，中间那根针指着现在的频率，松手停在 0.1 Hz 的格点上。
 * 刻度只画到 [maxHz]：闪光灯闪不了那么快，拖到头就是到头了。
 * 位置只在绘制阶段读，拖的时候不重组，只重画刻度这一条。
 */
@Composable
private fun FrequencyRuler(hz: Double, maxHz: Double, onHz: (Double) -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val labelColor = Category.LIGHT_COLOR.color.onContainerSecondary
    val labelStyle = ToolboxTheme.typography.numericLabel
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val density = LocalDensity.current
    val pxPerHz = with(density) { TickGap.toPx() } / TICK_HZ.toFloat()
    val max by rememberUpdatedState(maxHz.toFloat())
    val report by rememberUpdatedState(onHz)
    var position by remember { mutableFloatStateOf(hz.toFloat()) }
    val heading = remember(density) { DragHeading(density) }
    val drag = rememberScrollableState { delta ->
        heading.move(Offset(delta, 0f))
        val before = position
        // 往右拖，露出左边更小的频率
        position = (before - delta / pxPerHz).coerceIn(StrobeMath.MIN_HZ.toFloat(), max)
        report(StrobeMath.snap(position.toDouble()))
        (before - position) * pxPerHz
    }
    // 松手以后，或者频率从别处改了（直接输入、闪光灯跟不上降下来）：滑到现在的频率
    LaunchedEffect(hz, drag.isScrollInProgress) {
        if (!drag.isScrollInProgress && position != hz.toFloat()) {
            animate(position, hz.toFloat(), animationSpec = motion.layoutChange()) { value, _ -> position = value }
        }
    }
    val description = stringResource(R.string.flash_ruler)
    val stateText = stringResource(R.string.flash_ruler_state, StrobeMath.format(hz))
    LiveCanvas(
        modifier
            .scrollable(drag, Orientation.Horizontal, flingBehavior = rememberFlingAlong(heading))
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = stateText
                progressBarRangeInfo = ProgressBarRangeInfo(hz.toFloat(), StrobeMath.MIN_HZ.toFloat()..maxHz.toFloat())
                setProgress { target ->
                    report(StrobeMath.snap(target.toDouble()))
                    true
                }
            },
        // 大字号下，下面的数字可能比画布低一点
        bleed = 24.dp,
    ) {
        val top = TickTop.toPx()
        val gap = TickGap.toPx()
        val half = size.width / 2 / gap + 2
        val now = position / TICK_HZ.toFloat()
        val first = ceil(maxOf(now - half, (StrobeMath.MIN_HZ / TICK_HZ).toFloat())).toInt()
        // 上限正好是一格时别因为浮点误差少画一条
        val last = floor(minOf(now + half, (maxHz / TICK_HZ).toFloat() + 0.01f)).toInt()
        for (k in first..last) {
            val x = center.x + (k - now) * gap
            val long = k % 5 == 0
            drawLine(
                color = colors.onInk.copy(alpha = if (long) 1f else 0.6f),
                start = Offset(x, top),
                end = Offset(x, top + (if (long) TickLong else TickShort).toPx()),
                strokeWidth = 4.dp.toPx(),
                cap = StrokeCap.Round,
            )
            if (k % 10 == 0) {
                val label = measurer.measure((k / 5).toString(), labelStyle, softWrap = false, maxLines = 1)
                drawText(label, labelColor, Offset(x - label.size.width / 2f, top + (TickLong + 12.dp).toPx()))
            }
        }
        drawLine(colors.ink, Offset(center.x, 4.dp.toPx()), Offset(center.x, top + (TickLong + 4.dp).toPx()), 7.dp.toPx(), StrokeCap.Round)
    }
}

/** 字母最窄占多宽；宽的字母（W、M）按实际宽度。 */
private val LetterMinWidth = 64.dp
private val LetterGap = 22.dp
private val SpaceWidth = 30.dp
private val MarkUnit = 9.dp
private val MarkHeight = 13.dp

/** 每个字占多宽：字母和它的点划里较宽的那个。 */
@Composable
private fun rememberLetterWidths(letters: List<MorseSymbol>): List<Dp> {
    val measurer = rememberTextMeasurer()
    val style = ToolboxTheme.typography.readingHero
    val density = LocalDensity.current
    return remember(letters, style, density) {
        letters.map { letter ->
            if (letter.isSpace) {
                SpaceWidth
            } else {
                val glyph = with(density) { measurer.measure(letter.text, style, softWrap = false, maxLines = 1).size.width.toDp() }
                maxOf(LetterMinWidth, glyph + 1.dp, MarkUnit * letter.codeUnits())
            }
        }
    }
}

private fun MorseSymbol.codeUnits(): Int = code.sumOf { (if (it == '-') Morse.DASH else Morse.DOT) + Morse.ELEMENT_GAP } - Morse.ELEMENT_GAP

/**
 * 摩斯电码：一排大字，每个字下面是它的点划，发到哪亮到哪。放得下就居中；放不下时左右滑，发送时自己跟到正在发的字。
 * 点一下改内容。
 *
 * @param mark 正在发第几个点划，−1 是没在发。只有换字时才重组，点划在绘制阶段读。
 */
@Composable
internal fun MorsePanel(message: MorseMessage, mark: State<Int>, onEdit: () -> Unit) {
    val text = message.letters.joinToString("") { it.text }
    val description = stringResource(R.string.flash_morse_description, text)
    val editLabel = stringResource(R.string.flash_morse_edit)
    val motion = ToolboxTheme.motion
    val current by remember(message, mark) { derivedStateOf { message.marks.getOrNull(mark.value)?.letter ?: -1 } }
    val scroll = rememberScrollState()
    val widths = rememberLetterWidths(message.letters)
    BoxWithConstraints(Modifier.fillMaxWidth().height(PanelHeight)) {
        val viewport = maxWidth
        val density = LocalDensity.current
        LaunchedEffect(current, widths, viewport) {
            val target = if (current < 0) {
                0
            } else {
                var x = ToolboxDimens.PanelPadding
                for (i in 0 until current) x += widths[i] + LetterGap
                with(density) { (x + widths[current] / 2 - viewport / 2).toPx() }.roundToInt()
            }
            scroll.animateScrollTo(target.coerceAtLeast(0), motion.layoutChange())
        }
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .pressable(onClickLabel = editLabel, onClick = onEdit)
                .clearAndSetSemantics {
                    contentDescription = description
                    onClick(editLabel) {
                        onEdit()
                        true
                    }
                }
                .horizontalScroll(scroll)
                .widthIn(min = viewport)
                .padding(horizontal = ToolboxDimens.PanelPadding),
            horizontalArrangement = Arrangement.spacedBy(LetterGap, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            var firstMark = 0
            message.letters.forEachIndexed { index, letter ->
                MorseLetter(letter, widths[index], dim = current >= 0 && current != index, firstMark = firstMark, mark = mark)
                firstMark += letter.code.length
            }
        }
    }
}

@Composable
private fun MorseLetter(letter: MorseSymbol, width: Dp, dim: Boolean, firstMark: Int, mark: State<Int>) {
    val colors = ToolboxTheme.colors
    if (letter.isSpace) {
        Spacer(Modifier.width(width))
        return
    }
    Column(
        modifier = Modifier.width(width),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // 字和灯一起换，不过渡
        NumericText(letter.text, style = ToolboxTheme.typography.readingHero, color = if (dim) colors.ink.copy(alpha = 0.35f) else colors.ink)
        LiveCanvas(Modifier.fillMaxWidth().height(MarkHeight)) {
            val unit = MarkUnit.toPx()
            val now = mark.value
            var x = (size.width - letter.codeUnits() * unit) / 2
            letter.code.forEachIndexed { i, element ->
                val length = (if (element == '-') Morse.DASH else Morse.DOT) * unit
                val sent = now < 0 || firstMark + i <= now
                drawRoundRect(
                    color = colors.onInk.copy(alpha = if (sent) 1f else 0.5f),
                    topLeft = Offset(x, 0f),
                    size = Size(length, size.height),
                    cornerRadius = CornerRadius(5.dp.toPx()),
                )
                x += length + unit
            }
        }
    }
}
