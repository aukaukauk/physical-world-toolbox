package dev.toolbox.ui.components

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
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
