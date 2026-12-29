package dev.toolbox.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay
import kotlin.math.min

/**
 * 可以点开直接输入的主读数：平时和 [HeroReading] 一样是「440.0 Hz」，点一下原位变成输入，
 * 数字后面垫一块浅底，底部出数字键盘（[NumberPadBar]）。
 *
 * 数字的位置、字号、行高在两种状态下都一样（同一个 [NumericText]），下面的内容不动；浅底只包数字，
 * 单位在浅底外面，往右让开一点（间距过渡）。刚点开时原来的值变淡，像输入框里的占位字，没有光标：
 * 第一下按键直接把它换掉；之后数字是正常的深色，末尾一根闪动的光标（「减少动态效果」时不闪）。
 * 读屏念「正在输入」加 [description]，和已经输入的字符。
 *
 * @param value 平时显示的数字，不带单位。
 * @param entry 正在输入的字符（[NumberPadState.entryFor]）；为 null 是平时。
 * @param onEdit 点了读数；在里面 [NumberPadState.open]。
 * @param description 这是什么量，读屏用，例如「频率，单位赫兹」。
 */
@Composable
fun EditableHeroReading(
    value: String,
    unit: String,
    entry: NumberEntry?,
    onEdit: () -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    style: TextStyle = ToolboxTheme.typography.readingHero,
    unitStyle: TextStyle = ToolboxTheme.typography.unitLarge,
    color: Color = ToolboxTheme.colors.ink,
) {
    val motion = ToolboxTheme.motion
    val editing = entry != null
    val shown = entry?.display ?: value
    val visuals = rememberEntryVisuals(entry)
    val reveal = rememberEntryReveal(editing)
    val gap by animateDpAsState(if (editing) HeroUnitGap + HeroMetrics.reach else HeroUnitGap, motion.layoutChange(), label = "entry-gap")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .bringIntoViewRequester(reveal)
            .then(
                if (entry != null) {
                    Modifier.entrySemantics(entry, unit, description)
                } else {
                    Modifier
                        .clickable(onClickLabel = stringResource(R.string.ui_number_edit), role = Role.Button, onClick = onEdit)
                },
            ),
    ) {
        NumericText(
            text = shown,
            style = style,
            color = entryColor(entry, color),
            keepLineHeight = true,
            modifier = Modifier
                .weight(1f, fill = false)
                .alignByBaseline()
                .entryBox(visuals, color, HeroMetrics)
                // 全删掉以后浅底也不缩成一条缝
                .widthIn(min = if (editing && shown.isEmpty()) emptyWidth(style) else 0.dp),
        )
        Spacer(Modifier.width(gap))
        Text(text = unit, style = unitStyle, color = color, maxLines = 1, modifier = Modifier.alignByBaseline())
    }
}

/**
 * [StepperRow] 中间正在输入的数字：浅底只包数字，单位（和数字同一个字号）在浅底外面，整体居中。
 * 放不下时数字和单位一起缩小，和平时的「−12 dB」缩小的方式一样。
 */
@Composable
internal fun InlineNumberEntry(entry: NumberEntry, unit: String?, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val visuals = rememberEntryVisuals(entry)
    val text = entry.display
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val maxWidth = constraints.maxWidth
        val fontSize = remember(text, unit, style, maxWidth, density) {
            with(density) {
                // 浅底左右伸出去的、给光标留的、单位前面的间距：不随字号变
                val fixed = InlineMetrics.side.roundToPx() + InlineMetrics.reach.roundToPx() + if (unit != null) InlineUnitGap.roundToPx() else 0
                fun width(px: Float): Int {
                    val sized = style.copy(fontSize = px.toSp())
                    val number = measurer.measure(text.ifEmpty { "0" }, sized, softWrap = false, maxLines = 1).size.width
                    val tail = if (unit != null) measurer.measure(unit, sized, softWrap = false, maxLines = 1).size.width else 0
                    return number + tail + fixed
                }
                shrinkToFitFontSizePx(
                    minPx = min(NumericMinFontSize.value, style.fontSize.value).sp.toPx(),
                    maxPx = style.fontSize.toPx(),
                    stepPx = NumericShrinkStep.toPx(),
                ) { width(it) <= maxWidth }.toSp()
            }
        }
        val sized = style.copy(fontSize = fontSize)
        Row {
            NumericText(
                text = text,
                style = sized,
                color = entryColor(entry, color),
                autoShrink = false,
                modifier = Modifier
                    .alignByBaseline()
                    .entryBox(visuals, color, InlineMetrics)
                    .widthIn(min = if (text.isEmpty()) emptyWidth(sized) else 0.dp),
            )
            if (unit != null) {
                Spacer(Modifier.width(InlineMetrics.reach + InlineUnitGap))
                NumericText(text = unit, style = sized, color = color, autoShrink = false, modifier = Modifier.alignByBaseline())
            }
        }
    }
}

/**
 * 开始输入时把正在改的那一块滚到键盘上方：键盘是从页面底部展开的，下半页的数字会被它挡住。
 * 把返回的 requester 挂在要露出来的那一块上（`Modifier.bringIntoViewRequester`）。
 * [ToolScaffold] 的滚动区知道底部操作区有多高，只会把它滚到操作区上面。
 */
