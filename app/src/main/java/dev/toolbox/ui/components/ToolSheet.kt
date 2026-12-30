package dev.toolbox.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 从底部升起的深色卡片，离屏幕边缘 12 dp，圆角 32：说明卡（[InfoSheet]）和各页的校准卡都用它。
 * 上面一行是标题和关闭按钮（所属分类色 [accentColor]），下面是 [content]，各块相隔 [contentGap]。
 *
 * 要放在铺满整屏的容器里（[ToolScaffold] 的 overlay 参数就是这样的位置），它自己处理系统栏和键盘的避让。
 * 打开时：点卡片外面、按返回键、点关闭按钮、把卡片往下拖都会调用 [onDismiss]；卡片后面的页面不响应点击。
 * 往下拖时卡片跟着手指走，松手时甩得够快或拖过卡片高度的四分之一就关掉，否则弹回原位；拖到一半被系统打断也弹回原位。
 * 内容太长（大字体、键盘弹出）时卡片内部可以滚动，滚到顶以后再往下拖才拖卡片；滚上去的内容在卡片上沿淡出（[scrollEdgeFade]）。
 */
@Composable
fun ToolSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    accentColor: Color,
    title: String,
    closeContentDescription: String,
    modifier: Modifier = Modifier,
    contentGap: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = ToolboxTheme.motion
    val density = LocalDensity.current
    // 含键盘：打字时卡片整个让到键盘上方
    val insets = WindowInsets.safeDrawing
    val below = remember(insets, density) { { insets.getBottom(density) + with(density) { SheetMargin.roundToPx() } } }
    // 从收起开始：点开时才创建的卡片，第一次也从底下升起来
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = visible
    Box(modifier.fillMaxSize()) {
        if (visible) {
            BackHandler(onBack = onDismiss)
            // 卡片外的透明层：点一下关闭，同时挡住后面页面的点击。原型没有遮罩，这里也不加颜色。
            Box(
                Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics { }
                    .pointerInput(onDismiss) { detectTapGestures { onDismiss() } },
            )
        }
        AnimatedVisibility(
            visibleState = shown,
            enter = motion.sheetEnter(below),
            exit = motion.sheetExit(below),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(insets)
                .padding(SheetMargin),
        ) {
            SheetCard(visible, onDismiss, accentColor, title, closeContentDescription, contentGap, content)
        }
    }
}

@Composable
private fun SheetCard(
    visible: Boolean,
    onDismiss: () -> Unit,
    accentColor: Color,
    title: String,
    closeContentDescription: String,
    contentGap: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val motion = ToolboxTheme.motion
    val density = LocalDensity.current
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val drag = remember(scope, motion, density) {
        SheetDrag(scope, motion, density) { currentOnDismiss() }
    }
    val dragEnd = remember { DragEnd() }
    // 往下甩走、还没滑完又打开的，把拖出去的那段收回来
    LaunchedEffect(visible) { if (visible) drag.settleBack() }
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { drag.height = it.height }
            // 只在绘制阶段读拖动距离：拖的时候不重组
            .graphicsLayer { translationY = drag.offset }
            .clip(ToolboxTheme.shapes.sheet)
            .background(colors.inkFill)
            // 吃掉卡片上的点击，免得落到后面的透明层把卡片关掉；点空白处收起键盘
            .pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }
            // 手指真的抬起来才算松手。抬手从外往里传，这里先记下，里面的滚动随后才收尾；被系统取消时里面先收尾，这里还没记
            .pointerInput(drag) {
                awaitPointerEventScope {
                    while (true) {
                        val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                        drag.lifted = changes.none { it.pressed || it.isConsumed }
                    }
                }
            }
            // 手指竖着拖都先到下面的滚动，内容不用滚时也一样；它用不完的转给 drag
            .nestedScroll(drag)
            // 滚动不认鼠标，鼠标拖的到这里来
            .draggable(
                state = rememberDraggableState { delta -> drag.dragBy(delta) },
                orientation = Orientation.Vertical,
                interactionSource = dragEnd,
                onDragStopped = { velocity -> if (dragEnd.cancelled) drag.settleBack() else drag.release(velocity) },
            )
            .semantics { paneTitle = title }
            // 内容长到要滚时（大字体），滚上去的内容在卡片上沿渐渐淡进深色底，不是被上沿一刀切；不滚时不画
            .scrollEdgeFade(scroll, colors.inkFill)
            .verticalScroll(scroll)
            .animateContentSize(motion.layoutChange())
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(contentGap),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = typography.sheetTitle.headingLineBreak(),
                color = colors.onInk,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            CircleIconButton(
                icon = ToolboxIcons.Close,
                onClick = onDismiss,
                contentDescription = closeContentDescription,
                containerColor = accentColor,
                contentColor = colors.ink,
                size = 44.dp,
            )
        }
        content()
    }
}

