package dev.toolbox.ui.components

import android.graphics.RenderNode
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.CanvasHolder
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.node.requireView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot

/*
 * 只重画自己的画布。
 *
 * Compose 的一个页面在系统看来是一个 View：里面任何一层重画，这个 View 就整块失效，整个窗口跟着重画一遍。
 * 实时曲线、指针每秒动几十次，页面上没变的卡片、文字也就每秒陪着画几十次，时间大半花在它们身上。
 *
 * 这里让画布自带一个 [RenderNode]（[LivePicture]）。画的内容里读到的状态变了，只重录这个节点，再请系统走一帧；
 * 页面那个 View 不失效，系统算出来的脏区就只有这一块。画出来的东西和 `drawBehind`、`drawWithCache` 一样。
 *
 * 滚到屏幕外面去的不重录，也不为它走帧；滚回来的那一帧画之前补录，看到的总是最新的。
 */

/** 默认往四周多留多少：圆头的线、描边会比画布大出一点，留在这个范围里的照样画得出来。 */
internal val LiveBleed = 8.dp

/**
 * 同 `Modifier.drawBehind`，但 [onDraw] 里读到的状态变了只重画自己这一块，不带着整个页面重画。
 * 实时曲线、指针、表盘这类每秒动几十次的图形用它；一次画好就不动的图形用普通的 `drawBehind`。
 *
 * @param bleed 画到画布外面的部分最多超出多少；再往外会被裁掉（`drawBehind` 不裁）。
 */
fun Modifier.liveDraw(bleed: Dp = LiveBleed, onDraw: DrawScope.() -> Unit): Modifier =
    this then LiveDrawElement(bleed, onDraw) { onDrawBehind(onDraw) }

/**
 * 同 `Modifier.drawWithCache`，但只重画自己这一块，见 [liveDraw]。[onBuild] 里读到的状态变了才重新备料，
 * 画的时候读到的变了只重画。
 */
fun Modifier.liveDrawWithCache(bleed: Dp = LiveBleed, onBuild: LiveCacheScope.() -> LiveDrawing): Modifier =
    this then LiveDrawElement(bleed, onBuild, onBuild)

/** 同 `Canvas`，但只重画自己这一块，见 [liveDraw]。 */
@Composable
fun LiveCanvas(modifier: Modifier, bleed: Dp = LiveBleed, onDraw: DrawScope.() -> Unit) =
    Spacer(modifier.liveDraw(bleed, onDraw))

/** [liveDrawWithCache] 备料时的环境，用法和 `drawWithCache` 里的一样。 */
class LiveCacheScope internal constructor() : Density {
    override var density: Float = 1f
        internal set
    override var fontScale: Float = 1f
        internal set

    /** 画布多大（像素）。 */
    var size: Size = Size.Zero
        internal set
    var layoutDirection: LayoutDirection = LayoutDirection.Ltr
        internal set

    /** 备好料以后怎么画。 */
    fun onDrawBehind(block: DrawScope.() -> Unit): LiveDrawing = LiveDrawing(block)
}

/** [LiveCacheScope.onDrawBehind] 的结果。 */
class LiveDrawing internal constructor(internal val block: DrawScope.() -> Unit)

/** [key] 是调用方给的那个 lambda，换了才算画法变了。 */
private class LiveDrawElement(
    private val bleed: Dp,
    private val key: Any,
    private val build: LiveCacheScope.() -> LiveDrawing,
) : ModifierNodeElement<LiveDrawNode>() {
    override fun create() = LiveDrawNode(bleed, build)

    override fun update(node: LiveDrawNode) = node.update(bleed, build)

    override fun InspectorInfo.inspectableProperties() {
        name = "liveDraw"
        properties["bleed"] = bleed
    }

    override fun equals(other: Any?) = other is LiveDrawElement && other.bleed == bleed && other.key === key

    override fun hashCode() = bleed.hashCode() * 31 + key.hashCode()
}

