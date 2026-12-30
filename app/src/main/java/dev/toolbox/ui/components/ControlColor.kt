package dev.toolbox.ui.components

import androidx.compose.animation.VectorConverter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 大多数按键、标签和提示一直是初始色，首次真正变色才分配动画对象。
 * 不传规格时使用控件变色的时长，面板状态反馈等仍传入各自的原始规格。
 * 起点沿用首次显示的颜色；以后由同一个 Animatable 处理连按、反向和主题切换。
 */
@Composable
internal fun controlColorState(
    targetValue: Color,
    animationSpec: FiniteAnimationSpec<Color>? = null,
    label: String,
): State<Color> {
    val initial = remember { InitialShade(targetValue) }
    if (initial.current == null && targetValue == initial.value) return initial
    // 转换器绑定目标色域。色域切换时从当前画面接着变，不再沿用上一种转换器。
    val moving = remember(targetValue.colorSpace, label) {
        Animatable(initial.current?.value ?: initial.value, Color.VectorConverter(targetValue.colorSpace), label = label)
    }
    val scope = rememberCoroutineScope()
    val spec = animationSpec ?: ToolboxTheme.motion.controlColor<Color>()
    SideEffect {
        // 在提交新目标的这一帧就接手。排到下一次调度时，刚好在结束边界的反向会迟一帧。
        if (initial.current !== moving.asState() || moving.targetValue != targetValue) {
            initial.job?.cancel()
            initial.current = moving.asState()
            if (moving.targetValue != targetValue) {
                initial.job = scope.launch(start = CoroutineStart.UNDISPATCHED) { moving.animateTo(targetValue, spec) }
            }
        }
    }
    return moving.asState()
}

private class InitialShade(override val value: Color) : State<Color> {
    var current: State<Color>? = null
    var job: Job? = null
}
