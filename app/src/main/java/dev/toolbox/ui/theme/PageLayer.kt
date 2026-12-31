package dev.toolbox.ui.theme

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy as LayerStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/*
 * 转场里的页和卡片怎么画。
 *
 * 每一页始终按整屏排版、停在原来的位置。在动的时候它自己那里什么也不画，只把画面录成一张图；
 * 最上面一层透明的画布（[PageOverlay]）再把这些图按各自的框缩放、裁圆角、盖上卡片的底色画出来。
 * 所以动的过程中没有任何排版，也不挡下面那页的点击：正在收回的页只是画布上的一张图。
 * 下面那页退后时也只是画小一点，页里的坐标不变。
 */

/** 屏幕是直角时，圆角从 0 长到卡片圆角所需的「比整屏小多少」。 */
private val CornerRamp = 64.dp

/** 读圆角大小时假设的卡片尺寸（px），只对百分比圆角有影响。 */
private val CornerProbeSize = Size(400f, 400f)

/** 展开到这个程度以后就能点页面里的东西；再早，看到的位置和实际的位置差得多。 */
private const val TouchableOpenness = 0.95f

/** 转场里的一页的图和坐标，每页一份。 */
internal class PageCanvas {
    /** 在动时才有。 */
    var picture: GraphicsLayer? = null
    var coordinates: LayoutCoordinates? = null
    val outline = SmoothRoundRectPath()
}

/** 各页的图，给 [PageOverlay] 画。 */
internal class PageCanvases {
    private val all = HashMap<String, PageCanvas>()

    operator fun get(id: String): PageCanvas = all.getOrPut(id) { PageCanvas() }

    fun drop(id: String) {
        all -= id
    }
}

/**
 * 包住一整页。停着时照常画，被上面的页盖住时按它打开的程度退后、压暗、错开；在动时只录成图，由 [PageOverlay] 画。
 * 不是最上面的一页、或者还没展开到差不多时，不接受点击。
 */
@Composable
internal fun Modifier.pageSurface(transitions: PageTransitions, layer: PageLayer): Modifier {
    val layers = transitions.layers
    val canvases = transitions.canvases
    // 按页的 id 记，不按 layer 这个对象：展开刚走完就返回时，下面那页会换一个新的对象，图和坐标要接着用
    val canvas = remember(canvases, layer.id) { canvases[layer.id] }
    val context = LocalGraphicsContext.current
    val moving = layer.moving
    // 整页的图有两三百万像素，只在动的时候有，停下就还掉
    val picture = remember(canvas, context, moving) {
        if (moving) context.createGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen } else null
    }
    canvas.picture = picture
    DisposableEffect(picture) { onDispose { picture?.let(context::releaseGraphicsLayer) } }
    DisposableEffect(canvases, layer.id) { onDispose { canvases.drop(layer.id) } }
    val hold = remember(layers, layer.id) { HoldScroll { layers.anyMovingOn(layer.id) } }
    return this
        .nestedScroll(hold)
        .pointerInput(layers, layer) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val open = layers.topId == layer.id && (layer.goal == PageGoal.REST || layer.openness(layers.root) >= TouchableOpenness)
                    if (!open) event.changes.forEach { it.consume() }
                }
            }
        }
        .graphicsLayer()
        .drawWithContent {
            if (layer.covered) return@drawWithContent
            val target = canvas.picture
            if (layer.moving && target != null) {
                if (layer.ready) target.record { this@drawWithContent.drawContent() }
            } else {
                covered(transitions, layer.id) { this@drawWithContent.drawContent() }
            }
        }
        // 上面每帧重画的只有这一层的外壳，页面自己不重画。退后时先画成一张图再缩，不然每一帧都要按新的大小重画一遍字
        .graphicsLayer { compositingStrategy = if (layer.depth.active && !layer.moving) LayerStrategy.Offscreen else LayerStrategy.Auto }
        .onPlaced { canvas.coordinates = it }
        .then(if (layer.covered) Modifier.clearAndSetSemantics { } else Modifier)
}

