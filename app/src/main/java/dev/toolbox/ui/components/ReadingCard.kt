package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.ui.theme.LocalReducedMotion
import dev.toolbox.ui.theme.LocalToolboxMotion
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.sharedCard
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 读数卡里数字的大小，对应原型里的三种用法。 */
enum class ReadingCardSize {
    /** 18 sp：值比较长的读数，例如取色的「RGB 94 107 140」「HSL」。 */
    Compact,

    /** 24 sp：最小 / 平均 / 最大统计格；v2 新工具页的三连读数（占空比、调制深度……）。 */
    Small,

    /** 28 sp：指南针、天空图的三格读数，首页常用读数。 */
    Medium,

    /** 30 sp：水平仪的三格读数。 */
    Large,
}

/**
 * 读数卡：上面一行小标签，下面一个读数，可选再加一行说明（例如单位）。
 * 一律白底：一排里各格同样的样子，页面的重点在上面的主读数区，不在这里再挑一格突出。
 *
 * 读数放不下时自动缩小（窄屏三格并排时常见）。标签和说明可以换行，各行长度平均；
 * 只有一个词（「(dBFS)」「UTC+08:00」）整个放不下时才缩小字号（最小 10 sp，见 [WordFit]），不从词中间断开。
 * 文字读数（[numeric] = false）换行时同样各行平均（「开始 / 放映」，不剩一个字）。
 * 一排多格时放进 [ReadingCardRow]，它负责等宽、等高和间距，并让各格读数从同一高度开始、数字字号一致。
 *
 * @param value 已格式化好的读数文字，例如「+1.2°」。由写数字的控件自己读，变了只更新那几个字，不重组这张卡，见 [LiveReading]。
 * @param numeric 读数是数字时用 Space Grotesk；为 false 时用系统字体（例如「良好」这种文字状态）。
 * @param caption 读数下面的一行说明，例如首页常用读数的单位「lux」。
 * @param onClick 不为 null 时整张卡可点，带按下缩放。
 * @param onClickLabel 可点时读屏念的「点了做什么」，例如「复制 RGB 格式的颜色值」；为 null 时只念「点按两次即可激活」。
 * @param valueKind 读数是哪一种内容（没有、数字、一句话）。换了种类时旧的淡出、新的淡入（[rememberValueSwap]），
 *   同一种里数字跳动不过渡。文字状态（「良好」「已锁定」）传 [value] 自己，换一句就过渡一次。
 *   为 null 时只分有没有读数：[value] 是「—」时先空着，来了读数淡入，等久了还没有才写「—」（[rememberReadingSwap]）。
 * @param onLongClick 可点时还能长按做什么，[onLongClickLabel] 是读屏念的说明。
 * @param sharedKey 可点时点开的页面的路由：页面从这张卡展开、关闭时收回来（[sharedCard]）。
 */
