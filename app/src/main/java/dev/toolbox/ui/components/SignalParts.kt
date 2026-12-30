package dev.toolbox.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/*
 * 几个射频页面共用的部分：大数字加一张图的主读数区、信号列表的一行。
 */

/**
 * 主读数区：大数字靠左，下面是一张图 [graphic]，贴着左右和底边（要留的边由图自己留）。
 *
 * @param value 已格式化好的读数；为 null 时先空着，等久了写「—」。由写数字的控件自己读，见 [LiveReading]。
 * @param description 读屏念的整句，图不单独念。读屏要用时才读。
 * @param sentence 不为 null 时不写读数，写这一句原因（「飞行模式」），占一样高。
 * @param clipContent 图铺到圆角上去的才要裁。图自己让开了圆角的传 false，见 [InstrumentPanel]。
 */
@Composable
fun GraphicPanel(
    containerColor: Color,
    value: () -> String?,
    unit: String,
    description: () -> String,
    sentence: String? = null,
    clipContent: Boolean = true,
    graphic: @Composable () -> Unit,
) {
    val padding = ToolboxDimens.PanelPadding
    InstrumentPanel(
        containerColor = containerColor,
        modifier = Modifier.spoken(text = description),
        contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        clipContent = clipContent,
    ) {
        FadingReading(
            value = value,
            unit = unit,
            style = ToolboxTheme.typography.readingHero,
            unitStyle = ToolboxTheme.typography.unitLarge,
            modifier = Modifier.padding(start = padding, top = padding, end = padding),
            sentence = sentence,
            sentenceScale = PANEL_SENTENCE_SCALE,
        )
        graphic()
    }
}

/** 同上，[value]、[description] 是固定的，或者一秒最多变几次。 */
@Composable
fun GraphicPanel(
    containerColor: Color,
    value: String?,
    unit: String,
    description: String,
    sentence: String? = null,
    clipContent: Boolean = true,
    graphic: @Composable () -> Unit,
) = GraphicPanel(containerColor, { value }, unit, { description }, sentence, clipContent, graphic)

/** 主读数区里的一句原因：最长的「无 SIM 卡」也放得下一行。 */
private const val PANEL_SENTENCE_SCALE = 0.36f

/** 装 [SignalRow] 的白卡片。 */
@Composable
fun SignalList(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.whiteTile().padding(vertical = 8.dp), content = content)
}

/**
 * 样子同 [SignalList]，行放在 [SlidingRow] 里。给行会增删、换位置的列表用。
 *
 * [MotionRow] 靠一遍遍重新布局挪动行：滑动的每一帧，整页都要重新布局，整个窗口跟着重画。这里的行一次就放到新位置，
 * 滑动和淡入只改这一行图层的位移和透明度，行里的内容、别的行都不用动。
 *
 * @param slides 这一刻行能不能滑，见 [rememberRowMotion]；不能滑时直接到位。
 */
@Composable
fun SlidingSignalList(slides: Boolean, modifier: Modifier = Modifier, content: @Composable SlidingListScope.() -> Unit) {
    val motion = ToolboxTheme.motion
    val scope = rememberCoroutineScope()
    val list = remember(scope) { SlidingListScope(scope) }
    SideEffect {
        list.slides = slides
        list.slideSpec = motion.layoutChange(SLIDE_THRESHOLD_PX)
        list.fadeSpec = motion.itemFade()
    }
    Layout(
        content = { list.content() },
        // 滑到一半的行伸到卡片外面的那截裁掉。按矩形裁就够，不用描圆角
        modifier = modifier.whiteTile().clipToBounds().padding(vertical = 8.dp).onPlaced { list.place.at = it },
        measurePolicy = SlidingListPolicy,
    )
}

/** 滑到离终点不足半个像素就算到了。 */
private const val SLIDE_THRESHOLD_PX = 0.5f

/** [SlidingSignalList] 里各行共用的。 */
@Stable
class SlidingListScope internal constructor(internal val scope: CoroutineScope) {
    /** 行能不能滑。图层里读：滑到一半不让滑了，直接到位。 */
    internal var slides by mutableStateOf(false)
    internal var slideSpec: FiniteAnimationSpec<Float> = snap()
    internal var fadeSpec: FiniteAnimationSpec<Float> = snap()
    internal val place = PlaceOnScreen()

    // 一次放置后，等布局结束再问窗口位置。还没开始的这批共用一次淡入，晚到的行另起一批。
    private var pending: ArrayList<SignalFade>? = null

    internal fun appear(row: SignalFade) {
        val waiting = pending
        if (waiting != null) {
            waiting.add(row)
            return
        }
        val batch = arrayListOf(row)
        pending = batch
        scope.launch {
            pending = null
            val window = place.window()
            val visible = ArrayList<SignalFade>()
            // 一起提交离屏行的透明度，保证相应的图层能收到变化。
            Snapshot.withMutableSnapshot {
                for (i in batch.indices) {
                    val item = batch[i]
                    if (!item.active) continue
                    if (window == null || window.intersects(item.top, item.bottom)) {
                        visible.add(item)
                    } else {
                        item.alpha.floatValue = 1f
                    }
                }
            }
            if (visible.isEmpty()) return@launch
            runRowFade(fadeSpec) { value ->
                for (i in visible.indices) {
                    val item = visible[i]
                    if (item.active) item.alpha.floatValue = value
                }
            }
        }
    }
}