/**
 * 有页正从这一页展开、或往这一页收回时，这一页不滚动：收回的落点在起步时就定了，列表再一滚，卡片和那一页就错开了。
 * 只吃掉滚动的距离和甩出去的速度，点击照常；手指一直没抬的话，动画走完接着能滚。
 */
private class HoldScroll(private val holding: () -> Boolean) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset = if (holding()) available else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity = if (holding()) available else Velocity.Zero
}

/** 画一页的内容，按上面盖着的页打开的程度错开（横滑）、退后（展开）、压暗。 */
private inline fun DrawScope.covered(transitions: PageTransitions, pageId: String, content: DrawScope.() -> Unit) {
    val layers = transitions.layers
    val scale = layers.depth(pageId)?.scale ?: 1f
    translate(left = layers.aside(pageId)) {
        if (scale == 1f) {
            content()
        } else {
            // 缩小以后四边空出来的一圈，和页面的底色一样，看不出页面的边
            drawRect(transitions.background)
            scale(scale) { content() }
        }
    }
    val dim = layers.dim(pageId)
    if (dim > 0f) drawRect(PageMotion.Veil, alpha = dim)
}

/** 盖在所有页上面的画布，画正在动的那几页。不接受点击，没有页在动时什么也不画。 */
@Composable
internal fun PageOverlay(transitions: PageTransitions) {
    Spacer(
        Modifier
            .fillMaxSize()
            .graphicsLayer()
            .drawBehind {
                val layers = transitions.layers
                for (i in layers.all.indices) {
                    val layer = layers.all[i]
                    if (layer.moving && layers.isRoot(layer)) moving(transitions, layer)
                }
            },
    )
}

private fun DrawScope.moving(transitions: PageTransitions, layer: PageLayer) {
    val layers = transitions.layers
    val frame = layer.frame.value
    if (frame.width <= 0f || frame.height <= 0f) return
    if (layer.move == PageMove.SLIDE) {
        translate(frame.left, frame.top) { clipRect(0f, 0f, layers.root.width, layers.root.height) { page(transitions, layer) } }
        return
    }
    val cover = layer.cover(layers.root)
    val opacity = layer.opacity(layers.root)
    val card = layer.key?.let { key -> layer.parentId?.let { transitions.card(it, key) } }
    // 从卡片来的页贴着那张卡片：又有一页横滑进来、把下面那页带着错开时，它跟着一起走
    val aside = layer.parentId?.let(layers::aside) ?: 0f
    // 刚离开、快落回卡片时，和下面那页一起退后，见 [PageLayer.resting]
    val scale = layers.scaleOn(layer)
    val center = Offset(layers.root.width / 2f, layers.root.height / 2f)
    withTransform({
        translate(aside, 0f)
        scale(scale, scale, center)
        translate(frame.left, frame.top)
    }) {
        rounded(transitions.canvases[layer.id].outline, layers, layer, frame) {
            // 整页第一次上色最费时间，等露出来再画就会在半路卡一下：趁框几乎没动，先垫在最底下画，上面盖得严严实实，看不见
            if (layer.warmsUnder(cover, opacity, hasCard = card != null)) {
                scale(frame.width / layers.root.width, pivot = Offset.Zero) { page(transitions, layer) }
            }
            // 底色全盖着时才可能透出下面的卡片：先画放大到框那么宽的卡片，下面铺满它的底色，不会透出别的卡片。
            // 卡片已经不在了（在页面里删掉了那条记录）就没有可露的，底色直接淡掉
            if (opacity < 1f && card != null) {
                drawRect(layer.cardColor, size = frame.size)
                val picture = card.picture()
                if (picture != null && layer.cardRect.width > 0f) {
                    scale(frame.width / layer.cardRect.width, pivot = Offset.Zero) { drawLayer(picture) }
                }
            }
            if (cover < 1f) scale(frame.width / layers.root.width, pivot = Offset.Zero) { page(transitions, layer) }
            val veil = if (cover < 1f) cover else opacity
            if (veil > 0f) drawRect(layer.cardColor, size = frame.size, alpha = veil)
            // 卡片被那一页的浮动栏压着：框里叠一份栏，框外露着的是原位的那条，两边对得上
            if (layer.underBar) {
                val under = (layers.depth(layer.parentId)?.scale ?: 1f) / scale
                withTransform({
                    translate(-frame.left, -frame.top)
                    scale(under, under, center)
                }) {
                    layer.parentId?.let { transitions.bars[it] }?.draw?.invoke(this, layers.barAlpha(layer))
                }
            }
            // 卡片不在了、底色淡掉时，透出来的那一页自己已经压暗了，不再压一遍
            val dim = layers.dimOn(layer) * if (card == null) opacity else 1f
            if (dim > 0f) drawRect(PageMotion.Veil, size = frame.size, alpha = dim)
        }
    }
}