@Composable
internal fun rememberEntryReveal(editing: Boolean): BringIntoViewRequester {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(editing) {
        if (!editing) return@LaunchedEffect
        // 键盘展开要一会儿，底部的留白跟着慢慢长：先滚一次，等它长到位再滚一次
        withFrameNanos { }
        requester.bringIntoView()
        delay(REVEAL_SETTLE_MILLIS)
        requester.bringIntoView()
    }
    return requester
}

private const val REVEAL_SETTLE_MILLIS = 450L

/** 正在输入时读屏念的内容：「正在输入」加这是什么量，状态是已经输入的字符和单位。 */
internal fun Modifier.entrySemantics(entry: NumberEntry, unit: String?, description: String): Modifier = clearAndSetSemantics {
    contentDescription = description
    stateDescription = if (unit != null) entry.display + " " + unit else entry.display
    liveRegion = LiveRegionMode.Polite
}

/** 刚点开、还没动的旧值变淡；开始输入后是正常的颜色。 */
private fun entryColor(entry: NumberEntry?, color: Color): Color =
    if (entry?.fresh == true) color.copy(alpha = color.alpha * FRESH_ALPHA) else color

/** 全删掉以后数字那一格留多宽：半个字高。 */
@Composable
private fun emptyWidth(style: TextStyle): Dp = with(LocalDensity.current) { (style.fontSize.toPx() * 0.5f).toDp() }

/** 浅底和光标的尺寸。 */
internal class EntryMetrics(
    /** 浅底左右比数字宽出多少。 */
    val side: Dp,
    /** 浅底上下比这一行高出多少。 */
    val spill: Dp,
    val corner: Dp,
    /** 浅底右边给光标留的宽度。 */
    val caretRoom: Dp,
    /** 光标离最后一位数字多远。 */
    val caretLead: Dp,
    val caretWidth: Dp,
) {
    /** 浅底从数字右边伸出去多远：单位要让开这么多。 */
    val reach: Dp get() = caretRoom + side
}

private val HeroMetrics = EntryMetrics(side = 8.dp, spill = 8.dp, corner = 14.dp, caretRoom = 8.dp, caretLead = 3.dp, caretWidth = 3.dp)
private val InlineMetrics = EntryMetrics(side = 8.dp, spill = 4.dp, corner = 12.dp, caretRoom = 7.dp, caretLead = 3.dp, caretWidth = 2.5.dp)

/** 主读数的数字和单位之间的间距，和 [HeroReading] 一样。 */
private val HeroUnitGap = 8.dp

/** 步进器里输入时浅底和单位之间的间距。 */
private val InlineUnitGap = 8.dp

private const val BOX_ALPHA = 0.08f

/** 刚点开、还没动的旧值有多淡。 */
private const val FRESH_ALPHA = 0.35f
private const val CARET_BLINK_MILLIS = 1_000L

/** 浅底的深浅（进出输入状态时过渡）和光标的闪动，都在绘制阶段读。 */
internal class EntryVisuals(val box: State<Float>, val caret: State<Boolean>?)

@Composable
internal fun rememberEntryVisuals(entry: NumberEntry?): EntryVisuals {
    val editing = entry != null
    val typing = editing && !entry.fresh
    val box = animateFloatAsState(if (editing) 1f else 0f, ToolboxTheme.motion.stateChange(), label = "entry-box")
    return EntryVisuals(box, if (typing) rememberCaret() else null)
}

/** 光标亮着没有：亮半个周期、灭半个周期，减少动态效果时一直亮着。只在亮灭变的时候通知，中间不用每帧都醒。 */
@Composable
private fun rememberCaret(): State<Boolean> {
    val still = ToolboxTheme.motion.reduced
    return produceState(true, still) {
        value = true
        while (!still) {
            delay(CARET_BLINK_MILLIS / 2)
            // 退到后台时没有帧，停在这里
            withFrameNanos { value = !value }
        }
    }
}

/** 在数字后面画浅底，输入中在末尾画光标。浅底画在这一行外面一圈，不占位置，数字不挪。 */
internal fun Modifier.entryBox(visuals: EntryVisuals, color: Color, metrics: EntryMetrics): Modifier = drawWithContent {
    val shown = visuals.box.value
    if (shown > 0f) {
        drawRoundRect(
            color = color,
            topLeft = Offset(-metrics.side.toPx(), -metrics.spill.toPx()),
            size = Size(size.width + metrics.caretRoom.toPx() + 2 * metrics.side.toPx(), size.height + 2 * metrics.spill.toPx()),
            cornerRadius = CornerRadius(metrics.corner.toPx()),
            alpha = BOX_ALPHA * shown,
        )
    }
    drawContent()
    if (visuals.caret?.value == true) {
        // 光标在末尾；全删掉以后在最前面
        val x = if (size.width > 0f) size.width + metrics.caretLead.toPx() else 0f
        drawRect(color, topLeft = Offset(x, 0f), size = Size(metrics.caretWidth.toPx(), size.height))
    }
}
