package dev.toolbox.feature.hid

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.liveDraw
import dev.toolbox.ui.theme.SmoothCornerCovers
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay

/*
 * 蓝牙遥控的触摸板：一整块半透明的板，下沿两条细缝分出左右键。页面上和全屏用同一块，都放在分类色的底上。
 */

/** 触摸板占满给它的地方。手指按着的地方有一个圆点；左右键可以按住不放，再用另一根手指拖。 */
@Composable
internal fun Touchpad(
    sink: TouchpadSink,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    touches: MutableState<List<Offset>> = remember { mutableStateOf(emptyList()) },
) {
    val card = ToolboxTheme.colors.card
    val description = stringResource(R.string.hid_touchpad_hint)
    val shape = ToolboxTheme.shapes.tile
    val outside = Category.WIRELESS.color.container
    val corners = remember { SmoothCornerCovers() }
    Column(
        modifier
            .fillMaxSize()
            // 手指移动时每帧都重画，不按圆角裁切：画成方的，再用外面的底色盖住四个角
            .drawWithContent {
                drawContent()
                corners.draw(this, shape, outside)
            }
            .clipToBounds(),
        verticalArrangement = Arrangement.spacedBy(Seam),
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                // 手指滑到下面的键上时，圆点要在键底下露出来
                .liveDraw(bleed = Seam + KeyHeight) {
                    drawRect(card, alpha = PAD_ALPHA)
                    touches.value.forEach { drawCircle(card, FingerRadius.toPx(), it) }
                }
                .then(if (enabled) Modifier.padGestures(sink, touches) else Modifier)
                .clearAndSetSemantics { contentDescription = description },
        )
        Row(Modifier.height(KeyHeight), horizontalArrangement = Arrangement.spacedBy(Seam)) {
            PadKey(MOUSE_LEFT, stringResource(R.string.hid_left_button), sink, enabled, Modifier.weight(1f))
            PadKey(MOUSE_RIGHT, stringResource(R.string.hid_right_button), sink, enabled, Modifier.weight(1f))
        }
    }
}

/** 板下沿的一个键：按着变成实心，抬手松开。 */
@Composable
private fun PadKey(mask: Int, label: String, sink: TouchpadSink, enabled: Boolean, modifier: Modifier) {
    val card = ToolboxTheme.colors.card
    val latest by rememberUpdatedState(sink)
    var pressed by remember { mutableStateOf(false) }
    val press = Modifier.pointerInput(mask) {
        awaitEachGesture {
            awaitFirstDown().consume()
            pressed = true
            latest.button(mask, true)
            try {
                do {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            } finally {
                pressed = false
                latest.button(mask, false)
            }
        }
    }
    Box(
        modifier
            .fillMaxHeight()
            .drawBehind { drawRect(card, alpha = if (pressed) 1f else PAD_ALPHA) }
            .then(if (enabled) press else Modifier)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (enabled) onClick { latest.click(mask); true }
            },
    )
}

/** 把手指的位置交给 [TouchpadGestures]。按下就消费，页面不会跟着滚。 */
@Composable
private fun Modifier.padGestures(sink: TouchpadSink, touches: MutableState<List<Offset>>): Modifier {
    val latest by rememberUpdatedState(sink)
    return pointerInput(touches) {
        val gestures = TouchpadGestures(latest)
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = if (gestures.waiting) withTimeoutOrNull(TAP_DRAG_MILLIS) { awaitPointerEvent() } else awaitPointerEvent()
                    if (event == null) {
                        gestures.settle()
                        continue
                    }
                    // 手势被系统抢走时（比如三指截屏），收到的「抬起」是已经消费过的。
                    // 一趟同时取绘制坐标、手势坐标和整批的最后时间。抬起的触点也计入时间。
                    val changes = event.changes
                    val positions = ArrayList<Offset>(changes.size)
                    val points = ArrayList<TouchPoint>(changes.size)
                    var consumed = false
                    var millis = 0L
                    for (i in changes.indices) {
                        val change = changes[i]
                        if (change.isConsumed) consumed = true
                        millis = maxOf(millis, change.uptimeMillis)
                        if (change.pressed) {
                            val p = change.position
                            positions.add(p)
                            points.add(TouchPoint(change.id.value, p.x.toDp().value, p.y.toDp().value))
                        }
                        change.consume()
                    }
                    touches.value = positions
                    if (points.isEmpty() && consumed) gestures.cancel() else gestures.onTouch(points, millis)
                }
            }
        } finally {
            touches.value = emptyList()
            gestures.cancel()
        }
    }
}

/**
 * 全屏的触摸板。上下各留一条空白，点上面那条退出；下面那条挨着左右键，容易误点，不管退出。
 * 刚进来时下面写几秒怎么退出。从屏幕边上划进来也算在板上，不触发系统的返回。
 */
@Composable
internal fun TouchpadFullscreen(visible: Boolean, sink: TouchpadSink, onExit: () -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visible = visible, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
        var hint by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) {
            delay(HINT_MILLIS)
            hint = false
        }
        // 上下一样高；摄像头开孔落在上面那条里
        val margin = max(FullscreenMargin, WindowInsets.displayCutout.asPaddingValues().calculateTopPadding() + 12.dp)
        Column(
            Modifier
                .fillMaxSize()
                .background(Category.WIRELESS.color.container)
                // 不漏到后面的页面上
                .pointerInput(Unit) {},
        ) {
            val exitLabel = stringResource(R.string.hid_exit_fullscreen)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(margin)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onExit,
                    )
                    .semantics { contentDescription = exitLabel },
            )
            Touchpad(sink, enabled = visible, modifier = Modifier.weight(1f).padding(horizontal = 16.dp).systemGestureExclusion())
            Box(Modifier.fillMaxWidth().height(margin), contentAlignment = Alignment.Center) {
                // 写全路径：Column 里的同名扩展会先被选中
                androidx.compose.animation.AnimatedVisibility(visible = hint, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
                    Text(stringResource(R.string.hid_fullscreen_hint), style = ToolboxTheme.typography.sectionLabel, color = ToolboxTheme.colors.ink)
                }
            }
        }
    }
}

private const val HINT_MILLIS = 3_000L
private val FullscreenMargin = 56.dp

/** 板是半透明的白。 */
private const val PAD_ALPHA = 0.4f

/** 板上的缝宽。 */
private val Seam = 3.dp
private val KeyHeight = 76.dp
private val FingerRadius = 26.dp

@Preview(name = "触摸板 · 全屏", widthDp = 390, heightDp = 844)
@Composable
private fun TouchpadFullscreenPreview() = ToolboxTheme(reducedMotion = true) {
    TouchpadFullscreen(visible = true, sink = TouchpadSink.None, onExit = {})
}

@Preview(name = "触摸板 · 两指按着", widthDp = 390, heightDp = 480)
@Composable
private fun TouchpadTouchedPreview() = ToolboxTheme(reducedMotion = true) {
    Box(Modifier.background(Category.WIRELESS.color.container).padding(20.dp)) {
        Touchpad(TouchpadSink.None, enabled = true, touches = remember { mutableStateOf(listOf(Offset(420f, 420f), Offset(600f, 360f))) })
    }
}