/**
 * [ToolSheet] 上的胶囊按钮，高 52：[primary] 是分类色 [accentColor] 底深字，否则白底深字；不可用时深灰底、浅灰字。
 */
@Composable
fun SheetButton(
    text: String,
    onClick: () -> Unit,
    accentColor: Color,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> colors.trackOnInk
            primary -> accentColor
            else -> colors.card
        },
        animationSpec = motion.controlColor(),
        label = "sheet-button-bg",
    )
    val fg by animateColorAsState(if (enabled) colors.ink else colors.onInkSecondary, motion.controlColor(), label = "sheet-button-fg")
    Box(
        modifier = modifier
            .heightIn(min = 52.dp)
            .pressable(enabled = enabled, onClick = onClick)
            .background(bg, ToolboxTheme.shapes.pill)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = ToolboxTheme.typography.secondaryButton.headingLineBreak(), color = fg, textAlign = TextAlign.Center)
    }
}

/**
 * 卡片往下拖：[offset] 跟着手指（只能往下，往上拖到原位为止），松手时按速度和距离决定关掉还是弹回。
 * 同时是卡片内容滚动的 [NestedScrollConnection]：内容滚到顶以后剩下的下拉交给卡片，卡片被拖下去时上推先把卡片推回去。
 */
@Stable
private class SheetDrag(
    private val scope: CoroutineScope,
    private val motion: ToolboxMotion,
    density: Density,
    private val onDismiss: () -> Unit,
) : NestedScrollConnection {
    private val dismissVelocity = with(density) { DismissVelocity.toPx() }
    private val heading = DragHeading(density)

    /** 手指是自己抬起来的，不是被系统取消的。 */
    var lifted = false

    /** 卡片往下移了多少（px）。 */
    var offset by mutableFloatStateOf(0f)
        private set

    /** 卡片高度（px），用来算拖过多少算关掉。 */
    var height = 0

    private var settling: Job? = null

    /** 拖动 [delta]（往下为正），返回实际用掉的部分。 */
    fun dragBy(delta: Float): Float {
        settling?.cancel()
        if (offset <= 0f) heading.start()
        heading.move(Offset(0f, delta))
        val next = (offset + delta).coerceAtLeast(0f)
        val used = next - offset
        offset = next
        return used
    }

    /** 松手：甩得够快，或拖过卡片高度的 [DismissFraction] 且没有往回甩，就关掉；否则弹回。 */
    fun release(measured: Float) {
        if (offset <= 0f) return
        // 急停时测出来的速度可能是反的，照它走会弹回原位
        val velocity = if (heading.agrees(Offset(0f, measured))) measured else 0f
        val dismiss = velocity > dismissVelocity || (velocity > -dismissVelocity && offset > height * DismissFraction)
        if (dismiss) onDismiss()
        // 关掉时整张滑出去由收起的动画做，这里只把手指的速度加上去：两个弹簧一样，合起来正好是带着这个速度往下走
        settle(if (dismiss) offset else 0f, velocity)
    }

    /** 回到原位。 */
    fun settleBack() {
        if (offset > 0f) settle(0f, 0f)
    }

    private fun settle(target: Float, velocity: Float) {
        settling?.cancel()
        settling = scope.launch {
            animate(offset, target, initialVelocity = velocity, animationSpec = motion.layoutChange()) { value, _ ->
                offset = value
            }
        }
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y < 0f && offset > 0f) Offset(0f, dragBy(available.y)) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y > 0f) Offset(0f, dragBy(available.y)) else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (offset <= 0f) return Velocity.Zero
        if (lifted) release(available.y) else settleBack()
        return available
    }
}

/** 卡片离屏幕边缘多远。 */
private val SheetMargin = 12.dp

/** 拖过卡片高度的这个比例，松手就关掉。 */
private const val DismissFraction = 0.25f

/** 往下甩的速度超过这个就关掉，不管拖了多远。 */
private val DismissVelocity = 900.dp