@Composable
fun ReadingCard(
    label: String,
    value: () -> String,
    modifier: Modifier = Modifier,
    size: ReadingCardSize = ReadingCardSize.Medium,
    numeric: Boolean = true,
    caption: String? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    sharedKey: String? = null,
    valueKind: Any? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val container = colors.card
    val primary = colors.ink
    val secondary = colors.inkSecondary
    val valueStyle: TextStyle = when (size) {
        ReadingCardSize.Compact -> typography.readingRow
        ReadingCardSize.Small -> typography.readingStat
        ReadingCardSize.Medium -> typography.readingCard
        ReadingCardSize.Large -> typography.readingCardLarge
    }
    val labelStyle = typography.label.copy(lineHeight = LabelLineHeight, lineHeightStyle = LabelLineStyle).headingLineBreak()
    val labelFit = remember(labelStyle.fontSize) { WordFit(minFontSize = LabelMinFontSize, maxFontSize = labelStyle.fontSize) }
    // 在 ReadingCardRow 里：量高度的那一份把标签、读数的高度和读数的字号记下来交给这一排，
    // 放置的那一份按这一排算好的计划排。不在一排里时两个都没有，排法和以前一样
    val metrics = if (LocalReadingRowProbe.current) remember { ReadingCardMetrics() } else null
    val plan = LocalReadingRowPlan.current
    // 量高度的那一份按新内容量，只有画出来的那一份过渡。两份写的都是放慢以后的数，
    // 不然整排的字号跟着还没写出来的数变
    val text = rememberCardText(value)
    val swap = if (metrics != null) null else rememberCardSwap(text, value, numeric, valueKind)
    val shownValue = swap?.shown?.first ?: text.text
    val shownNumeric = swap?.shown?.second ?: numeric
    val fade = if (swap != null) Modifier.graphicsLayer { alpha = swap.alpha() } else Modifier
    Column(
        modifier = (if (metrics != null) Modifier.layoutId(metrics) else Modifier)
            .then(modifier)
            .then(if (onClick != null) Modifier.sharedCard(sharedKey, ToolboxTheme.shapes.card, container).pressable(onClickLabel = onClickLabel, onLongClickLabel = onLongClickLabel, onLongClick = onLongClick, onClick = onClick) else Modifier)
            .background(container, ToolboxTheme.shapes.card)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            modifier = when {
                metrics != null -> Modifier.reportHeight { metrics.labelHeight = it }
                // 标签不论几行，都占这一排最高的标签那么高，字在上面，下面的读数就和旁边的从同一高度开始
                plan != null -> Modifier.minHeightTop(plan.labelMinHeight)
                else -> Modifier
            },
            color = secondary,
            autoSize = labelFit,
            style = labelStyle,
        )
        if (shownNumeric) {
            val scale = plan?.valueScale ?: 1f
            NumericText(
                text = shownValue,
                style = if (scale < 1f && valueStyle.fontSize.isSp) valueStyle.scaledBy(scale) else valueStyle,
                color = primary,
                modifier = when {
                    metrics != null -> Modifier.reportHeight {
                        metrics.valueHeight = it
                        metrics.valueStyle = valueStyle
                    }
                    plan != null -> Modifier.unboundedHeight()
                    else -> Modifier
                }.fillMaxWidth().then(fade),
                onFontSizeResolved = metrics?.let { m -> remember(m) { m::onFontSize } },
            )
        } else {
            // 原型「校准状态 · 良好」：系统字体 800，比数字小 6 sp，行高 1.4，和旁边的数字格大致等高
            Text(
                text = shownValue(),
                modifier = if (metrics != null) {
                    Modifier.reportHeight {
                        metrics.valueHeight = it
                        metrics.valueStyle = null
                    }
                } else {
                    fade
                },
                style = typography.pageTitle.copy(
                    fontSize = (valueStyle.fontSize.value - 6).sp,
                    lineHeight = (valueStyle.fontSize.value * 1.1).sp,
                ).headingLineBreak(),
                color = primary,
            )
        }
        if (caption != null) {
            Text(text = caption, color = secondary, autoSize = labelFit, style = labelStyle)
        }
    }
}

/** 同上，[value] 是固定的，或者一秒最多变几次；一句话的读数（[numeric] = false）用这个。 */
@Composable
fun ReadingCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    size: ReadingCardSize = ReadingCardSize.Medium,
    numeric: Boolean = true,
    caption: String? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    sharedKey: String? = null,
    valueKind: Any? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
) = ReadingCard(label, { value }, modifier, size, numeric, caption, onClick, onClickLabel, sharedKey, valueKind, onLongClick, onLongClickLabel)

/** [ReadingCard] 里写的字，已经放慢；[absent] 是没有读数，这时写的是「—」。 */
private class CardText(val absent: Boolean, val text: () -> String)

@Composable
private fun rememberCardText(value: () -> String): CardText {
    val missing = stringResource(R.string.value_missing)
    val reading = rememberLiveReading(missing, DigitPace.CALM, source = value)
    return CardText(reading.absent, if (reading.absent) ({ missing }) else reading.text)
}

/** [ReadingCard] 里读数的过渡：写什么、是不是数字。 */
@Composable
private fun rememberCardSwap(text: CardText, value: () -> String, numeric: Boolean, valueKind: Any?): ValueSwap<Pair<() -> String, Boolean>> {
    val shown = text.text to numeric
    return if (valueKind == null) {
        rememberReadingSwap(text.absent, shown, ShownReading.Blank.text to numeric)
    } else {
        val empty by rememberStructure(value) { value().isEmpty() }
        rememberValueSwap(valueKind, shown, waiting = text.absent || empty)
    }
}

/** 标签和说明整词放不下时最小缩到多大。 */
private val LabelMinFontSize = 10.sp

