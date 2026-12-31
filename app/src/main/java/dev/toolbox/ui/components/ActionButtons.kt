package dev.toolbox.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.theme.SmoothCornerShape
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlin.math.roundToInt

/**
 * 按钮是不是浮在滚动内容上方（[ToolScaffold] 的底部操作行里为 true）。为 true 时主 / 次按钮四周带一圈很淡的阴影
 * （[floatingHalo]，ink 色，不往任何方向偏），内容从按钮后面滚过、按钮压在白卡片上时也看得出是浮着的。
 * 这是设计系统「不用阴影」的唯一例外；放在页面内容里的按钮（权限提示、重试）不受影响。
 */
internal val LocalFloatingActions = staticCompositionLocalOf { false }

/**
 * 主操作按钮：深底白字的胶囊，高 60 dp，放在工具页底部（录制、锁定读数、压暗屏幕测量）。
 *
 * [active] 为 true 表示「进行中」（录制中、已锁定）：圆角从 30 变形到 20（带回弹），底色换成
 * [activeContainerColor]。录制用默认的警示红；锁定类用所属分类色，文字配 ink，例如：
 * `activeContainerColor = category.container, activeContentColor = ToolboxTheme.colors.ink`。
 *
 * 文字换了「种类」（[textKey] 变了，默认就是 [active]：「录制」↔「停止」、「锁定读数」↔「已锁定」）时旧文字淡出、新文字淡入，
 * 宽度一起过渡；种类没变时文字原地更新，不做过渡（「停止 01:23」每秒变一次的计时不会一直闪）。
 *
 * 大字体下一行放不下时折行，不截断也不缩小字号（各页按钮字号一致）；各行长度平均（[headingLineBreak]），
 * 不会只剩一个字落到第二行。平均分行不保证断在词和词之间：要断在「·」后面，字符串里用 U+2060 把词连起来、圆点前用 U+00A0。
 *
 * 放在 [ToolScaffold] 的底部操作行里时浮在内容上方，四周带一圈淡阴影（[LocalFloatingActions]、[floatingHalo]）。
 *
 * @param recordDot 文字前加录制圆点；进行中时圆点变成圆角方块（停止），和圆角用同一个弹簧。
 * @param textKey 文字的种类。变了才做文字过渡；同一种类里文字怎么变都原地更新。
 *   文字也要立刻换时，[textKey] 传一个开关时不变的值。
 * @param quiet 平时画成次要按钮的样子（白底深字）。只给「有时是次要操作、有时和旁边那个分不出主次」的按钮用，两种样子之间有过渡。
 */
