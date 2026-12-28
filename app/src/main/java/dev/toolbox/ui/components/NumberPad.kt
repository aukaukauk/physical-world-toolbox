package dev.toolbox.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 自带的数字键盘：「1」到「9」三行，最后一行是小数点、「0」、删除。改数字时放在页面底部，代替系统键盘，
 * 每台手机上样子和行为都一样。配 [NumberEntry] 用：按键只管报上来，字符怎么增减在 [NumberEntry] 里。
 *
 * 按键是白底圆角块，高至少 52 dp；普通点击不振。
 *
 * @param onDot 为 null 时不给小数点（整数）。
 * @param onSign 不为 null 时多一个正负号键（正负都可能的量）。两个都没有时「0」左边那一格空着，两个都有时最后一行是四个键。
 */
@Composable
fun NumberPad(
    onDigit: (Int) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onDot: (() -> Unit)? = null,
    onSign: (() -> Unit)? = null,
) {
    val ink = ToolboxTheme.colors.ink
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(KeyGap)) {
        for (first in 1..7 step 3) {
            Row(horizontalArrangement = Arrangement.spacedBy(KeyGap)) {
                for (d in first..first + 2) DigitKey(d, onDigit)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(KeyGap)) {
            if (onSign != null) {
                PadKey(onClick = onSign, description = stringResource(R.string.ui_pad_sign)) {
                    Text("\u00B1", style = ToolboxTheme.typography.readingCard, color = ink)
                }
            }
            if (onDot != null) {
                PadKey(onClick = onDot, description = stringResource(R.string.ui_pad_dot)) {
                    Text(".", style = ToolboxTheme.typography.readingCard, color = ink)
                }
            }
            if (onSign == null && onDot == null) Spacer(Modifier.weight(1f))
            DigitKey(0, onDigit)
            PadKey(onClick = onBack, description = stringResource(R.string.ui_pad_delete)) { BackspaceIcon(ink) }
        }
    }
}

@Composable
private fun RowScope.DigitKey(digit: Int, onDigit: (Int) -> Unit) {
    PadKey(onClick = { onDigit(digit) }, description = null) {
        Text(digit.toString(), style = ToolboxTheme.typography.readingCard, color = ToolboxTheme.colors.ink)
    }
}

