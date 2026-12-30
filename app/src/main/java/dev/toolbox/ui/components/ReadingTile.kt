package dev.toolbox.ui.components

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.sharedCard

/** 白色拼块的底：占满一行，圆角 28。 */
@Composable
fun Modifier.whiteTile(): Modifier = this
    .fillMaxWidth()
    .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.tile)

/**
 * 小块：上面是名称，下面是读数和单位。两块一排放进 [ReadingCardRow]。
 *
 * @param value 已格式化好的读数；为 null 时先空着，等久了写「—」。
 * @param sentence 不为 null 时不写读数，写这一句话（「信号丢失」）。
 * @param caption 读数下面的一行说明（「还差 3 段」）。
 * @param valueKind 读数是哪一种内容，换了种类时过渡一次（换了光源的频率上限）；平时数字跳动不过渡。
 * @param onClick 不为 null 时整块可以点，右边多一个箭头。
 * @param sharedKey 点了打开一页时传那一页的路由：页面从这一块展开、关闭时收回来（[sharedCard]）。
 */
@Composable
fun ReadingTile(
    label: String,
    value: () -> String?,
    unit: String?,
    modifier: Modifier = Modifier,
    sentence: String? = null,
    caption: String? = null,
    valueKind: Any? = null,
    onClick: (() -> Unit)? = null,
    sharedKey: String? = null,
) {
    val typography = ToolboxTheme.typography
    val card = Modifier.sharedCard(sharedKey, ToolboxTheme.shapes.tile, ToolboxTheme.colors.card)
    Row(
        modifier = modifier
            .then(if (onClick != null) card.pressable(onClick = onClick) else Modifier)
            .whiteTile()
            .semantics(mergeDescendants = true) { }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = typography.label.headingLineBreak(), color = ToolboxTheme.colors.inkSecondary)
            FadingReading(value, unit, typography.readingCardLarge, typography.cardTitle, sentence = sentence, pace = DigitPace.CALM, valueKind = valueKind)
            if (caption != null) Text(caption, style = typography.label.headingLineBreak(), color = ToolboxTheme.colors.inkSecondary)
        }
        if (onClick != null) RowChevron(Modifier.graphicsLayer { rotationZ = -90f })
    }
}

/** 同上，[value] 是固定的，或者一秒最多变几次。 */
@Composable
fun ReadingTile(
    label: String,
    value: String?,
    unit: String?,
    modifier: Modifier = Modifier,
    sentence: String? = null,
    caption: String? = null,
    valueKind: Any? = null,
    onClick: (() -> Unit)? = null,
) = ReadingTile(label, { value }, unit, modifier, sentence, caption, valueKind, onClick)

/**
 * 一个读数：没有（null）时空着（等久了写「—」），有了淡入；数字跳动不过渡，由写数字的控件自己读（[LiveReading]）。
 * [sentence] 不为 null 时写这一句话，占一样高，字号是数字的 [sentenceScale] 倍。
 */
@Composable
fun FadingReading(
    value: () -> String?,
    unit: String?,
    style: TextStyle,
    unitStyle: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = ToolboxTheme.colors.ink,
    sentence: String? = null,
    sentenceScale: Float = SENTENCE_SCALE,
    pace: DigitPace = DigitPace.MAIN,
    valueKind: Any? = null,
) {
    val reading = rememberLiveReading(null, pace, unit, value)
    val absent = reading.absent
    val long = rememberLongWait(absent)
    val missing = stringResource(R.string.value_missing)
    val kind = if (sentence != null) ReadingKind.SENTENCE else if (!absent) ReadingKind.NUMBER else ReadingKind.NONE
    val text: () -> String = when (kind) {
        ReadingKind.SENTENCE -> ({ sentence.orEmpty() })
        ReadingKind.NUMBER -> reading.text
        ReadingKind.NONE -> if (long) ({ missing }) else ShownReading.Blank.text
    }
    // 等久了写上的「—」也淡入
    val swap = rememberValueSwap(
        key = Triple(kind, kind == ReadingKind.NONE && long, valueKind),
        value = Triple(text, unit.takeIf { kind == ReadingKind.NUMBER }, kind),
        waiting = kind == ReadingKind.NONE,
    )
    val faded = modifier.graphicsLayer { alpha = swap.alpha() }
    val (shown, shownUnit, shownKind) = swap.shown
    if (shownKind == ReadingKind.SENTENCE) {
        // 占的高度按数字的字号算，字小了也占一样高
        val height = if (style.lineHeight.isEm) (style.fontSize.value * style.lineHeight.value).sp else style.lineHeight
        val density = LocalDensity.current
        val min = if (height.isSpecified) with(density) { height.toDp() } else 0.dp
        Box(faded.heightIn(min = min), contentAlignment = Alignment.CenterStart) {
            Text(
                text = shown(),
                style = ToolboxTheme.typography.pageTitle.copy(fontSize = (style.fontSize.value * sentenceScale).sp, lineHeight = style.lineHeight),
                color = color,
                maxLines = 1,
            )
        }
    } else {
        PlainHeroReading(value = shown, unit = shownUnit, style = style, unitStyle = unitStyle, color = color, modifier = faded)
    }
}

/** 同上，[value] 是固定的，或者一秒最多变几次。 */
@Composable
fun FadingReading(
    value: String?,
    unit: String?,
    style: TextStyle,
    unitStyle: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = ToolboxTheme.colors.ink,
    sentence: String? = null,
    sentenceScale: Float = SENTENCE_SCALE,
) = FadingReading({ value }, unit, style, unitStyle, modifier, color, sentence, sentenceScale)

private enum class ReadingKind { NONE, NUMBER, SENTENCE }

/** 一句话比数字小一些，半行宽放得下四个字。 */
private const val SENTENCE_SCALE = 0.7f

@Preview(name = "读数块", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ReadingTilePreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ReadingCardRow {
                ReadingTile("精度", null, "m", sentence = "信号丢失")
                ReadingTile("海拔", "44.1", "m")
            }
            ReadingCardRow {
                ReadingTile("方向", "87°", "向东")
                ReadingTile("卫星", "18", null, onClick = {})
            }
        }
    }
}