/**
 * 读数卡标签和说明的行高：固定为字号的 1.5 倍，字形按字体上下的比例放进这一行。
 *
 * 不固定时，一行有多高、基线在哪取决于用到的字体：「RGB」「lux」这种拉丁字母用 Roboto，「亮度」「倾角」用中文字体，
 * 后者上下都高一截。同一排卡片里，拉丁字母的标签和下面的数字会比中文的高出几个像素，看起来没对齐。
 * 固定行高、按比例放置（[LineHeightStyle.Alignment.Proportional]）以后，两种字体的基线位置只差零点几个像素。
 * [KeyValueGrid] 的项目名和值也用这一对，同一行里中文和拉丁字母的格子才不会一高一低。
 *
 * 不能比 1.5 倍小：中文字体自带的行高约 1.48 倍，固定行高比它小时，带中文的那一行仍会被撑高，又和旁边的不一样高了。
 */
internal val LabelLineHeight = 1.5.em
internal val LabelLineStyle = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Proportional,
    trim = LineHeightStyle.Trim.None,
)

/**
 * 一排等宽等高的卡片，间距 10 dp。原型里的三格读数都是这样排的。
 * 子项不用加 weight 或 fillMaxHeight；每格的宽度是均分的，高度取最高的那格。
 *
 * 子项是 [ReadingCard] 时，这一排还负责对齐：
 * - 标签有的一行有的两行时，每张卡的标签都占最高的那个标签的高度（字在上面，下面补空白），读数紧跟着，所以各格读数的顶边齐平；
 *   说明行照旧跟在读数下面，不贴底。
 * - [uniformValues] 为 true 时，同一排的数字读数用同一个缩小比例：取各格自动缩小后最小的那个比例，但不低于 0.6，
 *   一格特别长时不把整排拖得很小，那一格照旧自己再缩。比例按各自的样式字号算，大小不同的卡保持原来的大小关系；
 *   放得下、没缩过的读数比例是 1（大字体下它也落在比样式字号略小的一档上，见 [numericFitFontPx]），整排都放得下时不缩。
 *   读数位数变化时整排字号一起变。文字读数（numeric = false）不缩放。
 *
 * 读数卡要直接写在这一排里（或者写在只调用 [ReadingCard] 的函数里）；外面再包一层布局的，这一排量不到它的标签和读数，
 * 按普通子项只取高度，而它里面的读数卡仍会按这一排的计划排，可能比量出来的高。
 *
 * 高度按每格 **实际测量** 的结果取最高值，不用固有高度：`FlowRow`、自动缩小的文字报的固有高度
 * 会偏小，换行后的内容会被裁掉。做法是把内容组合两份，一份只用来量高度（不放置、不绘制，
 * 里面的循环动画按「减少动态效果」处理，不白跑），一份按统一高度放置。量的那一份里每张读数卡报告标签高、读数行高
 * 和读数的字号，算出这一排的计划（[readingRowPlan]）；放置的那一份在同一次测量里按计划重组，不晚一帧。
 * 读数跟着整排缩小以后的行高是按这一排自己的密度和字体倍数换成像素估的，只会估高、不会估矮，最后一行说明不会被挤。
 *
 * @param uniformValues 为 false 时各格读数各缩各的，只做标签对齐。
 * @param lastShare 最后一格露出多少，0 到 1，在测量时读：0 时这一排就像没有它，前面几格分满整排；变到 1 的过程中前面几格收窄，
 *   它从右边滑进来并淡入。给「有时才有」的一格做过渡用，至少要有两格。
 */