/** 一页的图，连同画在它里面的页。 */
private fun DrawScope.page(transitions: PageTransitions, layer: PageLayer) {
    val layers = transitions.layers
    val picture = transitions.canvases[layer.id].picture ?: return
    covered(transitions, layer.id) { drawLayer(picture) }
    layers.forEachMovingOn(layer.id) { moving(transitions, it) }
}

/** 裁成框的圆角，见 [frameCorner]。屏幕的圆角是普通圆弧，越接近铺满越不带平滑，两条边才贴得上。 */
private inline fun DrawScope.rounded(outline: SmoothRoundRectPath, layers: PageLayers, layer: PageLayer, frame: Rect, content: DrawScope.() -> Unit) {
    val root = layers.root
    val open = layer.openness(root)
    val lack = maxOf(root.width - frame.width, root.height - frame.height, 0f)
    val radius = frameCorner(layer.cardRadius, layers.corner, open, lack, CornerRamp.toPx())
    clipRounded(outline, frame.size, radius, if (layers.corner > 0f) layer.cardSmoothing * (1f - open) else layer.cardSmoothing, content)
}

/**
 * 从原点起、大小 [area] 的一块，按圆角 [radius] 裁。大小每帧都在变的大块用。
 *
 * 圆角只碰得到最上面和最下面两条窄带，中间那一大段按矩形裁。按路径裁切每帧都要在 CPU 上画一张和裁切范围一样大的蒙版，
 * 整页是两三百万像素，两条窄带合起来不到十分之一，画出来完全一样。
 */
internal inline fun DrawScope.clipRounded(
    outline: SmoothRoundRectPath,
    area: Size,
    radius: Float,
    smoothing: Float,
    content: DrawScope.() -> Unit,
) {
    val w = area.width
    val h = area.height
    if (radius <= 0f) {
        clipRect(0f, 0f, w, h) { content() }
        return
    }
    val path = outline.update(0f, 0f, w, h, radius, smoothing)
    val band = ceil(radius * (1f + smoothing)).coerceAtMost(h / 2f)
    clipRect(0f, 0f, w, band) { clipPath(path) { content() } }
    clipRect(0f, band, w, h - band) { content() }
    clipRect(0f, h - band, w, h) { clipPath(path) { content() } }
}

/**
 * 打开页面的卡片：点它打开的页面从这张卡片展开，关闭时收回这里。
 *
 * - [key] 用目标页面的路由（`Routes.tool(id)`、`Routes.category(c)`、`Routes.dataSource(key)`），为 null 时什么也不做
 *   （例如本机不支持的工具）。同一屏上不要有两张同键的卡片。
 * - [shape] 是卡片的形状（`ToolboxTheme.shapes.card` 这类圆角矩形），转场时页面的圆角从它的圆角开始变；
 *   [color] 是卡片的底色，展开的开头和收回的末尾由它铺满容器。
 * - 只给成格的卡片和「记录」里的每一条用；别处通栏的列表行、设置项和按钮不加，从那里打开的页面整屏滑入。
 * - 放在卡片修饰符链的最前面（在 clip、background、点击之前），这样整张卡片（连底色和形状）都参与变换。
 *   外边距（列表行之间的 padding）放在它前面，不算进卡片。
 */
