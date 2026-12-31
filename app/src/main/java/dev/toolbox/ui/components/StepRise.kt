package dev.toolbox.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 一步换到下一步时，新内容一块接一块从下面浮上来。配 `ToolboxMotion.stepSwap` 用：旧的先退干净，两边的字不重叠。
 * 整步只有一个动画在跑，每块自己算走到哪，只在绘制阶段读。
 */
@Stable
class StepRise internal constructor(internal val clock: Animatable<Float, *>)

/** 这一步刚出现时开始走。[count] 是一共几块。 */
@Composable
fun rememberStepRise(count: Int): StepRise {
    val motion = ToolboxTheme.motion
    val total = StepRiseTiming.total(count)
    val rise = remember { StepRise(Animatable(if (motion.reduced) total.toFloat() else 0f)) }
    LaunchedEffect(rise) { rise.clock.animateTo(total.toFloat(), motion.walkthrough(total)) }
    return rise
}

/** 第 [index] 块（从 0 数）。 */
fun Modifier.rises(rise: StepRise, index: Int): Modifier = graphicsLayer {
    val shown = ToolboxEasing.EaseOut.transform(StepRiseTiming.share(rise.clock.value, index))
    alpha = shown
    translationY = (1f - shown) * RiseDistance.toPx()
}

private val RiseDistance = 24.dp

/** 每一块什么时候开始、走到几成。纯函数，单元测试覆盖。 */
internal object StepRiseTiming {
    /** 等旧内容退干净。 */
    private const val WAIT = 80
    private const val STAGGER = 40
    private const val EACH = 280

    fun total(count: Int): Int = WAIT + STAGGER * (count - 1).coerceAtLeast(0) + EACH

    fun share(millis: Float, index: Int): Float = ((millis - WAIT - STAGGER * index) / EACH).coerceIn(0f, 1f)
}