@Composable
fun ReadingCardRow(
    modifier: Modifier = Modifier,
    spacing: Dp = ToolboxDimens.GridGap,
    uniformValues: Boolean = true,
    lastShare: () -> Float = { 1f },
    content: @Composable () -> Unit,
) {
    val slots = remember { RowSlots() }
    SubcomposeLayout(modifier) { constraints ->
        val gap = spacing.roundToPx()
        // 和文字排版同一个换算：大字体下 sp 换成像素不是线性的
        val spToPx = { sp: Float -> sp.sp.toPx() }
        val totalWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val probes = subcompose(RowSlot.Measure, slots.measure(content))
        if (probes.isEmpty()) return@SubcomposeLayout layout(0, 0) {}
        val count = probes.size
        val share = if (count > 1) lastShare().coerceIn(0f, 1f) else 1f
        val cellWidth = ((totalWidth - gap * (count - 1)) / count).coerceAtLeast(0)
        val leadingWidth = leadingCellWidth(totalWidth, gap, count, share)
        val items = probes.mapIndexed { i, probe ->
            val probeWidth = if (i < count - 1) leadingWidth else cellWidth
            fun height() = probe.measure(Constraints(minWidth = probeWidth, maxWidth = probeWidth)).height
            when (val metrics = probe.layoutId) {
                is ReadingCardMetrics -> {
                    // 先量：读数卡在测量时才把标签、读数的高度写进 metrics
                    val height = metrics.watch { height() }
                    ReadingRowItem.Card(height, metrics.labelHeight, metrics.valueHeight, metrics.valueFont())
                }
                else -> ReadingRowItem.Other(height())
            }
        }
        val full = readingRowPlan(items, uniformValues, ValueScaleFloor, spToPx)
        val plan = if (share >= 1f) {
            full
        } else {
            // 最后一格比别的高时，整排高度也跟着过渡
            val without = readingRowPlan(items.dropLast(1), uniformValues, ValueScaleFloor, spToPx)
            if (share <= 0f) without else full.copy(height = without.height + ((full.height - without.height) * share).roundToInt())
        }
        val height = plan.height
            .coerceIn(constraints.minHeight, if (constraints.hasBoundedHeight) constraints.maxHeight else Int.MAX_VALUE)
        val shown = subcompose(RowSlot.Place, slots.place(content, plan)).let { if (share <= 0f) it.dropLast(1) else it }
        val placeables = shown.mapIndexed { i, it -> it.measure(Constraints.fixed(if (i < count - 1) leadingWidth else cellWidth, height)) }
        layout(totalWidth, height) {
            var x = 0
            placeables.forEachIndexed { i, it ->
                if (i == count - 1 && share < 1f) it.placeRelativeWithLayer(x, 0) { alpha = share } else it.placeRelative(x, 0)
                x += leadingWidth + gap
            }
        }
    }
}

/**
 * [ReadingCardRow] 里除最后一格以外每格多宽，像素。[share] 是最后一格露出多少：1 时各格均分，0 时前面几格分满整排，
 * 中间按最后一格（连同它前面的间距）占掉的宽度算。
 */
internal fun leadingCellWidth(total: Int, gap: Int, count: Int, share: Float): Int {
    val even = ((total - gap * (count - 1)) / count).coerceAtLeast(0)
    if (count < 2 || share >= 1f) return even
    val taken = ((even + gap) * share).roundToInt()
    return ((total - taken - gap * (count - 2)) / (count - 1)).coerceAtLeast(0)
}

private enum class RowSlot { Measure, Place }

/** 一排数字读数统一缩小时最小缩到原来的多少。 */
private const val ValueScaleFloor = 0.6f

/**
 * 两份内容各自交给 SubcomposeLayout 的组合函数。内容和计划都没变时交回同一个函数，那一份就不用重组；
 * 计划变了换一个捕获了新计划的函数，放置的那一份在这一次测量里当场重组。
 */
private class RowSlots {
    private var measured: (@Composable () -> Unit)? = null
    private var measureSlot: @Composable () -> Unit = {}
    private var placed: (@Composable () -> Unit)? = null
    private var placedPlan: ReadingRowPlan? = null
    private var placeSlot: @Composable () -> Unit = {}

    fun measure(content: @Composable () -> Unit): @Composable () -> Unit {
        if (content !== measured) {
            measured = content
            measureSlot = { MeasureOnly(content) }
        }
        return measureSlot
    }

    fun place(content: @Composable () -> Unit, plan: ReadingRowPlan): @Composable () -> Unit {
        if (content !== placed || plan != placedPlan) {
            placed = content
            placedPlan = plan
            placeSlot = {
                CompositionLocalProvider(
                    LocalReadingRowPlan provides plan,
                    LocalReadingRowProbe provides false,
                    content = content,
                )
            }
        }
        return placeSlot
    }
}

/** 只用来量尺寸的那份内容：关掉动画，免得看不见的副本也在每帧跑；读数卡在这一份里报告自己的尺寸。 */
@Composable
private fun MeasureOnly(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalReducedMotion provides true,
        LocalToolboxMotion provides ToolboxMotion(reduced = true),
        LocalReadingRowProbe provides true,
        LocalReadingRowPlan provides null,
        content = content,
    )
}