@Composable
private fun RowScope.PadKey(onClick: () -> Unit, description: String?, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .weight(1f)
            .heightIn(min = KeyHeight)
            .pressable(onClick = onClick)
            .clip(ToolboxTheme.shapes.row)
            .background(ToolboxTheme.colors.card)
            .then(if (description != null) Modifier.clearAndSetSemantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** 删除键的图标：朝左的箭头形外框，里面一个叉。 */
@Composable
internal fun BackspaceIcon(color: Color) {
    Canvas(Modifier.size(26.dp, 20.dp)) {
        val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val inset = stroke.width / 2
        val notch = size.width * 0.3f
        val outline = Path().apply {
            moveTo(inset, size.height / 2)
            lineTo(notch, inset)
            lineTo(size.width - inset, inset)
            lineTo(size.width - inset, size.height - inset)
            lineTo(notch, size.height - inset)
            close()
        }
        drawPath(outline, color, style = stroke)
        val cx = (notch + size.width) / 2
        val cy = size.height / 2
        val arm = size.height * 0.2f
        drawLine(color, Offset(cx - arm, cy - arm), Offset(cx + arm, cy + arm), stroke.width, StrokeCap.Round)
        drawLine(color, Offset(cx - arm, cy + arm), Offset(cx + arm, cy - arm), stroke.width, StrokeCap.Round)
    }
}

/**
 * 一个页面上「正在改哪个数字、输到哪了」。页面上可以改的数字各有一个 [key]（一般是个枚举值），同一时刻只改一个。
 *
 * 用法：页面 `val pad = rememberNumberPadState()`；数字那里 `entry = pad.entryFor(key)`，点一下时
 * `pad.open(key, NumberEntry.of(…)) { entry -> … 把 entry.value 夹到范围里交给 ViewModel … }`；
 * 底部 `NumberPadBar(pad, primary = PadPrimary(…), secondary = PadSecondary(…))`。预览里直接 `NumberPadState(key, entry)` 造一个正在输入的状态。
 */
@Stable
class NumberPadState(key: Any? = null, entry: NumberEntry? = null) {
    /** 正在改的那个数字。 */
    var key: Any? by mutableStateOf(key)
        private set

    /** 已经输入的字符；为 null 是没在改。 */
    var entry: NumberEntry? by mutableStateOf(entry)
        private set

    private var onDone: (NumberEntry) -> Unit = {}

    val isOpen: Boolean get() = entry != null

    /** [key] 这个数字正在输入的字符；没在改它时是 null。 */
    fun entryFor(key: Any): NumberEntry? = entry.takeIf { this.key == key }

    /** 开始改 [key]。[onDone] 在按「完成」、并且确实输入过东西时调用一次。 */
    fun open(key: Any, entry: NumberEntry, onDone: (NumberEntry) -> Unit) {
        this.key = key
        this.entry = entry
        this.onDone = onDone
    }

    /** 键盘按了一下：[change] 把现在的字符变成按完以后的。 */
    fun type(change: (NumberEntry) -> NumberEntry) {
        entry = entry?.let(change)
    }

    /** 按了「完成」。原来的值一下没动（[NumberEntry.fresh]）就只是收起，不把旧值再写一遍。 */
    fun finish() {
        val typed = entry
        // 收起会清掉回调，先拿出来
        val done = onDone
        close()
        if (typed != null && !typed.fresh) done(typed)
    }

    /** 放弃这次输入。 */
    fun close() {
        entry = null
        onDone = {}
    }
}

@Composable
fun rememberNumberPadState(): NumberPadState = remember { NumberPadState() }

/**
 * 页面底部的主操作，交给 [NumberPadBar] 画成 [PrimaryActionButton]：参数和它的同名参数一个意思。
 * 两个颜色不给时用 [PrimaryActionButton] 的默认色。
 */
@Immutable
class PadPrimary(
    val text: String,
    val onClick: () -> Unit,
    val active: Boolean = false,
    val activeContainerColor: Color = Color.Unspecified,
    val activeContentColor: Color = Color.Unspecified,
    val enabled: Boolean = true,
    val textKey: Any? = active,
)

/** 页面底部的次要操作，交给 [NumberPadBar] 画成 [SecondaryActionButton]。 */
@Immutable
class PadSecondary(val text: String, val onClick: () -> Unit, val enabled: Boolean = true)

/**
 * 接着 [NumberPadState] 的底部操作区，放在 [ToolScaffold] 的 `bottomBar` 里：没在改数字时是页面自己的
 * [primary]、[secondary]；改数字时键盘展开，主按钮变成「完成」，次要按钮变成「取消」，返回键也是取消。
 *
 * 两种状态用的是同一个 [ToolActionRow]、同一个按钮：主按钮原地换文字和颜色，次要按钮滑进来或者原地换文字，
 * 和页面上别的状态变化一个样。不要在外面再包一层淡入淡出：那样两排按钮会叠着换，过渡的裁切还会把按钮四周的阴影切成方的。
 *
 * 正在改的时候页面原来的主操作（播放、停止）点不到，要先按「完成」或「取消」。
 */
@Composable
fun NumberPadBar(state: NumberPadState, primary: PadPrimary, modifier: Modifier = Modifier, secondary: PadSecondary? = null) {
    val colors = ToolboxTheme.colors
    val entry = state.entry
    val open = state.isOpen
    BackHandler(enabled = open, onBack = state::close)
    NumberPadBar(
        open = open,
        onDigit = { d -> state.type { it.digit(d) } },
        onBack = { state.type { it.back() } },
        modifier = modifier,
        // 键盘收起的过程中 entry 已经是 null：按上一次的样子画，键不会在收起时少一个
        onDot = if (rememberLast(entry) { it.maxDecimals > 0 }) ({ state.type { it.dot() } }) else null,
        onSign = if (rememberLast(entry) { it.signed }) ({ state.type { it.toggleSign() } }) else null,
    ) {
        val secondaryText = if (open) stringResource(R.string.ui_pad_cancel) else secondary?.text
        ToolActionRow(
            primary = {
                PrimaryActionButton(
                    text = if (open) stringResource(R.string.ui_pad_done) else primary.text,
                    onClick = if (open) state::finish else primary.onClick,
                    modifier = Modifier.fillMaxWidth(),
                    active = !open && primary.active,
                    activeContainerColor = primary.activeContainerColor.takeOrElse { colors.alert },
                    activeContentColor = primary.activeContentColor.takeOrElse { colors.onAlert },
                    enabled = open || primary.enabled,
                    textKey = if (open) DoneKey else primary.textKey,
                )
            },
            secondary = if (secondaryText == null) {
                null
            } else {
                {
                    SecondaryActionButton(
                        text = secondaryText,
                        onClick = if (open) state::close else secondary?.onClick ?: {},
                        enabled = open || secondary?.enabled != false,
                    )
                }
            },
        )
    }
}

/** 主按钮是「完成」时的文字种类（[PrimaryActionButton] 的 textKey），和页面自己的种类都不一样。 */
private object DoneKey

/** [entry] 不为 null 时取 [pick] 的结果并记住；为 null 时返回上一次记住的（没有过就是 false）。 */
@Composable
private fun rememberLast(entry: NumberEntry?, pick: (NumberEntry) -> Boolean): Boolean {
    // 只在组合里读写的普通格子，不是状态：写它不引起重组
    val last = remember { BooleanArray(1) }
    if (entry != null) last[0] = pick(entry)
    return last[0]
}

/**
 * 带数字键盘的底部操作区，放在 [ToolScaffold] 的 `bottomBar` 里：[open] 时键盘从操作行上方展开，
 * 收起时只剩 [actions]（通常是 [ToolActionRow]）。[actions] 始终是同一个调用点，按钮的变形和滑入过渡照常。
 *
 * 键盘展开时后面垫一块页面底色，上沿是一条齐的边，不淡出：底部操作区是浮在内容上的，不垫的话滚过去的内容会从键与键之间露出来。
 * 键盘那一块不往下传点击，点到键缝里不会碰到后面的控件。
 */
@Composable
fun NumberPadBar(
    open: Boolean,
    onDigit: (Int) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onDot: (() -> Unit)? = null,
    onSign: (() -> Unit)? = null,
    actions: @Composable () -> Unit,
) {
    val motion = ToolboxTheme.motion
    val background = ToolboxTheme.colors.background
    // 底色的深浅在绘制阶段读
    val backdrop = animateFloatAsState(if (open) 1f else 0f, motion.stateChange(), label = "pad-backdrop")
    Column(
        modifier.drawBehind {
            val alpha = backdrop.value
            if (alpha == 0f) return@drawBehind
            val side = ToolboxDimens.ScreenPadding.toPx()
            val top = -BackdropLead.toPx()
            // 往下一直垫到屏幕底边（手势条后面）
            drawRect(
                color = background,
                topLeft = Offset(-side, top),
                size = Size(size.width + 2 * side, size.height - top + BackdropTail.toPx()),
                alpha = alpha,
            )
        },
    ) {
        AnimatedVisibility(visible = open, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            NumberPad(
                onDigit = onDigit,
                onBack = onBack,
                onDot = onDot,
                onSign = onSign,
                modifier = Modifier
                    .padding(bottom = PadGap)
                    .pointerInput(Unit) { detectTapGestures { } },
            )
        }
        actions()
    }
}

private val KeyHeight = 52.dp
private val KeyGap = 8.dp

/** 键盘和下面操作行之间的间距。 */
private val PadGap = 12.dp

/** 底色从键盘上方多远开始。 */
private val BackdropLead = 12.dp

/** 底色往操作行下面多垫多少，盖过屏幕底边。 */
private val BackdropTail = 160.dp

@Preview(name = "数字键盘", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun NumberPadPreview() {
    ToolboxTheme(reducedMotion = true) {
        var entry by remember { mutableStateOf(NumberEntry("440.0", maxDecimals = 1)) }
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NumberPad(onDigit = { entry = entry.digit(it) }, onBack = { entry = entry.back() }, onDot = { entry = entry.dot() })
            NumberPad(onDigit = {}, onBack = {})
            NumberPad(onDigit = {}, onBack = {}, onDot = {}, onSign = {})
        }
    }
}