internal class SignalFade(val top: Int, val bottom: Int) {
    val alpha = mutableFloatStateOf(0f)
    var active = true
}

/**
 * [SlidingSignalList] 的一行，放在 `key(…)` 里面。第一次出现时淡入；上面的行增删、变高变矮以后滑到新位置。
 *
 * @param slot 这一行排第几个。排第几个变了的行不滑：直接放到新位置，重新淡入。不传就是换到哪儿都滑过去。
 */
@Composable
fun SlidingListScope.SlidingRow(slot: Int = 0, content: @Composable () -> Unit) {
    SignalItem(slot, content)
}

/** 同一组连续的设备，序号由放置时的实际顺序决定。换位不必让所有设备跟着重组。 */
@Composable
internal fun SlidingListScope.RankedSignalRow(content: @Composable () -> Unit) {
    SignalItem(null, content)
}

@Composable
private fun SlidingListScope.SignalItem(slot: Int?, content: @Composable () -> Unit) {
    val ranked = slot == null
    val slide = if (ToolboxTheme.motion.reduced) null else remember(this, ranked) { RowSlide(this, ranked) }
    if (slide != null && slot != null) SideEffect { slide.slot = slot }
    Box(if (slide == null) Modifier else remember(slide) { Modifier.layoutId(slide) }) { content() }
}

/** 和 Column 一样从上往下排，每一行怎么走到那里交给它的 [RowSlide]。 */
private object SlidingListPolicy : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val loose = constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity)
        val rows = measurables.map { it.measure(loose) }
        val ahead = isLookingAhead
        return layout(constraints.constrainWidth(rows.maxOfOrNull { it.width } ?: 0), constraints.constrainHeight(rows.sumOf { it.height })) {
            var y = 0
            var rank = 0
            rows.forEachIndexed { i, row ->
                val slide = measurables[i].layoutId as? RowSlide
                // 普通行（例如「未识别」）隔开两组，各组独立从零数。
                if (slide?.ranked != true) rank = 0
                if (slide == null || ahead) {
                    row.placeRelative(0, y)
                } else {
                    if (slide.ranked) slide.slot = rank++
                    slide.moveTo(y, IntSize(row.width, row.height))
                    row.placeRelativeWithLayer(0, y, layerBlock = slide.layer)
                }
                y += row.height
            }
        }
    }
}

/** 一行的滑动和淡入，由 [SlidingListPolicy] 在放这一行的时候推动。只在主线程用。 */
private class RowSlide(private val list: SlidingListScope, val ranked: Boolean = false) {
    /** 排第几个，见 [SlidingRow]。 */
    var slot = 0

    /** 上一次放在哪儿、多大、排第几个；[size] 为 null 是还没放过。 */
    private var y = 0
    private var size: IntSize? = null
    private var placedSlot = 0

    private lateinit var fade: SignalFade

    /** 看上去在哪儿；null 是不用滑，就在 [y]。 */
    private var shown: Animatable<Float, AnimationVector1D>? = null

    /** 给图层的块。位置变了要换一个新的：图层认得出是同一块时不会马上重新取一遍，这一帧就会先跳到终点。 */
    var layer: GraphicsLayerScope.() -> Unit = {}
        private set

    fun moveTo(y: Int, size: IntSize) {
        val before = this.size
        val fresh = before == null || slot != placedSlot
        if (!fresh && y == this.y && size == before) return
        val from = this.y
        this.y = y
        this.size = size
        placedSlot = slot
        if (fresh) appear(y, size.height)
        // 自己的大小变了（多一行说明）时直接到位；放的时候读状态不能让布局盯上
        val slides = !fresh && size == before && Snapshot.withoutReadObservation { list.slides }
        shown = if (slides) slide(from, y, size.height) else null
        layer = layerAt(y, fade.alpha, shown)
    }

    /** 换一个从 0 开始的，这一帧就已经是透明的。 */
    private fun appear(y: Int, height: Int) {
        if (::fade.isInitialized) fade.active = false
        fade = SignalFade(y, y + height)
        list.appear(fade)
    }

    /** 还在滑的带着现在的位置和速度转向 [to]。 */
    private fun slide(from: Int, to: Int, height: Int): Animatable<Float, AnimationVector1D> {
        val moving = shown ?: Animatable(from.toFloat())
        list.scope.launch {
            val now = moving.value.roundToInt()
            if (list.place.shows(minOf(now, to), maxOf(now, to) + height)) {
                moving.animateTo(to.toFloat(), list.slideSpec)
            } else {
                moving.snapTo(to.toFloat())
            }
        }
        return moving
    }