/** 为 true 时 [ReadingCard] 在 [ReadingCardRow] 量高度的那一份里，要报告自己的 [ReadingCardMetrics]。 */
private val LocalReadingRowProbe = staticCompositionLocalOf { false }

/** [ReadingCardRow] 放置的那一份里这一排的计划；不在一排里、或在量高度的那一份里时为 null。 */
private val LocalReadingRowPlan = compositionLocalOf<ReadingRowPlan?> { null }

/**
 * 量高度的那一份里，一张读数卡在测量时写下的尺寸，作为根布局的 layoutId 交给 [ReadingCardRow]。
 * 高度是像素；[valueStyle] 是数字读数没缩放过的样式（文字读数为 null），[resolvedFontSize] 是它自动缩小以后实际用的字号。
 *
 * 读数自己更新时（[LiveReading]）这一排不重组，也就不会重新量。高度变了布局系统会往上传，只有字号变了的要另外说一声（[watch]）。
 */
private class ReadingCardMetrics {
    var labelHeight = 0
    var valueHeight = 0
    var valueStyle: TextStyle? = null
    var resolvedFontSize: TextUnit = TextUnit.Unspecified
        private set

    private var measuring = false
    private var outdated by mutableIntStateOf(0)

    /** 读数排好了，字号是 [size]。这一排正在量的时候马上就会来读，不用通知。 */
    fun onFontSize(size: TextUnit) {
        if (size == resolvedFontSize) return
        resolvedFontSize = size
        if (!measuring) outdated++
    }

    /** 在这一排量的过程里调：量一次，以后读数自己换了字号时让这一排重新量。 */
    inline fun <T> watch(measure: () -> T): T {
        outdated
        measuring = true
        return try {
            measure()
        } finally {
            measuring = false
        }
    }
}

/** 数字读数的字号，交给 [readingRowPlan]；文字读数、字号单位不是 sp 时为 null（不参与统一）。 */
private fun ReadingCardMetrics.valueFont(): ValueFont? {
    val style = valueStyle ?: return null
    val resolved = resolvedFontSize
    if (!style.fontSize.isSp || !resolved.isSp) return null
    return ValueFont(style.fontSize.value, resolved.value, if (style.lineHeight.isEm) style.lineHeight.value else Float.NaN)
}

/** [ReadingCardRow] 里的一格，量出来的尺寸，像素。 */
internal sealed interface ReadingRowItem {
    val height: Int

    /** 读数卡：整张卡高 [height]，其中标签高 [labelHeight]、读数行高 [valueHeight]；数字读数的字号见 [value]，文字读数为 null。 */
    data class Card(override val height: Int, val labelHeight: Int, val valueHeight: Int, val value: ValueFont? = null) : ReadingRowItem

    /** 不是读数卡的子项（或读数卡外面又包了一层），只参与取最高。 */
    data class Other(override val height: Int) : ReadingRowItem
}

/**
 * 一张读数卡里数字读数的字号，sp：样式字号 [styleSp]、自动缩小以后实际用的 [resolvedSp]。
 * 样式的行高是 em 时 [lineHeightEm] 是倍数（[NumericText] 把读数行收紧成「字号 × 倍数」），否则是 NaN（字体自带的行高）。
 */
internal data class ValueFont(val styleSp: Float, val resolvedSp: Float, val lineHeightEm: Float = Float.NaN)

/**
 * 一排读数卡的计划：标签至少多高（像素）、数字读数的统一缩小比例、这一排多高（像素，还没按约束夹）。
 * 不可变；值没变时读它的读数卡不会重组。
 */
internal data class ReadingRowPlan(val labelMinHeight: Int, val valueScale: Float, val height: Int)

