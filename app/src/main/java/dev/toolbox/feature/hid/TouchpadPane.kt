package dev.toolbox.feature.hid

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CircleIconButton
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.theme.ToolboxTheme

/*
 * 蓝牙遥控的触摸板：一整块板，下沿两条细缝分出左右键。页面上和全屏用同一块。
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
    val mark = Category.WIRELESS.color.container
    val description = stringResource(R.string.hid_touchpad_hint)
    Column(modifier.fillMaxSize().clip(ToolboxTheme.shapes.tile), verticalArrangement = Arrangement.spacedBy(Seam)) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .drawBehind {
                    drawRect(card)
                    touches.value.forEach { drawCircle(mark, FingerRadius.toPx(), it) }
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

/** 板下沿的一个键：按着变色，抬手松开。 */
@Composable
private fun PadKey(mask: Int, label: String, sink: TouchpadSink, enabled: Boolean, modifier: Modifier) {
    val card = ToolboxTheme.colors.card
    val down = Category.WIRELESS.color.container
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
            .drawBehind {
                drawRect(card)
                if (pressed) drawRect(down, alpha = 0.6f)
            }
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
                    // 手势被系统抢走时（比如三指截屏），收到的「抬起」是已经消费过的
                    val stolen = event.changes.none { it.pressed } && event.changes.any { it.isConsumed }
                    event.changes.forEach { it.consume() }
                    val down = event.changes.filter { it.pressed }
                    touches.value = down.map { it.position }
                    if (stolen) {
                        gestures.cancel()
                    } else {
                        gestures.onTouch(
                            down.map { TouchPoint(it.id.value, it.position.x.toDp().value, it.position.y.toDp().value) },
                            event.changes.maxOf { it.uptimeMillis },
                        )
                    }
                }
            }
        } finally {
            touches.value = emptyList()
            gestures.cancel()
        }
    }
}

/** 全屏的触摸板：除了右上角的退出，整个屏幕都是板。从屏幕边上划进来也算在板上，不触发系统的返回。 */
@Composable
internal fun TouchpadFullscreen(visible: Boolean, sink: TouchpadSink, onExit: () -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visible = visible, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Category.WIRELESS.color.container)
                // 不漏到后面的页面上
                .pointerInput(Unit) {}
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircleIconButton(
                icon = ToolboxIcons.Close,
                onClick = onExit,
                contentDescription = stringResource(R.string.hid_exit_fullscreen),
                modifier = Modifier.align(Alignment.End),
            )
            Touchpad(sink, enabled = visible, modifier = Modifier.weight(1f).systemGestureExclusion())
        }
    }
}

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
