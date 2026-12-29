package dev.toolbox.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.semantics.Role
import dev.toolbox.ui.theme.LocalToolboxMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 按下时缩到的比例，和原型 `.t:active { transform: scale(.94) }` 一致。 */
const val PressedScale = 0.94f

/**
 * 按下缩放反馈：按下时用硬弹簧立刻缩到 0.94（不回弹），松开后用软一点的弹簧带一点回弹地恢复
 * （[dev.toolbox.ui.theme.ToolboxSprings]）。弹簧接着当前的速度走：很快的点按缩到一半就松开，会从那里直接弹回去，
 * 不用等缩到底，也不会顿一下。
 * 「减少动态效果」打开时不做过渡，按住时直接显示缩小后的样子，松开立即恢复。
 *
 * ToolboxTheme 已把它设为默认的 LocalIndication，所以普通的 `Modifier.clickable { }` 也会有这个反馈。
 * 注意它只缩放 **写在它后面** 的修饰符和内容：`Modifier.pressable { }.background(...)` 会连背景一起缩，
 * 反过来写只缩里面的内容。
 */
object PressScaleIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressScaleNode(interactionSource)

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

/** 同 [PressScaleIndication]，但按下时 [still] 为 true 就不缩：能拖的选中块按住时是略微放大，上面的字不跟着缩。 */
private data class PressScaleUnless(private val still: () -> Boolean) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressScaleNode(interactionSource, still)
}

private class PressScaleNode(
    private val interactionSource: InteractionSource,
    private val still: () -> Boolean = { false },
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

    private val scale = Animatable(1f)
    private var job: Job? = null

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> if (!still()) animateTo(pressed = true)
                    is PressInteraction.Release, is PressInteraction.Cancel -> animateTo(pressed = false)
                }
            }
        }
    }

    private fun animateTo(pressed: Boolean) {
        job?.cancel()
        val motion = currentValueOf(LocalToolboxMotion)
        val target = if (pressed) PressedScale else 1f
        job = coroutineScope.launch {
            if (motion.reduced) {
                scale.snapTo(target)
            } else {
                // Animatable 换目标时保留当前速度
                scale.animateTo(target, if (pressed) motion.pressDown() else motion.pressRelease())
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val s = scale.value
        if (s == 1f) {
            drawContent()
        } else {
            scale(s) { this@draw.drawContent() }
        }
    }
}

/**
 * 可点击并带按下缩放反馈。放在修饰符链的前面（背景、裁剪之前），整块元素一起缩放。
 * 只负责交互，不保证尺寸；可点击区域不足 48 dp 时调用方自己加尺寸。
 *
 * [onLongClick] 不为 null 时可以长按，读屏把 [onLongClickLabel] 念成长按做什么。
 */
fun Modifier.pressable(
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClickLabel: String? = null,
    interactionSource: MutableInteractionSource? = null,
    onLongClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = if (onLongClick == null) {
    clickable(
        interactionSource = interactionSource,
        indication = PressScaleIndication,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onClick = onClick,
    )
} else {
    combinedClickable(
        interactionSource = interactionSource,
        indication = PressScaleIndication,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onLongClickLabel = onLongClickLabel,
        onLongClick = onLongClick,
        onClick = onClick,
    )
}

/**
 * 只加缩放反馈，不处理点击。用于点击由别处处理、但想让这块跟着按下缩放的情况，
 * 例如分段切换里选中的胶囊：点击区域是整格，缩放的只是胶囊。
 */
fun Modifier.pressScale(interactionSource: InteractionSource): Modifier =
    indication(interactionSource, PressScaleIndication)

/** 同上，按下时 [still] 为 true 就不缩。[still] 要记住，不要每次组合新建。 */
internal fun Modifier.pressScale(interactionSource: InteractionSource, still: () -> Boolean): Modifier =
    indication(interactionSource, PressScaleUnless(still))