/**
 * 算一排的计划。纯函数，单元测试覆盖。
 *
 * - 标签至少高：各读数卡标签高的最大值。
 * - 每张数字读数卡的比例（[valueRatio]）：放得下、没缩过的是 1，缩过的是实际字号 ÷ 样式字号（sp）。
 * - 统一比例 c：[uniformValues] 为 true 时取各数字读数卡比例的最小值，不低于 [floor]、不高于 1；没有数字读数卡或为 false 时是 1。
 * - 行高：比例高于 c 的数字读数卡，读数缩到「样式字号 × c」以后的读数行高按像素重算（[scaledValueHeight]），别的读数行不变；
 *   再把标签换成至少高，取各格的最大值；非读数卡取自己的高度。
 *
 * @param spToPx 按这一排的屏幕密度和字体倍数把 sp 换成像素，和文字排版用的换算相同（大字体下不是线性的）。
 */
internal fun readingRowPlan(items: List<ReadingRowItem>, uniformValues: Boolean, floor: Float, spToPx: (Float) -> Float): ReadingRowPlan {
    val cards = items.filterIsInstance<ReadingRowItem.Card>()
    val labelMinHeight = cards.maxOfOrNull { it.labelHeight } ?: 0
    val ratios = cards.mapNotNull { card -> card.value?.let { valueRatio(it, spToPx) } }
    val scale = if (uniformValues && ratios.isNotEmpty()) ratios.min().coerceIn(min(floor, 1f), 1f) else 1f
    val height = items.maxOfOrNull { item ->
        when (item) {
            is ReadingRowItem.Other -> item.height
            is ReadingRowItem.Card ->
                item.height - item.labelHeight + labelMinHeight - item.valueHeight + scaledValueHeight(item, scale, spToPx)
        }
    } ?: 0
    return ReadingRowPlan(labelMinHeight, scale, height.coerceAtLeast(0))
}

/**
 * 数字读数的比例：实际字号就是放得下时那一档（[numericFitFontPx]，差不到半档）的算 1；否则是实际字号 ÷ 样式字号（sp）。
 * 不能拿 sp 的比值直接和 1 比：字体倍数在 1.03 以上时放得下的读数也落在比样式字号小一点的整档上
 * （24 sp 在 1.3 倍下约 0.976、1.5 倍下约 0.917），会让整排在谁都不用缩的时候也缩一点。
 * 字号是 NaN、0、负数、无穷大时返回 null，不参与统一。
 */
private fun valueRatio(font: ValueFont, spToPx: (Float) -> Float): Float? {
    val style = font.styleSp
    val resolved = font.resolvedSp
    if (!(style > 0f) || !style.isFinite() || !(resolved > 0f) || !resolved.isFinite()) return null
    val halfStep = spToPx(NumericShrinkStep.value) / 2
    return if (spToPx(resolved) > numericFitFontPx(style, spToPx) - halfStep) 1f else min(resolved / style, 1f)
}

/**
 * 读数卡的读数缩到整排比例 [scale] 以后，读数行多高，像素。只会估高，不会估矮：估矮了最后一行说明会被挤、读数会被再缩一档。
 *
 * 比例不高于 [scale] 的卡（自己缩得更小）和文字读数不变。别的卡的读数排在「样式字号 × scale」以下最高的那一档上（和放置时一样
 * 留 [ScaledSizeMargin]），字号按 [spToPx] 换成像素：大字体下大字号放大得少，按 sp 的比例缩会估矮。
 * - 行高是 em 时，[NumericText] 把读数行收紧成「字号像素 × 倍数」四舍五入，直接按新字号算。
 * - 否则读数行是字体自带的行高，和字号像素成正比，但上下两头各自取整：按比例从量出来的高度推，最多比实际矮不到 2 像素，
 *   所以向上取整以后再加 1 像素。
 */
private fun scaledValueHeight(card: ReadingRowItem.Card, scale: Float, spToPx: (Float) -> Float): Int {
    val font = card.value ?: return card.valueHeight
    val ratio = valueRatio(font, spToPx) ?: return card.valueHeight
    if (ratio <= scale) return card.valueHeight
    val resolvedPx = spToPx(font.resolvedSp)
    val scaledPx = numericFitFontPx(font.styleSp * scale + ScaledSizeMargin, spToPx)
    if (scaledPx >= resolvedPx - PxTolerance) return card.valueHeight
    val em = font.lineHeightEm
    return if (em > 0f && em.isFinite()) {
        // 四舍五入正好落在 .5 附近时，sp 和像素来回换算的误差可能让实际往上取，这里也往上取
        floor(scaledPx * em + 0.5f + PxTolerance).toInt()
    } else {
        ceil(card.valueHeight * scaledPx / resolvedPx).toInt() + 1
    }
}