private class LiveDrawNode(
    private var bleed: Dp,
    private var build: LiveCacheScope.() -> LiveDrawing,
) : DelegatingNode(), DrawModifierNode, ObserverModifierNode {

    private val picture = LivePicture(::paint)
    private val drawScope = CanvasDrawScope()
    private val cache = LiveCacheScope()

    /** 备好的画法；null 表示要重新备料。 */
    private var drawing: LiveDrawing? = null

    /** 备料时读到的状态单独观察：它们变了才重新备料，曲线每帧换数据不会。 */
    private val buildReads = delegate(ReadsNode { drawing = null; picture.invalidate() })
    private val buildBlock: () -> Unit = { drawing = build(cache) }

    /** 正在录的画布，只在 [paint] 里有值。 */
    private var target: Canvas? = null
    private val drawBlock: () -> Unit = {
        val canvas = target
        val block = drawing?.block
        if (canvas != null && block != null) drawScope.draw(cache, cache.layoutDirection, canvas, cache.size, block)
    }

    // 重画由 onObservedReadsChanged 和 update 自己安排，不让 Compose 顺手把整层都作废
    override val shouldAutoInvalidate: Boolean get() = false

    override fun onAttach() = picture.attach(requireView(), this)

    override fun onDetach() = picture.detach()

    fun update(bleed: Dp, build: LiveCacheScope.() -> LiveDrawing) {
        this.bleed = bleed
        this.build = build
        drawing = null
        picture.invalidate()
    }

    override fun onObservedReadsChanged() = picture.invalidate()

    override fun ContentDrawScope.draw() {
        if (cache.size != size || cache.density != density || cache.fontScale != fontScale || cache.layoutDirection != layoutDirection) {
            cache.size = size
            cache.density = density
            cache.fontScale = fontScale
            cache.layoutDirection = layoutDirection
            drawing = null
        }
        val canvas = drawContext.canvas.nativeCanvas
        if (canvas.isHardwareAccelerated) {
            val out = ceil(bleed.toPx()).toInt()
            if (drawing == null) picture.invalidate()
            picture.setBounds(-out, -out, ceil(size.width).toInt() + out, ceil(size.height).toInt() + out)
            picture.drawTo(canvas)
        } else {
            // 软件画布（截图、预览）不认 RenderNode，照普通的 drawBehind 画，状态由外面那层观察
            val now = drawing ?: build(cache)
            now.block(this)
        }
        drawContent()
    }

    private fun paint(canvas: Canvas) {
        if (drawing == null) buildReads.observeReads(buildBlock)
        target = canvas
        try {
            observeReads(drawBlock)
        } finally {
            target = null
        }
    }
}

/**
 * 一幅一直在动的画里不怎么变的那部分（坐标网格、刻度的字）：单独录一份，[draw] 的 `key` 没变就直接贴上去，
 * 不用每一帧都把同样的字和线再写一遍。在 [liveDraw]、[liveDrawWithCache] 画的时候用，一幅画一份。
 */
internal class StillPicture {
    private val node = RenderNode("still")
    private val holder = CanvasHolder()
    private val scope = CanvasDrawScope()
    private var key: Any? = null

    /**
     * 画 [block]，坐标和 [target] 一样，画到外面的部分最多超出 [bleed]。
     * [block] 用到的东西变了 [key] 就要跟着变，包括状态：这里读到的状态没人观察。
     */
    fun draw(target: DrawScope, key: Any, bleed: Dp = LiveBleed, block: DrawScope.() -> Unit) = with(target) {
        val canvas = drawContext.canvas.nativeCanvas
        if (!canvas.isHardwareAccelerated) {
            block()
            return@with
        }
        val out = ceil(bleed.toPx()).toInt()
        val moved = node.setPosition(-out, -out, ceil(size.width).toInt() + out, ceil(size.height).toInt() + out)
        if (moved || key != this@StillPicture.key || !node.hasDisplayList()) {
            this@StillPicture.key = key
            val recording = node.beginRecording()
            try {
                recording.translate(out.toFloat(), out.toFloat())
                holder.drawInto(recording) { scope.draw(target, layoutDirection, this, size, block) }
            } finally {
                node.endRecording()
            }
        }
        canvas.drawRenderNode(node)
    }
}