fun Modifier.sharedCard(key: String?, shape: Shape, color: Color): Modifier =
    if (key == null) this else this then SharedCardElement(key, shape, color)

private data class SharedCardElement(
    private val key: String,
    private val shape: Shape,
    private val color: Color,
) : ModifierNodeElement<SharedCardNode>() {
    override fun create() = SharedCardNode(key, shape, color)

    override fun update(node: SharedCardNode) = node.update(key, shape, color)

    override fun InspectorInfo.inspectableProperties() {
        name = "sharedCard"
        properties["key"] = key
    }
}

/** 登记卡片；它正对应着一页的转场时，自己不画，录成图给 [PageOverlay] 缩放着画。 */
private class SharedCardNode(private var key: String, private var shape: Shape, private var color: Color) :
    Modifier.Node(),
    DrawModifierNode,
    LayoutAwareModifierNode,
    CompositionLocalConsumerModifierNode {

    private var transitions: PageTransitions? = null
    private var pageId: String? = null
    private var coordinates: LayoutCoordinates? = null
    private var picture: GraphicsLayer? = null

    private val card = PageCard().also {
        it.bounds = ::bounds
        it.picture = ::ensurePicture
    }

    override fun onDetach() {
        unregister()
        release()
        coordinates = null
        transitions = null
        pageId = null
    }

    fun update(key: String, shape: Shape, color: Color) {
        if (key != this.key) {
            unregister()
            this.key = key
            register()
        }
        this.shape = shape
        this.color = color
        describe()
        invalidateDraw()
    }

    private fun describe() {
        // 圆角按 dp 定义，和卡片大小无关；百分比圆角（胶囊）这里拿到的值不准，卡片不用那种形状
        card.radius = (shape as? CornerBasedShape)?.topStart?.toPx(CornerProbeSize, requireDensity()) ?: 0f
        // 普通圆角（RoundedCornerShape）按平滑度 0 处理，转场里的圆角和卡片一样
        card.smoothing = (shape as? SmoothCornerShape)?.smoothing ?: 0f
        card.color = color
    }

    private fun register() {
        val page = pageId ?: return
        transitions?.addCard(page, key, card)
    }

    private fun unregister() {
        val page = pageId ?: return
        transitions?.removeCard(page, key, card)
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        if (transitions != null) return
        // 第一次放好时登记：一张卡片从头到尾都在同一页里，这两样不会变
        transitions = currentValueOf(LocalPageTransitions)
        pageId = currentValueOf(LocalPageLayer)?.id
        card.shown = currentValueOf(LocalCardsShown)
        describe()
        register()
    }

    private fun bounds(): Rect? {
        val page = transitions?.canvases?.get(pageId ?: return null)?.coordinates?.takeIf { it.isAttached } ?: return null
        val own = coordinates?.takeIf { it.isAttached } ?: return null
        return page.localBoundingBoxOf(own, clipBounds = false)
    }

    private fun ensurePicture(): GraphicsLayer? {
        if (!isAttached) return null
        return picture ?: requireGraphicsContext().createGraphicsLayer().also { picture = it }
    }

    private fun release() {
        picture?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        picture = null
    }

    override fun ContentDrawScope.draw() {
        val page = pageId
        val moving = if (page != null) transitions?.layers?.movingFrom(page, key) else null
        if (moving == null) {
            release()
            drawContent()
        } else {
            ensurePicture()?.record { this@draw.drawContent() }
        }
    }
}

/** 一页底部的浮动栏：占的地方（页面坐标，连同阴影），和转场里叠在页上面的那份的画法（按给的不透明度）。 */
internal class PageBar(val bounds: () -> Rect?, val draw: DrawScope.(alpha: Float) -> Unit)