    private fun layerAt(
        y: Int,
        fade: MutableFloatState,
        shown: Animatable<Float, AnimationVector1D>?,
    ): GraphicsLayerScope.() -> Unit = {
        alpha = fade.floatValue
        translationY = if (shown != null && list.slides) (shown.value.roundToInt() - y).toFloat() else 0f
    }
}

/** 记着一块内容放在哪儿，要不要做动画时问一声看不看得见。滚动时不通知谁。 */
internal class PlaceOnScreen {
    var at: LayoutCoordinates? = null

    class Window(private val y: Float, private val height: Int) {
        fun intersects(top: Int, bottom: Int): Boolean = y + bottom > 0f && y + top < height
    }

    /** 放好这一批以后只沿父布局找一次根窗口，不跨帧保存位置。 */
    fun window(): Window? {
        val at = at?.takeIf { it.isAttached } ?: return null
        return Window(at.positionInRoot().y, at.findRootCoordinates().size.height)
    }

    /** 从 [top] 到 [bottom]（离这块内容顶部多少像素）有没有在窗口里的。还不知道放在哪儿时当作有。 */
    fun shows(top: Int, bottom: Int): Boolean = window()?.intersects(top, bottom) ?: true
}

/**
 * 信号列表的一行：左边竖着的强度条，中间名称和一行说明，右边是信号的数字。
 *
 * @param level 强度条的高度，0–1；没有信号为 null，只画底槽。
 * @param side 数字左边的小字（信道号）；没有为 null。
 * @param description 读屏念的整句。
 * @param captionLines 说明最多几行。
 * @param onClick 不为 null 时整行可以点，[onClickLabel] 是读屏念的动作。
 */
@Composable
fun SignalRow(
    level: Float?,
    title: String,
    caption: String?,
    value: String,
    description: String,
    modifier: Modifier = Modifier,
    side: String? = null,
    captionLines: Int = 1,
    onClickLabel: String? = null,
    onClick: (() -> Unit)? = null,
) = SignalRowBody(
    level, title, caption, value,
    modifier
        .then(if (onClick != null) Modifier.pressable(onClickLabel = onClickLabel, onClick = onClick) else Modifier)
        .semantics { contentDescription = description },
    side, captionLines,
)

/** 同上，给可以点、信号每秒都在变的行：[description] 读屏要用时才拼，见 [spoken]。 */
@Composable
fun SignalRow(
    level: Float?,
    title: String,
    caption: String?,
    value: String,
    description: () -> String,
    onClickLabel: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) = SignalRowBody(
    level, title, caption, value,
    modifier.pressable(onClickLabel = onClickLabel, onClick = onClick).spoken(clear = false, text = description),
    side = null, captionLines = 1,
)

@Composable
private fun SignalRowBody(
    level: Float?,
    title: String,
    caption: String?,
    value: String,
    modifier: Modifier,
    side: String?,
    captionLines: Int,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SignalLevel(level)
        Column(Modifier.weight(1f).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = typography.cardTitle, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (caption != null) {
                Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = captionLines, overflow = TextOverflow.Ellipsis)
            }
        }
        if (side != null) {
            NumericText(side, style = typography.numericLabel, color = colors.inkSecondary, autoShrink = false, modifier = Modifier.clearAndSetSemantics { })
        }
        NumericText(value, style = typography.readingStat, color = colors.ink, autoShrink = false, modifier = Modifier.clearAndSetSemantics { })
    }
}

/** 竖着的强度条。最弱也画成一个圆点；新的高度用很短的过渡接上，只重画。滚到窗口外面的行直接画新的高度。 */
@Composable
private fun SignalLevel(level: Float?) {
    val colors = ToolboxTheme.colors
    val target = level ?: 0f
    val initial = remember { DeferredAnimation(target) }
    val shown = initial.forChange(target != initial.initial)
    val place = remember { PlaceOnScreen() }
    if (shown != null) {
        val settle = ToolboxTheme.motion.readingSettle<Float>()
        LaunchedEffect(target) {
            when {
                target == shown.targetValue -> Unit
                place.shows(0, place.at?.size?.height ?: 0) -> shown.animateTo(target, settle)
                else -> shown.snapTo(target)
            }
        }
    }
    val presence = rememberPresence(level != null)
    LiveCanvas(Modifier.size(12.dp, 36.dp).onPlaced { place.at = it }) {
        val radius = CornerRadius(size.width / 2)
        val h = size.width + (size.height - size.width) * (shown?.value ?: initial.initial).coerceIn(0f, 1f)
        drawRoundRect(colors.track, cornerRadius = radius)
        drawRoundRect(colors.ink, Offset(0f, size.height - h), Size(size.width, h), radius, alpha = presence.value)
    }
}

@Preview(name = "信号列表", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun SignalListPreview() {
    ToolboxTheme(reducedMotion = true) {
        SignalList(Modifier.padding(20.dp)) {
            SignalRow(0.8f, "AirPods Pro", "左 90% · 右 90%", "−52", "")
            SignalRow(0.4f, "Home-5G", null, "−71", "", side = "149")
            SignalRow(0f, "一个名字很长很长很长很长的蓝牙键盘", "…3A:9F", "−98", "")
        }
    }
}
