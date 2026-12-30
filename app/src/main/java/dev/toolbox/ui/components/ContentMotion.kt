package dev.toolbox.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import dev.toolbox.R
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * 页面里「一块内容换成另一块」「多出一块、少掉一块」的过渡，工具页共用。规格都来自 ToolboxMotion，
 * 「减少动态效果」时直接换、直接出现和消失。列表里的行见 ListMotion.kt。
 */

/**
 * 同一个位置换一种内容（权限提示、说明、读数区）：新的盖在旧的上面淡入，尺寸平滑过渡（[ToolboxMotion.swapOver]）。
 * 只在 [key] 变了时过渡，读数、计时文字的变化不触发；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 *
 * @param key 内容的种类。按「状态的种类」取，不要让每秒变一次的值进来。
 * @param label 给动画检查工具看的名字。
 */
@Composable
fun <S> PanelSwap(
    target: S,
    key: (S) -> Any?,
    modifier: Modifier = Modifier,
    label: String = "panel-swap",
    content: @Composable (S) -> Unit,
) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        modifier = modifier,
        transitionSpec = { motion.swapOver() },
        contentKey = key,
        label = label,
    ) { shown ->
        Box(Modifier.leavingHidden(this)) { content(shown) }
    }
}

/**
 * [above] 下面跟一块可有可无的内容（[value] 为 null 时没有）：出现、消失时连同上面的间距 [gap] 一起展开、收起，
 * 外层列的固定间距不会在动画开始或结束时跳一下。收起的过程中画的是最后一次的值。
 */
@Composable
fun <T : Any> FollowedBy(value: T?, gap: Dp, above: @Composable () -> Unit, below: @Composable (T) -> Unit) {
    val motion = ToolboxTheme.motion
    val shown = rememberLastNonNull(value)
    Column(Modifier.fillMaxWidth()) {
        above()
        AnimatedVisibility(visible = value != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            if (shown != null) {
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(gap))
                    below(shown)
                }
            }
        }
    }
}

/**
 * 插在上一块下面的一块（提示条、临时说明）：出现时展开高度并淡入，把下面的内容平滑地顶开，消失时反过来。
 * 和上一块放在同一个 Column 里，块间距 [gap] 也一起展开（放在外层的 spacedBy 里会在第一帧就跳出一个间距）。
 * 内容要自己记住收起过程中该画什么（值已经没了的话用 [rememberLastNonNull]），或者直接用 [FollowedBy]。
 */
@Composable
fun ExpandingBelow(visible: Boolean, gap: Dp = ToolboxDimens.SectionGap, content: @Composable () -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visible = visible, enter = motion.expandEnter(), exit = motion.collapseExit()) {
        Box(Modifier.padding(top = gap)) { content() }
    }
}

/** [rememberValueSwap] 的结果：现在该画的内容，和它的透明度（只在绘制阶段读）。 */
class ValueSwap<T>(val shown: T, val alpha: () -> Float)

/**
 * 一个读数「没有 ↔ 有」或者换成另一种内容时：旧的先淡出，新的再淡入。[key] 是内容的种类，同一种里数字怎么跳都直接换，不过渡。
 * 原来是 [waiting]（空白或「—」）时没有东西要淡出，新的立刻快速淡入（[ToolboxMotion.readingIn]），读数不会晚到。
 *
 * 只换内容和透明度，不加布局：读数的位置、大小由调用方占好。
 *
 * @param waiting [value] 是不是「还没有内容」。默认只认 null 和空字符串，几样东西包在一起时由调用方说。
 */
@Composable
fun <T> rememberValueSwap(key: Any?, value: T, waiting: Boolean = value == null || value == ""): ValueSwap<T> {
    var shownKey by remember { mutableStateOf(key) }
    val last = remember { LastShown(value, waiting) }
    if (shownKey == key) {
        last.value = value
        last.waiting = waiting
    }
    // 打开页面时所有读数已在目标透明度。第一次真的换内容时再创建动画和协程。
    val alpha = last.fade.forChange(shownKey != key) ?: return ValueSwap(last.value) { 1f }
    val motion = ToolboxTheme.motion
    LaunchedEffect(key) {
        val arriving = shownKey != key && last.waiting
        if (shownKey != key) {
            if (arriving) alpha.snapTo(0f) else alpha.animateTo(0f, motion.valueOut())
            shownKey = key
        }
        // 淡出到一半又换回来时，从现在的透明度接着淡入
        alpha.animateTo(1f, if (arriving) motion.readingIn() else motion.valueIn())
    }
    return ValueSwap(last.value) { alpha.value }
}

/** [rememberValueSwap] 现在画着的内容，和它是不是「还没有内容」。只在组合里写，不触发重组。 */
private class LastShown<T>(var value: T, var waiting: Boolean) {
    val fade = DeferredAnimation(1f)
}

/** 只推迟首次创建。一旦动过就沿用同一对象，淡出半途切回、到位后再次离开都从当时的值继续。 */
internal class DeferredAnimation(val initial: Float) : State<Float> {
    // 没有启动时只读初值，启动后调用方改读 Animatable 的状态。
    override val value: Float get() = initial
    private var animation: Animatable<Float, AnimationVector1D>? = null

    fun forChange(changed: Boolean, label: String? = null): Animatable<Float, AnimationVector1D>? {
        if (changed && animation == null) {
            animation = if (label == null) Animatable(initial) else Animatable(
                initial, Float.VectorConverter, visibilityThreshold = 0.01f, label = label,
            )
        }
        return animation
    }
}