/** 浮动栏的阴影在边界外面占的地方：压着的卡片按它算，录成图时也留出来，不会被裁掉。 */
private val BarHaloRoom = 32.dp

/**
 * 贴着屏幕底边的浮动栏（首页的导航栏、工具页底部的操作行）用：从被它压着的卡片打开页面、往那里收回时，在那页的框里再叠一份栏，
 * 淡出、淡入（[PageBarFade]），收回的最后一帧不会突然盖到卡片上。栏自己一直在原位照常画，别的时候没有开销。
 *
 * 放在修饰符链的最前面，外边距和手势条的留白也包在里面。一页只能有一条。
 */
fun Modifier.pageBar(): Modifier = this then PageBarElement

private data object PageBarElement : ModifierNodeElement<PageBarNode>() {
    override fun create() = PageBarNode()

    override fun update(node: PageBarNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "pageBar"
    }
}

private class PageBarNode : Modifier.Node(), DrawModifierNode, LayoutAwareModifierNode, CompositionLocalConsumerModifierNode {
    private var transitions: PageTransitions? = null
    private var pageId: String? = null
    private var coordinates: LayoutCoordinates? = null
    private var picture: GraphicsLayer? = null
    private val fade = Paint()
    private val bar = PageBar(::bounds) { drawAbove(it) }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        if (transitions != null) return
        val page = currentValueOf(LocalPageLayer)?.id ?: return
        pageId = page
        transitions = currentValueOf(LocalPageTransitions)?.also { it.bars[page] = bar }
    }

    override fun onDetach() {
        transitions?.bars?.let { if (it[pageId] === bar) it -= pageId!! }
        release()
        transitions = null
        pageId = null
        coordinates = null
    }

    private fun release() {
        picture?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        picture = null
    }

    private fun bounds(): Rect? {
        val page = transitions?.canvases?.get(pageId ?: return null)?.coordinates?.takeIf { it.isAttached } ?: return null
        val own = coordinates?.takeIf { it.isAttached } ?: return null
        val room = haloRoom()
        return page.localBoundingBoxOf(own, clipBounds = false).let { Rect(it.left - room, it.top - room, it.right + room, it.bottom) }
    }

    private fun haloRoom(): Float = with(requireDensity()) { ceil(BarHaloRoom.toPx()) }

    override fun ContentDrawScope.draw() {
        drawContent()
        if ((pageId?.let { transitions?.layers?.countUnderBar(it) } ?: 0) == 0) {
            release()
            return
        }
        // 叠的那份录成一张图，每帧只改画它时的不透明度：阴影是模糊画出来的，不能每帧重画
        val target = picture ?: requireGraphicsContext().createGraphicsLayer().also {
            it.compositingStrategy = CompositingStrategy.Offscreen
            picture = it
        }
        val room = haloRoom()
        target.record(IntSize(ceil(size.width + 2 * room).toInt(), ceil(size.height + room).toInt())) {
            translate(room, room) { this@draw.drawContent() }
        }
    }

    private fun DrawScope.drawAbove(alpha: Float) {
        val target = picture ?: return
        val place = bounds() ?: return
        if (alpha <= 0f) return
        // 一张图一帧里只有一个不透明度。平时只有一页叠它，直接改；一收一开两页同时叠、各有各的浓度时，才各包一层
        val several = (pageId?.let { transitions?.layers?.countUnderBar(it) } ?: 0) > 1
        target.alpha = if (several) 1f else alpha
        translate(place.left, place.top) {
            if (!several || alpha >= 1f) {
                drawLayer(target)
            } else {
                val canvas = drawContext.canvas
                canvas.saveLayer(Rect(0f, 0f, target.size.width.toFloat(), target.size.height.toFloat()), fade.also { it.alpha = alpha })
                drawLayer(target)
                canvas.restore()
            }
        }
    }
}
