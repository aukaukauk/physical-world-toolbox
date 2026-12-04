package dev.toolbox.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 按钮是不是浮在滚动内容上方（[ToolScaffold] 的底部操作行里为 true）。为 true 时主 / 次按钮带一层很淡的阴影
 * （[FloatingActionElevation]，ink 色），内容从按钮后面滚过、按钮压在白卡片上时也看得出是浮着的。
 * 这是设计系统「不用阴影」的唯一例外；放在页面内容里的按钮（权限提示、重试）不受影响。
 */
internal val LocalFloatingActions = staticCompositionLocalOf { false }

/** 浮动操作按钮（和首页浮动导航栏）的阴影高度：淡淡的一圈，不是 Material 卡片那种明显的投影。 */
internal val FloatingActionElevation = 6.dp

/** 浮在内容上方时（[floating]，取自 [LocalFloatingActions]）按按钮的形状加阴影；否则什么都不做。 */
private fun Modifier.floatingShadow(floating: Boolean, shape: Shape, color: Color): Modifier =
    if (floating) shadow(FloatingActionElevation, shape, clip = false, ambientColor = color, spotColor = color) else this

/**
 * 主操作按钮：深底白字的胶囊，高 60 dp，放在工具页底部（录制、锁定读数、压暗屏幕测量）。
 *
 * [active] 为 true 表示「进行中」（录制中、已锁定）：圆角从 30 变形到 20（带回弹），底色换成
 * [activeContainerColor]。录制用默认的警示红；锁定类用所属分类色，文字配 ink，例如：
 * `activeContainerColor = category.container, activeContentColor = ToolboxTheme.colors.ink`。
 *
 * 放在 [ToolScaffold] 的底部操作行里时浮在内容上方，带一层淡阴影（[LocalFloatingActions]）。
 *
 * 文字换了「种类」（[textKey] 变了，默认就是 [active]：「录制」↔「停止」、「锁定读数」↔「已锁定」）时旧文字淡出、新文字淡入，
 * 宽度一起过渡；种类没变时文字原地更新，不做过渡（「停止 01:23」每秒变一次的计时不会一直闪）。
 *
 * 放在 [ToolScaffold] 的底部操作行里时浮在内容上方，带一层淡阴影（[LocalFloatingActions]）。
 *
 * @param recordDot 文字前加录制圆点；进行中时圆点变成圆角方块（停止），和圆角用同一个弹簧。
 * @param textKey 文字的种类。变了才做文字过渡；同一种类里文字怎么变都原地更新。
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
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    // 底色、圆角、圆点形状都在绘制阶段读（graphicsLayer / drawBehind）：变形的那几百毫秒里只重画，不重组按钮
    val container = animateColorAsState(
        targetValue = when {
            !enabled -> colors.track
            active -> activeContainerColor
            else -> colors.ink
        },
        animationSpec = motion.controlColor(),
        label = "primary-bg",
    )
    val content by animateColorAsState(
        targetValue = when {
            !enabled -> colors.inkSecondary
            active -> activeContentColor
            else -> colors.onInk
        },
        animationSpec = motion.controlColor(),
        label = "primary-fg",
    )
    // 圆角 30 → 20：「进行中」的形状反馈
    val radius = animateDpAsState(if (active) 20.dp else 30.dp, motion.morph(), label = "primary-radius")
    val dotRadius = animateDpAsState(if (active) 3.dp else 7.dp, motion.morph(), label = "primary-dot")
    val floating = LocalFloatingActions.current
    val shadowColor = colors.ink
    Row(
        modifier = modifier
            .heightIn(min = ToolboxDimens.ActionButtonHeight)
            .pressable(enabled = enabled, onClick = onClick)
            // 和 Modifier.shadow(…, clip = false) 再 clip(shape) 一样的两层，只是形状在这一层的 block 里读
            .then(
                if (floating) {
                    Modifier.graphicsLayer {
                        shadowElevation = FloatingActionElevation.toPx()
                        shape = RoundedCornerShape(radius.value.coerceAtLeast(0.dp))
                        clip = false
                        ambientShadowColor = shadowColor
                        spotShadowColor = shadowColor
                    }
                } else {
                    Modifier
                },
            )
            .graphicsLayer {
                shape = RoundedCornerShape(radius.value.coerceAtLeast(0.dp))
                clip = true
            }
            .drawBehind { drawRect(container.value) }
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (recordDot) {
            Box(
                Modifier
                    .size(14.dp)
                    .graphicsLayer {
                        shape = RoundedCornerShape(dotRadius.value.coerceAtLeast(0.dp))
                        clip = true
                    }
                    .background(content),
            )
            Spacer(Modifier.width(10.dp))
        }
        val spoken = AnnotatedString(text)
        AnimatedContent(
            targetState = ButtonLabel(textKey, text),
            transitionSpec = { motion.contentSwap() },
            contentKey = { it.key },
            label = "primary-text",
            // 过渡时新旧文字都在：读屏只念现在的文字
            modifier = Modifier.clearAndSetSemantics { this.text = spoken },
        ) { label ->
            Text(
                text = label.text,
                style = ToolboxTheme.typography.primaryButton,
                color = content,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 主按钮上的文字和它的种类（[PrimaryActionButton] 的 textKey）。 */
@Immutable
private data class ButtonLabel(val key: Any?, val text: String)

/**
 * 次要操作按钮：白底深字的胶囊，高 60 dp（原始数据、置零、卫星天空图）。
 * 不可用时变成浅灰底、次要文字色（例如天空图在本机不提供原始观测量时的「原始观测量」）。
 * 放在 [ToolScaffold] 的底部操作行里时和主按钮一样带淡阴影，白按钮压在白卡片上也分得出来。
 * 可用、不可用之间底色和文字色用 [dev.toolbox.ui.theme.ToolboxMotion.controlColor] 过渡，和主按钮一样。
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
    Box(
        modifier = modifier
            .heightIn(min = ToolboxDimens.ActionButtonHeight)
            .pressable(enabled = enabled, onClick = onClick)
            .floatingShadow(LocalFloatingActions.current, ToolboxTheme.shapes.pill, colors.ink)
            .clip(ToolboxTheme.shapes.pill)
            .drawBehind { drawRect(container.value) }
            .padding(horizontal = 20.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = ToolboxTheme.typography.secondaryButton,
            color = content,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 工具页底部的操作行：左边主操作撑满剩余宽度，右边次要操作按内容宽度，间距 10。
 * 次要操作最多占整行的 [secondaryMaxFraction]；大字体下文字换行，两个按钮一起长高、保持等高。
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
        val sWidth = s?.let { minOf(it.maxIntrinsicWidth(Constraints.Infinity), (width * secondaryMaxFraction).toInt()) } ?: 0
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

@Preview(name = "操作按钮", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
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
                        activeContainerColor = ToolboxTheme.categories.size.container,
                        activeContentColor = ToolboxTheme.colors.ink,
                    )
                },
                secondary = { SecondaryActionButton("置零", {}) },
            )
            ToolActionRow(
                primary = { PrimaryActionButton("记录 RINEX", {}) },
                secondary = { SecondaryActionButton("原始观测量", {}, enabled = false) },
            )
            // 工具页底部浮在内容上方时：带淡阴影
            CompositionLocalProvider(LocalFloatingActions provides true) {
                ToolActionRow(
                    primary = { PrimaryActionButton("录制", {}, recordDot = true) },
                    secondary = { SecondaryActionButton("导出 CSV", {}) },
                )
            }
        }
    }
}