/** 控件的比例、亮度：静止时直接返回初值，首次切换后保留同一条可中途掉头的动画。 */
@Composable
internal fun controlFloatState(targetValue: Float, animationSpec: FiniteAnimationSpec<Float>, label: String): State<Float> {
    val start = remember { DeferredAnimation(targetValue) }
    val moving = start.forChange(targetValue != start.initial, label) ?: return start
    val scope = rememberCoroutineScope()
    SideEffect {
        if (moving.targetValue != targetValue) scope.launch(start = CoroutineStart.UNDISPATCHED) {
            moving.animateTo(targetValue, animationSpec)
        }
    }
    return moving.asState()
}

/**
 * [waiting] 是不是已经持续了一会儿。刚打开页面时读数马上就来，先写「—」再换成数字只是闪一下；
 * 所以先空着，过了这么久还没有才写「—」。
 */
@Composable
fun rememberLongWait(waiting: Boolean): Boolean {
    // 离开等待分支时一起撤销延时、丢掉标志，下次等待重新计时。
    if (!waiting) return false
    var long by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(LONG_WAIT_MILLIS)
        long = true
    }
    return long
}

/**
 * 画出来的读数（指针、光点、气泡、曲线）的透明度：[present] 变成 true 时快速淡入（和数字一样快），变成 false 时淡出。
 * 淡出的时候调用方画最后一次的位置；位置本身每帧直接画最新的，不加过渡。只在绘制阶段读。
 */
@Composable
fun rememberPresence(present: Boolean): State<Float> {
    val target = if (present) 1f else 0f
    val start = remember { DeferredAnimation(target) }
    val alpha = start.forChange(target != start.initial) ?: return start
    val motion = ToolboxTheme.motion
    val scope = rememberCoroutineScope()
    SideEffect {
        if (target != alpha.targetValue) scope.launch(start = CoroutineStart.UNDISPATCHED) {
            alpha.animateTo(target, if (present) motion.readingIn() else motion.valueOut())
        }
    }
    return alpha.asState()
}

/**
 * 第一次有读数时，图形从停着的样子走到位，走了几成（0 到 1），各页同一个节奏。之后一直是 1，位置直接跟着读数。
 * 读数没了以后图形停在原处淡出，淡完才回到 0，等下一次。打开页面时就有读数的不走这一趟。只在绘制阶段读。
 */
@Composable
fun rememberArrival(present: Boolean): State<Float> {
    val target = if (present) 1f else 0f
    val start = remember { DeferredAnimation(target) }
    val arrival = start.forChange(target != start.initial) ?: return start
    val motion = ToolboxTheme.motion
    LaunchedEffect(present, motion) {
        if (present) {
            arrival.animateTo(1f, motion.arrive())
        } else {
            delay(ToolboxDurations.ContentFadeOut.toLong())
            arrival.snapTo(0f)
        }
    }
    return arrival.asState()
}

/**
 * 一个可能还没有的读数怎么写，所有读数控件共用（[HeroReading]、[ReadingCard]、[FadingNumber]）：没有时先画 [blank]，
 * 等久了才画 [value]（这时它是「—」）；有了立刻快速淡入，没了就淡出。[absent] 不变时 [value] 怎么跳都直接换。
 */
@Composable
fun <T> rememberReadingSwap(absent: Boolean, value: T, blank: T): ValueSwap<T> {
    val long = rememberLongWait(absent)
    val stage = if (!absent) ReadingStage.READING else if (long) ReadingStage.MISSING else ReadingStage.BLANK
    return rememberValueSwap(stage, if (stage == ReadingStage.BLANK) blank else value, waiting = absent)
}

private enum class ReadingStage { BLANK, MISSING, READING }

/** [value] 是不是「没有读数」的「—」。 */
@Composable
@ReadOnlyComposable
internal fun isMissingReading(value: String): Boolean = value == stringResource(R.string.value_missing)

/** 自己排版的数字：和 [NumericText] 一样，[value] 是「—」时先空着，来了读数淡入（[rememberReadingSwap]）。 */
@Composable
fun FadingNumber(
    value: () -> String?,
    modifier: Modifier = Modifier,
    style: TextStyle = ToolboxTheme.typography.readingCard,
    color: Color = Color.Unspecified,
    textAlign: TextAlign = TextAlign.Unspecified,
) {
    val missing = stringResource(R.string.value_missing)
    val reading = rememberLiveReading(missing, DigitPace.CALM, source = value)
    val absent = reading.absent
    val swap = rememberReadingSwap(absent, if (absent) ({ missing }) else reading.text, ShownReading.Blank.text)
    NumericText(swap.shown, modifier.graphicsLayer { alpha = swap.alpha() }, style, color, textAlign)
}

/** 同上，[value] 是固定的，或者一秒最多变几次。 */
@Composable
fun FadingNumber(
    value: String,
    modifier: Modifier = Modifier,
    style: TextStyle = ToolboxTheme.typography.readingCard,
    color: Color = Color.Unspecified,
    textAlign: TextAlign = TextAlign.Unspecified,
) = FadingNumber({ value }, modifier, style, color, textAlign)

/**
 * 跟着读数走的一句短话（「≈ 室内」、音名、状态）：换了一句时旧的淡出、新的淡入；[text] 为 null 时空着，位置照占。
 * 每秒变好几次的文字不用它，直接换。
 */
@Composable
fun FadingText(
    text: String?,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = ToolboxTheme.colors.ink,
    textAlign: TextAlign = TextAlign.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
) {
    val swap = rememberValueSwap(text, text.orEmpty())
    Text(
        text = swap.shown,
        style = style,
        color = color,
        textAlign = textAlign,
        maxLines = maxLines,
        modifier = modifier.graphicsLayer { alpha = swap.alpha() },
    )
}

private const val LONG_WAIT_MILLIS = 1_500L