/** 像素里只差浮点误差那么一点时当作相等。 */
private const val PxTolerance = 1e-3f

/**
 * 读数样式按整排比例缩小时多给的字号，sp。NumericText 按「最小字号 + 整数个 1 sp」取放得下的最大一档，
 * 整排比例正好是某一格自己缩到的那一档时，sp 和像素来回换算的误差可能让上限落在那一档下面一点点，结果多缩一档。
 */
private const val ScaledSizeMargin = 0.01f

/** 读数样式按整排（或表格里整列，见 [ColumnFontFit]）的比例缩小，多给 [ScaledSizeMargin]。 */
internal fun TextStyle.scaledBy(scale: Float): TextStyle = copy(fontSize = (fontSize.value * scale + ScaledSizeMargin).sp)

/** 测量时把高度交给 [report]，尺寸和位置不变。 */
private fun Modifier.reportHeight(report: (Int) -> Unit): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    report(placeable.height)
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/**
 * 量的时候高度不设上限，报的高度按约束夹住，内容贴上边。给 [ReadingCardRow] 放置那一份里的数字读数用：
 * 读数跟着整排缩小以后的行高是估的，万一估矮了一点，读数照这一排的字号排、往下多占一点，
 * 不会因为自动缩小看到「高度放不下」再缩一档。
 */
private fun Modifier.unboundedHeight(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
    layout(placeable.width, placeable.height.coerceIn(constraints.minHeight, constraints.maxHeight)) { placeable.place(0, 0) }
}

/** 至少 [minHeight] 像素高，内容贴上边，下面补空白。 */
private fun Modifier.minHeightTop(minHeight: Int): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    val height = max(placeable.height, minHeight).coerceIn(constraints.minHeight, constraints.maxHeight)
    layout(placeable.width, height) { placeable.place(0, 0) }
}

// 窄屏大字那一张用来看对齐：标签一行、两行混排的那一排，三个读数应当顶边齐平、字号一致
@Preview(name = "读数卡", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "读数卡 · 窄屏大字", widthDp = 360, fontScale = 1.3f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ReadingCardPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReadingCardRow {
                ReadingCard("倾角", "1.2°", size = ReadingCardSize.Large)
                ReadingCard("左右 X", "+0.8°", size = ReadingCardSize.Large)
                ReadingCard("前后 Y", "−12.9°", size = ReadingCardSize.Large)
            }
            ReadingCardRow {
                ReadingCard("磁场 μT", "47.3")
                ReadingCard("磁偏角", "−5.8°")
                ReadingCard("校准状态", "良好", numeric = false)
            }
            ReadingCardRow {
                ReadingCard("最小", "41.2", size = ReadingCardSize.Small)
                ReadingCard("平均", "46.0", size = ReadingCardSize.Small)
                ReadingCard("最大", "73.9", size = ReadingCardSize.Small)
            }
            ReadingCardRow {
                ReadingCard("RGB", "94 107 140", size = ReadingCardSize.Compact)
                ReadingCard("HSL", "222 19 46", size = ReadingCardSize.Compact)
                ReadingCard("亮度", "42%", size = ReadingCardSize.Compact)
            }
            // 标签一行、两行混排，一格带单位的长读数要缩小
            ReadingCardRow {
                ReadingCard("双频卫星", "4")
                ReadingCard("L1 多走的路", "4.1\u00A0m")
                ReadingCard("伪距法的噪声", "±12\u00A0TECU")
            }
            ReadingCardRow {
                ReadingCard("照度计", "318", caption = "lx", onClick = {})
                ReadingCard("水平仪", "0.6°", caption = "倾角", onClick = {})
                ReadingCard("指南针", "247°", caption = "西南", onClick = {})
            }
        }
    }
}

@Preview(name = "最后一格滑进来", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ReadingCardRowSharePreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            listOf(0f, 0.3f, 0.7f, 1f).forEach { share ->
                ReadingCardRow(lastShare = { share }) {
                    ReadingCard("磁场 μT", "47.3", size = ReadingCardSize.Small)
                    ReadingCard("校准状态", "良好", size = ReadingCardSize.Small, numeric = false)
                    ReadingCard("磁偏角", "−5.8°", size = ReadingCardSize.Small)
                }
            }
        }
    }
}