/**
 * 圆头的线段，同 `drawLine(cap = StrokeCap.Round)`，每帧都在动的线用它。
 * 斜着的圆头线在系统里要当路径画：先在另一张图上描出形状，再贴过来，每一帧都来一遍。转个角度画成圆角矩形就没有这一步。
 */
fun DrawScope.drawCapsule(color: Color, start: Offset, end: Offset, width: Float) {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val radius = width / 2f
    val canvas = drawContext.canvas
    canvas.save()
    canvas.translate(start.x, start.y)
    canvas.rotate(Math.toDegrees(atan2(dy, dx).toDouble()).toFloat())
    drawRoundRect(color, Offset(-radius, -radius), Size(hypot(dx, dy) + width, width), CornerRadius(radius))
    canvas.restore()
}

/** 只用来观察状态的节点。 */
private class ReadsNode(private val onChanged: () -> Unit) : Modifier.Node(), ObserverModifierNode {
    override fun onObservedReadsChanged() = onChanged()
}

/**
 * 一块自己持有的画面：内容录在自带的 [RenderNode] 里，变了只重录它，见本文件开头。只在主线程用。
 *
 * @param paint 怎么画。坐标原点就是放它的地方，画到 [setBounds] 外面的会被裁掉。
 */
internal class LivePicture(private val paint: (Canvas) -> Unit) {
    private var node = RenderNode("live")
    private val holder = CanvasHolder()
    private var owner: DelegatableNode? = null
    private var frames: LiveFrames? = null
    private var dirty = true

    /** 上次看的时候在不在屏幕上，和那以后又录了几次。 */
    private var onScreen = true
    private var recordsSinceLook = 0

    /** 已经排进 [LiveFrames]：等这一帧画之前重录，或者在屏幕外面等着滚回来。 */
    var queued = false

    /**
     * 画它的那个东西已经挂上了。
     *
     * @param root 页面那个 View。
     * @param owner 画它的那个节点，用来看它在不在屏幕上；不给就当一直在。
     */
    fun attach(root: View, owner: DelegatableNode? = null) {
        this.owner = owner
        frames = LiveFrames.of(root)
        dirty = true
        onScreen = true
        recordsSinceLook = 0
    }

    /** 不再画它了。[discard] 时马上清空，里面有相机画面这类占着东西的才需要。 */
    fun detach(discard: Boolean = false) {
        frames?.release()
        frames = null
        owner = null
        queued = false
        if (discard) {
            node.discardDisplayList()
        } else if (node.hasDisplayList()) {
            // 换一张新的，旧的不清空：列表里删掉的一行还在淡出，那一行的图层里仍贴着它，没人用了系统会回收
            node = RenderNode("live")
        }
    }

    /** 内容变了：下一帧画之前重录。 */
    fun invalidate() {
        dirty = true
        // 还没画过第一次（例如 ReadingCardRow 仅用于测量的探针）：recordIfNeeded 也不会录，不必白请一帧
        if (!node.hasDisplayList()) return
        val frames = frames ?: return
        // 在屏幕外面等着的，可能刚被挪回来（上面的内容一下子收起来了）又没有别的东西在动：自己请一帧
        if (queued && !onScreen && isOnScreen()) frames.wake() else frames.request(this)
    }

    fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
        if (node.setPosition(left, top, right, bottom)) dirty = true
    }

    /** 画到页面的（硬件）画布上。 */
    fun drawTo(canvas: android.graphics.Canvas) {
        if (dirty || !node.hasDisplayList()) record()
        canvas.drawRenderNode(node)
    }

    /**
     * 画之前由 [LiveFrames] 调。还没画过第一次的不管，页面画它的时候自然会录。
     * 返回 false 表示它在屏幕外面，没有录：留着，以后每一帧再问一次。
     */
    fun recordIfNeeded(): Boolean {
        if (frames != null && dirty && node.hasDisplayList()) {
            if (!isOnScreen()) return false
            record()
        }
        queued = false
        return true
    }

    /** 在不在屏幕上，四周多算一点。在的时候隔 [LOOK_EVERY] 次才真看一次（要从这里一层层换算到根）。 */
    private fun isOnScreen(): Boolean {
        if (onScreen && ++recordsSinceLook < LOOK_EVERY) return true
        recordsSinceLook = 0
        val coordinates = owner?.requireLayoutCoordinates()?.takeIf { it.isAttached } ?: return true
        val root = coordinates.findRootCoordinates()
        val box = root.localBoundingBoxOf(coordinates, clipBounds = false)
        val margin = SCREEN_MARGIN - minOf(node.left, node.top)
        onScreen = box.right > -margin && box.bottom > -margin && box.left < root.size.width + margin && box.top < root.size.height + margin
        return onScreen
    }

    private fun record() {
        dirty = false
        val canvas = node.beginRecording()
        try {
            canvas.translate(-node.left.toFloat(), -node.top.toFloat())
            holder.drawInto(canvas) { paint(this) }
        } finally {
            node.endRecording()
        }
    }

    private companion object {
        const val LOOK_EVERY = 8

        /** 离屏幕边这么多像素以内算在屏幕上：快滚的时候提前一点录好。 */
        const val SCREEN_MARGIN = 160
    }
}

/**
 * 一个窗口里所有 [LivePicture] 共用一份：记下这一帧哪几块要重录，等系统画之前一起录，一块一帧最多录一次。只在主线程用。
 */
private class LiveFrames private constructor(private val root: View) : ViewTreeObserver.OnPreDrawListener {
    private var users = 0
    private var pending = ArrayList<LivePicture>()
    private var spare = ArrayList<LivePicture>()

    /** 变过、但在屏幕外面没录的。不为它们走帧：要滚回来，窗口自己总得画，那一帧画之前补上。 */
    private var away = ArrayList<LivePicture>()
    private var observer: ViewTreeObserver? = null

    fun request(picture: LivePicture) {
        if (picture.queued) return
        picture.queued = true
        if (pending.isEmpty()) askForFrame()
        pending += picture
    }

    /** 在外面等着的有一块回到屏幕上了：走一帧，画之前会补录。 */
    fun wake() = askForFrame()

    /**
     * 请系统走一帧，但不让 [root] 自己失效：只告诉它的上级「里面有东西变了」。[root] 的内容不用重录，
     * 换过内容的 RenderNode 才算脏区。Compose 改图层的位置、透明度时走的也是这条路。
     */
    private fun askForFrame() {
        listen()
        root.parent?.onDescendantInvalidated(root, root)
    }

    /** 窗口换过以后（少见）[View.getViewTreeObserver] 会是另一个，要重新登记。 */
    private fun listen() {
        val now = root.viewTreeObserver
        if (now === observer) return
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        now.addOnPreDrawListener(this)
        observer = now
    }

    override fun onPreDraw(): Boolean {
        if (pending.isNotEmpty() || away.isNotEmpty()) {
            // 录的时候又变的排到下一帧
            val now = pending
            pending = spare
            if (away.isNotEmpty()) {
                now += away
                away.clear()
            }
            for (picture in now) if (!picture.recordIfNeeded()) away += picture
            now.clear()
            spare = now
        }
        return true
    }

    fun release() {
        if (--users > 0) return
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        observer = null
        pending.clear()
        away.clear()
        all.remove(root)
    }

    companion object {
        /** 用到 [LivePicture] 的窗口，没有画面了就去掉，不留住 View。 */
        private val all = HashMap<View, LiveFrames>()

        fun of(root: View): LiveFrames = all.getOrPut(root) { LiveFrames(root) }.also { it.users++ }
    }
}
