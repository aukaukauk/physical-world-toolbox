package dev.toolbox.core.nav

import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import dev.toolbox.ui.theme.PageGoal
import dev.toolbox.ui.theme.PageLayer
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 分几帧搭起来的一页：别的页还在动的时候打开的用它。每一帧画完以后，趁下一帧还没到搭一点，正在动的那几页不会停住。
 * 组合、排版各占各的帧，全部搭好才放进来（[PageLayer.built]），在那之前这一页是空的，上面盖着展开的底色。
 * 没搭完就退出去的，剩下的不搭了。
 */
@Composable
internal fun StagedPage(layer: PageLayer, content: @Composable () -> Unit) {
    val view = LocalView.current
    val state = remember(layer) { SubcomposeLayoutState() }
    val size = remember(layer) { PageSize() }
    val current by rememberUpdatedState(content)
    val page: @Composable () -> Unit = remember(layer) { { current() } }
    LaunchedEffect(layer) {
        if (!layer.built) build(layer, state, size, view, page)
    }
    SubcomposeLayout(state, Modifier.fillMaxSize()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        size.constraints = loose
        val placeables = if (layer.built) subcompose(PageSlot, page).map { it.measure(loose) } else emptyList()
        layout(constraints.maxWidth, constraints.maxHeight) { placeables.forEach { it.place(0, 0) } }
    }
}

private object PageSlot

/** 这一页按多大排版。第一次测量时记下，不是状态。 */
private class PageSize {
    var constraints: Constraints? = null
}

private suspend fun build(layer: PageLayer, state: SubcomposeLayoutState, size: PageSize, view: View, page: @Composable () -> Unit) {
    val handler = Handler(Looper.getMainLooper())
    fun period(): Long = (1e9 / (view.display?.refreshRate ?: 60f)).toLong()

    // 先让空的一页量过大小
    handler.afterFrame()
    val composing = state.createPausedPrecomposition(PageSlot, page)
    var applied = false
    try {
        // 组合完不一定能马上放进来：等下一帧的时候读数变了，它会变回「没组合完」，要再补一小段。所以放之前总要当场看一眼
        var late = 0
        while (true) {
            val frame = handler.afterFrame()
            if (layer.goal == PageGoal.CLOSING) return
            val waited = composing.isComplete
            if (!waited) composing.resume { System.nanoTime() >= frame + period() - SPARE_NANOS }
            if (!composing.isComplete) continue
            // 刚组合完、这一帧又没剩多少时间，就留到下一帧。读数一直在变的页面只让一次
            if (waited || late++ > 0 || System.nanoTime() < frame + period() / 2) break
        }
        val ready = composing.apply()
        applied = true
        size.constraints?.let { constraints ->
            repeat(ready.placeablesCount) {
                handler.afterFrame()
                ready.premeasure(it, constraints)
            }
        }
        handler.afterFrame()
        layer.built = true
    } finally {
        if (!applied) composing.cancel()
    }
}

/** 等这一帧画完再接着，返回这一帧的时间。 */
private suspend fun Handler.afterFrame(): Long {
    val now = withFrameNanos { it }
    suspendCancellableCoroutine { waiting -> post { waiting.resume(Unit) } }
    return now
}

/** 下一帧到来前留出这么多，一小段停不下来的时候也不耽误它。 */
private const val SPARE_NANOS = 3_000_000L