@Composable
fun PrimaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    activeContainerColor: Color = ToolboxTheme.colors.alert,
    activeContentColor: Color = ToolboxTheme.colors.onAlert,
    recordDot: Boolean = false,
    enabled: Boolean = true,
    textKey: Any? = active,
    quiet: Boolean = false,
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val colorSpec: FiniteAnimationSpec<Color> = motion.controlColor()
    // 底色、圆角、圆点形状、阴影的轮廓都在绘制阶段读（[filled]、[floatingHalo]）：变形的那几百毫秒里只重画，不重组按钮
    val container = animateColorAsState(
        targetValue = when {
            !enabled -> colors.track
            active -> activeContainerColor
            quiet -> colors.card
            else -> colors.inkFill
        },
        animationSpec = colorSpec,
        label = "primary-bg",
    )
    val content by animateColorAsState(
        targetValue = when {
            !enabled -> colors.inkSecondary
            active -> activeContentColor
            quiet -> colors.ink
            else -> colors.onInk
        },
        animationSpec = colorSpec,
        label = "primary-fg",
    )
    // 圆角 30 → 20：「进行中」的形状反馈
    val radius = animateDpAsState(if (active) 20.dp else 30.dp, motion.control(), label = "primary-radius")
    val dotRadius = animateDpAsState(if (active) 3.dp else 7.dp, motion.control(), label = "primary-dot")
    Row(
        modifier = modifier
            .heightIn(min = ToolboxDimens.ActionButtonHeight)
            .pressable(enabled = enabled, onClick = onClick)
            // 阴影跟着变形中的圆角走，取整到 dp：变形途中不会每一帧都是一个新形状，见 [floatingHalo]；阴影很淡，看不出台阶
            .floatingHalo(colors.ink, LocalFloatingActions.current) { SmoothCornerShape(radius.value.value.roundToInt().coerceAtLeast(0).dp) }
            .filled({ SmoothCornerShape(radius.value.coerceAtLeast(0.dp)) }) { container.value }
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (recordDot) {
            Box(
                Modifier
                    .size(14.dp)
                    .filled({ SmoothCornerShape(dotRadius.value.coerceAtLeast(0.dp)) }) { content },
            )
            Spacer(Modifier.width(10.dp))
        }
        val spoken = AnnotatedString(text)
        AnimatedContent(
            targetState = ButtonLabel(textKey, text, quiet),
            transitionSpec = { motion.contentSwap() },
            contentKey = { it.key },
            label = "primary-text",
            // 过渡时新旧文字都在：读屏只念现在的文字
            modifier = Modifier.clearAndSetSemantics { this.text = spoken },
        ) { label ->
            Text(
                text = label.text,
                style = (if (label.quiet) ToolboxTheme.typography.secondaryButton else ToolboxTheme.typography.primaryButton).headingLineBreak(),
                color = content,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 主按钮上的文字、是不是次要样子和它的种类（[PrimaryActionButton] 的 textKey）。 */
@Immutable
private data class ButtonLabel(val key: Any?, val text: String, val quiet: Boolean)

/**
 * 主按钮位置上的「锁定」：点了读数停住，按钮换成分类色，写「已锁定 · 点击继续」，再点继续。各工具页共用一种写法。
 * 锁定在次要按钮的位置时用 [SecondaryHoldButton]。
 */
@Composable
fun HoldButton(held: Boolean, onToggle: () -> Unit, containerColor: Color, enabled: Boolean = true) = PrimaryActionButton(
    text = stringResource(if (held) R.string.ui_held else R.string.ui_hold),
    onClick = onToggle,
    modifier = Modifier.fillMaxWidth(),
    active = held,
    activeContainerColor = containerColor,
    activeContentColor = ToolboxTheme.colors.ink,
    enabled = enabled,
)

/** 次要按钮位置上的「锁定」，锁住后写「继续」。 */
@Composable
fun SecondaryHoldButton(held: Boolean, onToggle: () -> Unit, enabled: Boolean = true) =
    SecondaryActionButton(stringResource(if (held) R.string.ui_hold_release else R.string.ui_hold), onToggle, enabled = enabled)

/**
 * 次要操作按钮：白底深字的胶囊，高 60 dp（原始数据、置零、卫星天空图）。
 * 不可用时变成浅灰底、次要文字色（例如天空图在本机不提供原始观测量时的「原始观测量」）。
 * 放在 [ToolScaffold] 的底部操作行里时和主按钮一样四周带一圈淡阴影，白按钮压在白卡片上也分得出来。
 * 可用、不可用之间底色和文字色用 [dev.toolbox.ui.theme.ToolboxMotion.controlColor] 过渡，和主按钮一样。
 * 换文字（「锁定」↔「继续」）时旧的淡出、新的淡入，读屏只念现在的文字。
 * 大字体下的折行规则也和主按钮一样：不截断、不缩小，各行长度平均。
 */
@Composable
fun SecondaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    // 底色在绘制阶段读
    val container = animateColorAsState(if (enabled) colors.card else colors.track, motion.controlColor(), label = "secondary-bg")
    val content by animateColorAsState(if (enabled) colors.ink else colors.inkSecondary, motion.controlColor(), label = "secondary-fg")
    // 只有数字变了（导出的百分比、日期）直接换，不过渡
    val label = rememberValueSwap(text.filterNot(Char::isDigit), text)
    val spoken = AnnotatedString(text)
    Box(
        modifier = modifier
            .heightIn(min = ToolboxDimens.ActionButtonHeight)
            .pressable(enabled = enabled, onClick = onClick)
            .floatingHalo(ToolboxTheme.shapes.pill, colors.ink, LocalFloatingActions.current)
            .filled(ToolboxTheme.shapes.pill) { container.value }
            .padding(horizontal = 20.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label.shown,
            style = ToolboxTheme.typography.secondaryButton.headingLineBreak(),
            color = content,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .graphicsLayer { alpha = label.alpha() }
                .clearAndSetSemantics { this.text = spoken },
        )
    }
}

/**
 * 工具页底部的操作行：左边主操作撑满剩余宽度，右边次要操作按内容宽度，间距 10。
 * [columns] 不为 null 时整行平分成这么多列，次要操作占最右边一列（几个选项分不出主次；主操作那边可以再放一个本组件）。次要操作最多占整行的 [secondaryMaxFraction]；大字体下文字换行，两个按钮一起长高、保持等高。
 *
 * 次要操作的文字变长变短、次要操作出现或消失时，它占的宽度用弹簧过渡（[SmoothPx]）：主按钮平滑地变窄变宽，
 * 次要按钮按新的宽度排好、从右边滑到位（出现时从右边滑进来），过渡中文字不跟着宽度一帧帧重新折行。
 * 宽度和高度仍按固有尺寸算；过渡只在测量阶段读，不重组。
 */
@Composable
fun ToolActionRow(
    primary: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    secondary: (@Composable () -> Unit)? = null,
    spacing: Dp = ToolboxDimens.GridGap,
    secondaryMaxFraction: Float = 0.45f,
    columns: Int? = null,
) {
    val taken = rememberSmoothPx()
    Layout(
        contents = listOf(primary, secondary ?: {}),
        modifier = modifier,
    ) { (primaryMeasurables, secondaryMeasurables), constraints ->
        val width = constraints.maxWidth
        val p = primaryMeasurables.firstOrNull()
        val s = secondaryMeasurables.firstOrNull()
        val gap = if (s != null) spacing.roundToPx() else 0
        val sWidth = when {
            s == null -> 0
            columns != null -> (width - gap * (columns - 1)) / columns
            else -> minOf(s.maxIntrinsicWidth(Constraints.Infinity), (width * secondaryMaxFraction).toInt())
        }
        // 次要操作连同间距占掉的宽度，过渡中是插值；不过渡时就是 sWidth + gap，和以前一样
        val pWidth = (width - taken.follow(sWidth + gap).coerceIn(0, width)).coerceAtLeast(0)
        val height = maxOf(
            p?.maxIntrinsicHeight(pWidth) ?: 0,
            s?.maxIntrinsicHeight(sWidth) ?: 0,
            constraints.minHeight,
        )
        val pp = p?.measure(Constraints.fixed(pWidth, height))
        val sp = s?.measure(Constraints.fixed(sWidth, height))
        layout(width, height) {
            pp?.placeRelative(0, 0)
            sp?.placeRelative(pWidth + gap, 0)
        }
    }
}

@Preview(name = "操作按钮", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ActionButtonsPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            var rec by remember { mutableStateOf(false) }
            ToolActionRow(
                primary = { PrimaryActionButton(if (rec) "停止 00:12" else "录制", { rec = !rec }, active = rec, recordDot = true) },
                secondary = { SecondaryActionButton("原始数据", {}) },
            )
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        "已锁定 · 点击继续", {}, active = true,
                        activeContainerColor = ToolboxTheme.categories.motion.container,
                        activeContentColor = ToolboxTheme.colors.ink,
                    )
                },
                secondary = { SecondaryActionButton("置零", {}) },
            )
            ToolActionRow(
                primary = { PrimaryActionButton("记录 RINEX", {}) },
                secondary = { SecondaryActionButton("原始观测量", {}, enabled = false) },
            )
            // 工具页底部浮在内容上方时：四周带一圈淡阴影
            CompositionLocalProvider(LocalFloatingActions provides true) {
                ToolActionRow(
                    primary = { PrimaryActionButton("录制", {}, recordDot = true) },
                    secondary = { SecondaryActionButton("导出 CSV", {}) },
                )
            }
        }
    }
}
