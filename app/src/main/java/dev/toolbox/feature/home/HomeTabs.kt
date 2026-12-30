package dev.toolbox.feature.home

import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.LocalCardsShown
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay

/**
 * 首页一个页签搭到哪了。搭好以后一直留着，切换时只淡出淡入：整页重新搭要好几帧的时间，来回切时会顿。
 */
internal class TabSlot {
    /** 搭了没有。 */
    var built by mutableStateOf(false)

    /** 还没露面时先按多高排版，像素。列表只搭这个高度里放得下的行，一帧加高一点，就是一帧搭一行。 */
    var room by mutableIntStateOf(0)

    /** 整页多高。测量时记下，不是状态。 */
    var full = 0

    fun finish() {
        built = true
        room = Int.MAX_VALUE
    }
}

/**
 * 一个页签的内容：[tabs] 指着它时淡入，离开后淡出（`contentSwap` 的节奏），淡完就不放置，不画、点不到、读屏也念不到，但还留着。
 */
@Composable
internal fun KeptTab(tabs: Transition<HomeTab>, tab: HomeTab, slot: TabSlot, content: @Composable () -> Unit) {
    val current = tabs.targetState == tab
    if (current) SideEffect { slot.finish() }
    if (!current && !slot.built) return
    val motion = ToolboxTheme.motion
    val alpha = tabs.animateFloat(
        transitionSpec = { if (targetState == tab) motion.contentIn() else motion.valueOut() },
        label = "home-tab-alpha",
    ) { if (it == tab) 1f else 0f }
    val shown = remember(tabs, tab, alpha) { derivedStateOf { tabs.targetState == tab || alpha.value > 0f } }
    Box(
        Modifier
            .layout { measurable, constraints ->
                slot.full = constraints.maxHeight
                val height = if (shown.value) constraints.maxHeight else slot.room.coerceAtMost(constraints.maxHeight)
                val page = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    // 淡入的在上面，点到的是它
                    if (shown.value) page.place(0, 0, zIndex = if (tabs.targetState == tab) 1f else 0f)
                }
            }
            .graphicsLayer { this.alpha = alpha.value }
            .then(if (current) Modifier else Modifier.clearAndSetSemantics { }),
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalCardsShown provides { shown.value }, content = content)
    }
}

/**
 * 首页闲下来时把别的页签先搭好。[idle] 是首页露着、没有页面在动；[busy] 是手指正在滚动、正在切换，这时让一让。
 *
 * @param onPrepare 要搭这一页了：它的数据这时再准备。
 */
@Composable
internal fun PrepareTabs(slots: List<TabSlot>, idle: () -> Boolean, busy: () -> Boolean, onPrepare: (HomeTab) -> Unit) {
    if (!idle()) return
    val density = LocalDensity.current
    LaunchedEffect(slots, density) {
        val first = with(density) { FirstRoom.roundToPx() }
        val step = with(density) { RoomStep.roundToPx() }
        for (tab in HomeTab.entries) {
            val slot = slots[tab.ordinal]
            if (slot.room == Int.MAX_VALUE) continue
            delay(IDLE_MILLIS)
            while (busy()) delay(IDLE_MILLIS)
            onPrepare(tab)
            delay(PREPARE_MILLIS)
            slot.room = maxOf(slot.room, first)
            slot.built = true
            do {
                withFrameNanos { }
                if (busy()) delay(IDLE_MILLIS) else if (slot.room < Int.MAX_VALUE - step) slot.room += step
            } while (slot.room < slot.full || slot.full == 0)
            slot.finish()
        }
    }
}

/**
 * 一个页签看到的读数：露着时跟着 [live] 走，藏着时停在最后的样子，不跟着别的页签的读数重组。
 * 刚切回来、传感器还没重新来数时也先留着旧的，不会空一下。
 *
 * @param has 这一份读数里有没有这个页签要的。
 */
internal class TabReadings<T>(empty: T, private val active: () -> Boolean, private val has: (T) -> Boolean, private val live: () -> T) : () -> T {
    private var last = empty

    override fun invoke(): T {
        if (active()) live().let { if (has(it)) last = it }
        return last
    }
}

/** 先按这么高排一次，之后一帧加一点。一行大约 78 dp，一帧最多搭一行。 */
private val FirstRoom = 160.dp
private val RoomStep = 40.dp

private const val IDLE_MILLIS = 600L
private const val PREPARE_MILLIS = 50L
