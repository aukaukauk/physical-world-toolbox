package dev.toolbox.ui.theme

import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.ceil

/*
 * 转场里的一整页怎么画。接在共享边界（`sharedBounds`，尺寸每帧跟着容器变）的后面：先 [pageFrame]，再 [pagePicture]。
 * 下面那页、横滑的页也用它们，那时尺寸不变，不缩放也不裁。
 */

/** [pageFrame] 每帧都要用的东西，每页一份。 */
internal class PageFrameState {
    /** 圆角的轮廓。 */
    val outline = SmoothRoundRectPath()

    /** 已经画过至少一帧。 */
    var drawn = false
}

/**
 * 卡片底色盖住页面的程度（1 全盖住，0 完全露出页面）。打开时跟着 [opening] 退掉，整页跟着 [fadeIn] 淡入；
 * 收起时（[closing]）只看框现在多高，[done] 把高度换成走完了几成。只在主线程的绘制阶段读。
 */
internal class PageCover(
    private val opening: State<Float>,
    private val fadeIn: State<Float>,
    private val closing: () -> Boolean,
    private val done: (Float) -> Float,
) : State<Float> {
    /** 框这一帧的高度（px）。排版时写，绘制时读，同一帧里就对得上。 */
    var height: Float by mutableFloatStateOf(0f)

    private var lastOpening = 0f
    private var lastAlpha = 1f
    private var handOver: CloseHandOver? = null
    private var farthest = 0f

    /**
     * 收起走到了几成，只进不退。转场结束的那一帧，框已经不归转场管、页面却还没拿掉，这时量到的是整屏的高度；
     * 照着算就成了「还没开始收」，页面盖着卡片，卡片跟着少画一帧，看着就是闪一下。
     */
    private fun closed(): Pair<CloseHandOver, Float> {
        val now = done(height)
        val hand = handOver ?: CloseHandOver(now, lastOpening).also {
            handOver = it
            farthest = now
        }
        farthest = maxOf(farthest, now)
        return hand to farthest
    }

    override val value: Float
        get() {
            if (!closing()) {
                handOver = null
                return opening.value.also { lastOpening = it }
            }
            val (hand, now) = closed()
            return hand.cover(now)
        }

    /** 整页的不透明度：只在打开的头一小段不是 1。收起时停在当时的值上，后面的淡出见 [fading]。 */
    val pageAlpha: Float
        get() = if (closing()) lastAlpha else fadeIn.value.also { lastAlpha = it }

    /** 收起时底色盖满以后还剩多浓；没盖满、或者不在收起时为 null，照常画页面。 */
    val fading: Float?
        get() {
            if (!closing()) return null
            val (hand, now) = closed()
            return if (hand.cover(now) < 1f) null else hand.left(now)
        }
}

/**
 * 把页面裁成容器的圆角，再盖上卡片的底色（[cover] 是盖住的程度，只在绘制阶段读，不重组；横滑时没有卡片，不盖）。
 *
 * 圆角只碰得到最上面和最下面两条窄带，中间那一大段按矩形裁。按路径裁切每帧都要在 CPU 上画一张和裁切范围一样大的蒙版，
 * 整页是两三百万像素，两条窄带合起来不到十分之一，画出来完全一样。
 *
 * 展开的第一帧只画底色，页面留到下一帧再画：第一帧还要组合和排版，本来就是最慢的一帧，再把整页画成一张图会更晚出来，
 * 而这时底色正把页面全盖着，画了也看不见。[cover] 一变就会重画，不会漏掉。收起时底色盖满以后页面也不再画，只把底色淡出。
 */
internal fun Modifier.pageFrame(
    transitions: PageTransitions,
    key: String,
    rampPx: Float,
    state: PageFrameState,
    cover: PageCover,
): Modifier = drawWithContent {
    val active = transitions.activeKey == key
    val fading = if (active) cover.fading else null
    val veil = fading ?: if (active) cover.value else 0f
    val color = transitions.cardColor(key)
    val hidden = fading != null || (!state.drawn && veil >= 1f && color.alpha == 1f)
    state.drawn = true
    val radius = transitions.morphRadius(key, size.width, size.height, rampPx)
    if (radius <= 0f) {
        page(color, veil, hidden)
        return@drawWithContent
    }
    val page = this
    val smoothing = transitions.cardSmoothing(key)
    val path = state.outline.update(0f, 0f, size.width, size.height, radius, smoothing)
    val band = ceil(radius * (1f + smoothing)).coerceAtMost(size.height / 2f)
    clipRect(bottom = band) { clipPath(path) { page.page(color, veil, hidden) } }
    clipRect(top = band, bottom = size.height - band) { page.page(color, veil, hidden) }
    clipRect(top = size.height - band) { clipPath(path) { page.page(color, veil, hidden) } }
}

private fun ContentDrawScope.page(color: Color, veil: Float, hidden: Boolean) {
    if (!hidden) drawContent()
    if (veil > 0f) drawRect(color, alpha = veil)
}

/**
 * 页面一直按转场结束后的大小排版，容器变大变小时整页按宽度缩放。
 *
 * [moving] 期间整页先画进一张图，每帧只缩放、移动这张图：直接缩放的话，页面上的每个字、每个圆角每帧都要按新的比例重新画。
 * 页面里有东西在变时，系统只重画图里变了的那一块；转场一结束就不再用这张图，停下以后没有开销。
 */
internal fun Modifier.pagePicture(moving: () -> Boolean): Modifier = this then PagePictureElement(moving)

private data class PagePictureElement(private val moving: () -> Boolean) : ModifierNodeElement<PagePictureNode>() {
    override fun create() = PagePictureNode(moving)

    override fun update(node: PagePictureNode) {
        node.moving = moving
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "pagePicture"
    }
}

private class PagePictureNode(var moving: () -> Boolean) : Modifier.Node(), LayoutModifierNode {

    /** 页面排版用的约束：转场结束后的大小（共享边界先按目标大小排一遍，再按这一帧的大小排）。 */
    private var pageConstraints: Constraints? = null

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        if (isLookingAhead) pageConstraints = constraints
        val page = measurable.measure(pageConstraints ?: constraints)
        val width = constraints.constrainWidth(page.width)
        val height = constraints.constrainHeight(page.height)
        val scale = if (page.width > 0) width.toFloat() / page.width else 1f
        return layout(width, height) {
            page.placeWithLayer(0, 0) {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0f, 0f)
                compositingStrategy = if (moving()) CompositingStrategy.Offscreen else CompositingStrategy.Auto
            }
        }
    }
}
