package dev.toolbox.ui.components

import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * 一次拖动是松手结束的，还是被系统取消的（来了别的手势、弹出了通知栏）。
 *
 * `draggable` 两种都调 `onDragStopped`，速度也都可能是 0，分不出来；但它在那之前先往 `interactionSource` 报一声
 * Stop 或 Cancel。把这个传给它，在 `onDragStopped` 里看 [cancelled]。
 */
internal class DragEnd : MutableInteractionSource {
    var cancelled = false
        private set

    override val interactions: Flow<Interaction> = emptyFlow()

    override suspend fun emit(interaction: Interaction) {
        tryEmit(interaction)
    }

    override fun tryEmit(interaction: Interaction): Boolean {
        cancelled = interaction is DragInteraction.Cancel
        return true
    }
}

/**
 * 手指最后往哪边走，松手时用来核对测出来的速度。
 *
 * 走得很快、突然停住就松手时，`VelocityTracker` 算出来的速度可能是反的：照它走，选中块会弹回前一格，骰子会往反方向飞。
 * 从走得最远的地方往回 4 dp 才算掉头，手指停住时的一点抖动不算。
 */
internal class DragHeading(density: Density) {
    private val step = with(density) { 4.dp.toPx() }
    private var direction = Offset.Zero

    /** 上次定下方向以后走了多少。 */
    private var ahead = Offset.Zero

    /** 从走得最远的地方往回走了多少。 */
    private var back = Offset.Zero

    /** 重新开始，[delta] 是确认在拖之前已经走出去的那一段。 */
    fun start(delta: Offset = Offset.Zero) {
        direction = delta
        ahead = Offset.Zero
        back = Offset.Zero
    }

    fun move(delta: Offset) {
        ahead += delta
        back += delta
        if (agrees(back)) back = Offset.Zero
        if (back.getDistance() >= step) start(back) else if (ahead.getDistance() >= step) start(ahead)
    }

    /** [velocity] 不是反着的。还没走出多远、看不出方向时也算。 */
    fun agrees(velocity: Offset): Boolean = velocity.x * direction.x + velocity.y * direction.y >= 0f
}

/**
 * 左右拖、松手还会滑一段的刻度用：测出来的速度和 [heading] 反着时停在松手的地方，不往回滑。
 * 每挪一下都要告诉 [heading]，停下来以后这里会把它清掉。
 */
@Composable
internal fun rememberFlingAlong(heading: DragHeading): FlingBehavior {
    val fling = ScrollableDefaults.flingBehavior()
    return remember(fling, heading) {
        object : FlingBehavior {
            override suspend fun ScrollScope.performFling(initialVelocity: Float): Float =
                try {
                    if (heading.agrees(Offset(initialVelocity, 0f))) with(fling) { performFling(initialVelocity) } else 0f
                } finally {
                    // 自己滑的那一段也报给了 heading，留着的话，下一次往另一边短短一甩会被当成反着的
                    heading.start()
                }
        }
    }
}
