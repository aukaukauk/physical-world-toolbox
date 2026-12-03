package dev.toolbox.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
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
import dev.toolbox.ui.theme.LocalReducedMotion
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 按下时缩到的比例，和原型 `.t:active { transform: scale(.94) }` 一致。 */
const val PressedScale = 0.94f

/** 一次很快的点按，缩放至少保持这么久才回弹，否则几乎看不见。 */
private const val MinPressMillis = 90L

/**
 * 按下缩放反馈：按下时缩到 0.94，松开后带回弹地恢复，都用控件动效（280 ms，回弹缓动）。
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

private class PressScaleNode(
    private val interactionSource: InteractionSource,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

    private val scale = Animatable(1f)
    private var job: Job? = null
    private var pressedAt = 0L

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        pressedAt = SystemClock.uptimeMillis()
                        animateTo(PressedScale, waitMillis = 0L)
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        val held = SystemClock.uptimeMillis() - pressedAt
                        animateTo(1f, waitMillis = (MinPressMillis - held).coerceAtLeast(0L))
                    }
                }
            }
        }
    }

    private fun animateTo(target: Float, waitMillis: Long) {
        job?.cancel()
        val reduced = currentValueOf(LocalReducedMotion)
        job = coroutineScope.launch {
            if (reduced) {
                scale.snapTo(target)
                return@launch
            }
            if (waitMillis > 0) delay(waitMillis)
            scale.animateTo(target, tween(ToolboxDurations.Press, easing = ToolboxEasing.Overshoot))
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
 */
fun Modifier.pressable(
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClickLabel: String? = null,
    interactionSource: MutableInteractionSource? = null,
    onClick: () -> Unit,
): Modifier = clickable(
    interactionSource = interactionSource,
    indication = PressScaleIndication,
    enabled = enabled,
    onClickLabel = onClickLabel,
    role = role,
    onClick = onClick,
)

/**
 * 只加缩放反馈，不处理点击。用于点击由别处处理、但想让这块跟着按下缩放的情况，
 * 例如分段切换里选中的胶囊：点击区域是整格，缩放的只是胶囊。
 */
fun Modifier.pressScale(interactionSource: InteractionSource): Modifier =
    indication(interactionSource, PressScaleIndication)
