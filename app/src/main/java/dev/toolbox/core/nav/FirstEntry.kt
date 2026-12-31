package dev.toolbox.core.nav

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import dev.toolbox.ui.theme.FrameShare
import dev.toolbox.ui.theme.PageMotion
import dev.toolbox.ui.theme.PageTransitionCount
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.clipRounded
import dev.toolbox.ui.theme.frameCorner
import dev.toolbox.ui.theme.screenCorner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 首次启动：先是引导页 [intro]，看完以后首页 [home] 从点的那个按钮长大到整屏，和点卡片打开页面是同一套弹簧，引导页在下面退后。
 *
 * 首页搭起来最费时间，点下去才搭会卡住动画的头几帧。所以引导页停着不动、用户在读字的时候就在它下面搭好、画好；
 * 那时首页的生命周期只到 CREATED，不读传感器、不接点击、不给读屏，长大得差不多了才放开。
 *
 * 看过引导页以后启动，这里只有首页，什么也不多画。
 *
 * @param started 启动时引导页看过没有。
 * @param intro 引导页；参数在走完时调，传按钮在屏幕上的框。
 */
@Composable
internal fun FirstEntry(
    started: Boolean,
    intro: @Composable (onDone: (from: Rect) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    home: @Composable () -> Unit,
) {
    var entered by rememberSaveable { mutableStateOf(started) }
    var warm by remember { mutableStateOf(entered) }
    val entry = remember { EntryMotion(done = entered) }
    val motion = ToolboxTheme.motion
    val background = ToolboxTheme.colors.background
    val fill = ToolboxTheme.colors.inkFill
    val view = LocalView.current

    if (!warm) {
        LaunchedEffect(Unit) {
            delay(WARM_DELAY_MILLIS)
            warm = true
        }
    }
    if (entered && !entry.done) {
        LaunchedEffect(Unit) {
            PageTransitionCount.begin()
            try {
                launch { entry.depth.animateTo(1f, motion.panelDepth()) }
                entry.share.animateTo(FrameShare.Full, motion.panelOpen())
            } finally {
                PageTransitionCount.end()
                entry.done = true
            }
        }
    }

    Box(
        modifier.onSizeChanged {
            entry.root = it.toSize()
            entry.corner = view.screenCorner()
        },
    ) {
        if (!entry.done) {
            Box(Modifier.fillMaxSize().stepsBack(entry, background)) {
                intro { from ->
                    entry.from = from
                    entered = true
                }
            }
        }
        if (warm || entered) {
            val owner = rememberLifecycleOwner(maxLifecycle = if (entry.open) Lifecycle.State.RESUMED else Lifecycle.State.CREATED)
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                Box(
                    Modifier
                        .fillMaxSize()
                        // 没点之前垫在引导页下面，被它盖得严严实实
                        .zIndex(if (entered) 1f else -1f)
                        .growsFromButton(entry, entered, fill)
                        .then(if (entered) Modifier else Modifier.clearAndSetSemantics { }),
                ) { home() }
            }
        }
    }
}

/** 引导页出来以后隔多久在它下面搭首页：等它自己先显示好。 */
private const val WARM_DELAY_MILLIS = 400L

/** 首页长大的进度。 */
@Stable
private class EntryMotion(done: Boolean) {
    var done by mutableStateOf(done)
    var root = Size.Zero
    var corner = 0f

    /** 点的那个按钮的框。 */
    var from = Rect.Zero
    val share = Animatable(if (done) FrameShare.Full else FrameShare.Closed, FrameShare.Vector)
    val depth = Animatable(0f)
    val outline = SmoothRoundRectPath()

    /** 长到几成，按高度算。 */
    val openness: Float
        get() = EntryGrow.openness(frame.height, from.height, root.height)

    val frame: Rect get() = share.value.between(from, Rect(Offset.Zero, root))

    /** 首页能用了：弹簧最后一截走得很慢，这时已经看不出在动。 */
    val open by derivedStateOf { this.done || share.value.let { minOf(it.place, it.width, it.shape) } >= OPEN_FROM }

    private companion object {
        const val OPEN_FROM = 0.98f
    }
}

/** 首页从按钮长大的途中，各样东西有多浓。纯函数，单元测试覆盖。 */
internal object EntryGrow {
    /** 按钮的底色到这时退完，露出首页。 */
    private const val COVER_GONE = 0.3f

    /** 按钮的底色这么快铺满，盖掉按钮上的字。 */
    private const val COVER_FULL = 0.02f

    fun openness(height: Float, from: Float, full: Float): Float =
        if (full > from) ((height - from) / (full - from)).coerceIn(0f, 1f) else 1f

    /** 首页连同底色整块有多浓。 */
    fun opacity(openness: Float): Float = (openness / COVER_FULL).coerceIn(0f, 1f)

    /** 盖在首页上的按钮底色还剩多浓。 */
    fun cover(openness: Float): Float = (1f - (openness - COVER_FULL) / (COVER_GONE - COVER_FULL)).coerceIn(0f, 1f)
}

/** 屏幕是直角时，圆角从还差这么多铺满时开始变直。 */
private val CornerRamp = 64.dp

/** 引导页：首页长大时退后、压暗，和被页面盖住的那页一样；点的那个按钮不再画。 */
private fun Modifier.stepsBack(entry: EntryMotion, background: Color): Modifier = this
    .graphicsLayer()
    .drawWithContent {
        val depth = entry.depth.value
        if (depth == 0f) {
            drawContent()
        } else {
            drawRect(background)
            scale(1f - PageMotion.Recede * depth) {
                this@drawWithContent.drawContent()
                // 按钮已经长成首页，原处不留一个
                if (EntryGrow.opacity(entry.openness) >= 1f) drawRect(background, entry.from.topLeft, entry.from.size)
            }
            drawRect(PageMotion.Veil, alpha = entry.openness)
        }
    }
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }

/** 首页：点了以后从按钮的框长到整屏，按宽缩放、裁成圆角。 */
private fun Modifier.growsFromButton(entry: EntryMotion, entered: Boolean, fill: Color): Modifier = this
    .pointerInput(entry) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (!entry.open) event.changes.forEach { it.consume() }
            }
        }
    }
    .graphicsLayer()
    .drawWithContent {
        if (entry.done || !entered) {
            drawContent()
            return@drawWithContent
        }
        val frame = entry.frame
        if (frame.width <= 0f || frame.height <= 0f) return@drawWithContent
        val open = entry.openness
        val opacity = EntryGrow.opacity(open)
        val lack = maxOf(size.width - frame.width, size.height - frame.height, 0f)
        val radius = frameCorner(entry.from.height / 2f, entry.corner, open, lack, CornerRamp.toPx())
        translate(frame.left, frame.top) {
            clipRounded(entry.outline, frame.size, radius, 0f) {
                // 底色铺满之前首页不画，不然会从半透明的底色里透出来
                if (opacity >= 1f) {
                    scale(frame.width / size.width, pivot = Offset.Zero) { this@drawWithContent.drawContent() }
                }
                val veil = if (opacity < 1f) opacity else EntryGrow.cover(open)
                if (veil > 0f) drawRect(fill, size = frame.size, alpha = veil)
            }
        }
    }
    // 途中先画成一张图再缩，页面自己不重画
    .graphicsLayer { compositingStrategy = if (entry.done) CompositingStrategy.Auto else CompositingStrategy.Offscreen }
