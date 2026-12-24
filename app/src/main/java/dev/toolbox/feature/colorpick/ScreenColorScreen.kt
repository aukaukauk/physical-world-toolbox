package dev.toolbox.feature.colorpick

import androidx.compose.animation.Animatable as ColorAnimatable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import dev.toolbox.R
import dev.toolbox.core.camera.ColorMath
import dev.toolbox.core.camera.Rgb
import dev.toolbox.ui.components.CircleIconButton
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlinx.coroutines.launch

/** 贴屏这一边的回调。[onRest]：不测了，或者把铺满的颜色收起来。 */
internal class ScreenColorActions(
    val onOpen: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onAgain: () -> Unit = {},
    val onRest: () -> Unit = {},
    val onMeasureNow: () -> Unit = {},
    val onRecalibrate: () -> Unit = {},
)

/**
 * 贴屏取色盖在取色页上面的东西。
 *
 * 三层叠着：最下面是取色页 [page]；上面是当灯用的整屏白光（[LampPage]）；最上面是颜色（[ColorFlood]），
 * 测出来时从屏幕上沿涌出铺满，东西拿开后收成取色页里的那张色卡（[SwatchCard]）。
 *
 * @param page 取色页；把色卡上那块颜色在屏幕上的位置报给它的参数。
 */
@Composable
internal fun ScreenColorHost(
    state: ScreenColorUiState,
    actions: ScreenColorActions,
    modifier: Modifier = Modifier,
    page: @Composable (onSwatchPlaced: (Rect) -> Unit) -> Unit,
) {
    val motion = ToolboxTheme.motion
    // 颜色铺开了多少、收起了多少，都只在绘制时读
    val pour = remember { Animatable(0f) }
    val fold = remember { Animatable(if (state.step == LampStep.REST) 1f else 0f) }
    // 核对亮度时在颜色上开的口子：0–1 开到摄像头周围一圈，1–2 从那一圈扩到整屏
    val peek = remember { Animatable(0f) }
    LaunchedEffect(state.step) {
        when (state.step) {
            LampStep.SHOW -> {
                peek.snapTo(0f)
                fold.snapTo(0f)
                pour.snapTo(0f)
                pour.animateTo(1f, motion.colorPour())
            }
            LampStep.CHECK -> peek.animateTo(1f, motion.lampSpot())
            LampStep.REST -> {
                if (pour.value > 0f) {
                    pour.snapTo(1f)
                    launch { peek.animateTo(0f, motion.lampSpot()) }
                    fold.animateTo(1f, motion.colorFold())
                    pour.snapTo(0f)
                }
            }
            else -> {
                // 核对下来不算数：白光从摄像头周围扩开，把颜色擦掉
                if (pour.value > 0f && peek.value > 0f) peek.animateTo(2f, motion.colorFold())
                pour.snapTo(0f)
                fold.snapTo(0f)
                peek.snapTo(0f)
            }
        }
    }
    ScreenColorLayers(state, actions, { pour.value }, { fold.value }, { peek.value }, modifier, page)
}

/** [pour]、[fold]：颜色铺开、收起了多少（0–1）；[peek]：颜色上开的口子（0–2）。都只在绘制时读。 */
@Composable
internal fun ScreenColorLayers(
    state: ScreenColorUiState,
    actions: ScreenColorActions,
    pour: () -> Float,
    fold: () -> Float,
    peek: () -> Float,
    modifier: Modifier = Modifier,
    page: @Composable (onSwatchPlaced: (Rect) -> Unit) -> Unit,
) {
    val motion = ToolboxTheme.motion
    var root by remember { mutableStateOf(Rect.Zero) }
    var swatch by remember { mutableStateOf(Rect.Zero) }
    Box(
        modifier
            .fillMaxSize()
            .background(ToolboxTheme.colors.background)
            .onGloballyPositioned { root = it.boundsInRoot() },
    ) {
        // 被整屏的光盖着时读屏念不到它
        Box(if (state.lampOn) Modifier.clearAndSetSemantics {} else Modifier) { page { swatch = it } }
        // 淡出时还画最后一刻的样子，字不会在消失前换掉
        val lamp = remember { LastLamp(state) }
        if (state.lampOn) lamp.state = state
        AnimatedVisibility(state.lampOn, enter = motion.fadeEnter(LAMP_FADE), exit = motion.fadeExit(LAMP_FADE)) {
            LampPage(lamp.state, actions)
        }
        val flooding by remember { derivedStateOf { pour() > 0f && fold() < 1f } }
        val full = state.step == LampStep.SHOW || state.step == LampStep.CHECK
        // 作废的颜色正被擦掉时，state.color 已经退回上一个了
        val flood = remember { arrayOf(state.color) }
        if (full || state.step == LampStep.REST || !flooding) flood[0] = state.color
        val color = flood[0]
        if (state.open && color != null && (flooding || full)) {
            ColorFlood(
                color = color,
                pour = pour,
                fold = fold,
                peek = peek,
                target = { swatch.translate(-root.topLeft) },
                onFold = actions.onRest.takeIf { full },
            )
        }
    }
}

private class LastLamp(var state: ScreenColorUiState)

/** 白屏淡入淡出的时长。比 `LampEngine` 等灯光稳下来的时间短。 */
private const val LAMP_FADE = 220

// ── 当灯用的整屏 ──

/** 前置摄像头开孔的中心；没有开孔时用屏幕上沿正中。光线传感器一般就在这附近的屏幕下面。 */
@Composable
private fun rememberHole(): DrawScope.() -> Offset {
    val view = LocalView.current
    // 沉浸模式切换、窗口就位后系统才给出开孔，跟着它重新取
    val inset = WindowInsets.displayCutout.getTop(LocalDensity.current)
    val hole = remember(view, inset) {
        view.rootWindowInsets?.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty }?.let { Offset(it.exactCenterX(), it.exactCenterY()) }
    }
    return { hole ?: Offset(size.width / 2, 24.dp.toPx()) }
}

/**
 * 整屏白光。换灯（[ScreenColorUiState.lamp]）时只有摄像头周围的一圈变：从开孔处柔和地放大、缩小，像瞳孔一样，
 * 换成别的颜色时渐变。这一圈多半被贴着的东西盖住，看不见；其余地方一直不变，字也不动。
 */
@Composable
private fun LampPage(state: ScreenColorUiState, actions: ScreenColorActions) {
    val ink = ToolboxTheme.colors.ink
    val motion = ToolboxTheme.motion
    val hole = rememberHole()
    val light = when (state.lamp) {
        Lamp.WHITE -> null
        Lamp.BLACK -> Color.Black
        Lamp.RED -> Color.Red
        Lamp.GREEN -> Color.Green
        Lamp.BLUE -> Color.Blue
    }
    val spot = remember { Animatable(if (light == null) 0f else 1f) }
    val tint = remember { ColorAnimatable(light ?: Color.Black) }
    LaunchedEffect(light) {
        if (light == null) {
            spot.animateTo(0f, motion.lampSpot())
        } else {
            if (spot.value == 0f) tint.snapTo(light) else launch { tint.animateTo(light, motion.lampSpot()) }
            spot.animateTo(1f, motion.lampSpot())
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            // 挡住下面取色页的点击
            .pointerInput(Unit) { detectTapGestures {} }
            .background(Color.White),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val center = hole()
            for ((radius, alpha) in ARCS) {
                drawCircle(ink.copy(alpha = alpha), radius.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
            }
            val grown = spot.value
            if (grown > 0f) {
                val color = tint.value
                val outer = (if (state.wide) hypot(size.width, size.height) / SPOT_SOLID else SPOT_RADIUS.dp.toPx()) * grown
                drawCircle(softSpot(color, center, outer), outer, center)
            }
        }
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(36.dp),
        ) {
            Text(
                text = stringResource(lampText(state)),
                style = ToolboxTheme.typography.displayTitle.headingLineBreak(),
                color = ink,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                // 纯白底上共用的白色圆钮看不见，和右边的按钮一样换成页面底色
                CircleIconButton(
                    icon = ToolboxIcons.Back,
                    onClick = actions.onRest,
                    contentDescription = stringResource(R.string.action_back),
                    containerColor = ToolboxTheme.colors.background,
                )
                manualLabel(state)?.let {
                    SmallPillButton(stringResource(it), actions.onMeasureNow, containerColor = ToolboxTheme.colors.background)
                }
            }
        }
    }
}

/** 中间实、边上淡开的一圈。 */
private fun softSpot(color: Color, center: Offset, radius: Float) = Brush.radialGradient(
    0f to color,
    SPOT_SOLID to color,
    0.775f to color.copy(alpha = 0.84f),
    0.85f to color.copy(alpha = 0.5f),
    0.925f to color.copy(alpha = 0.16f),
    1f to color.copy(alpha = 0f),
    center = center,
    radius = radius,
)

/** 暗下去的一圈：半径（dp），和里面多大一块是实的，再往外淡开。 */
private const val SPOT_RADIUS = 124
private const val SPOT_SOLID = 0.7f

/** 圆弧的半径（dp）和深浅，圈出要贴的地方。 */
private val ARCS = listOf(64 to 0.34f, 112 to 0.20f, 164 to 0.10f)

private fun lampText(state: ScreenColorUiState): Int = when {
    state.unreadable -> R.string.screencolor_unreadable
    state.step == LampStep.CALIBRATE_PAPER -> R.string.screencolor_calibrating
    state.step == LampStep.WAIT_PAPER -> if (state.loose) R.string.screencolor_wait_paper_loose else R.string.screencolor_wait_paper
    !state.calibrated -> R.string.screencolor_warm_up_first
    state.dim -> R.string.screencolor_dim
    state.shifted -> R.string.screencolor_shifted
    state.step == LampStep.CLEAR -> R.string.screencolor_clear
    // 测的那一下和颜色涌出来时字不换，等颜色盖过去
    state.step !in listOf(LampStep.READY, LampStep.FLASH, LampStep.SHOW, LampStep.CHECK) -> R.string.screencolor_warm_up
    state.occupied -> R.string.screencolor_remove_paper
    state.loose -> R.string.screencolor_ready_loose
    else -> R.string.screencolor_ready
}

/** 等着东西贴上来、拿开的时候，自动没认出来就点它。 */
private fun manualLabel(state: ScreenColorUiState): Int? = when {
    state.unreadable || state.dim -> null
    state.step == LampStep.WAIT_PAPER -> R.string.screencolor_paper_ready
    state.step == LampStep.CLEAR -> R.string.screencolor_cleared
    state.step == LampStep.CLEAR || state.step == LampStep.WARMUP || state.step == LampStep.GAUGE -> null
    state.calibrated && !state.occupied -> R.string.screencolor_measure_now
    else -> null
}

// ── 颜色铺满、收起 ──

/**
 * 测出的颜色：[pour] 从 0 到 1，从摄像头开孔处涌出来铺满整屏；[fold] 从 0 到 1，缩成 [target] 那么大的一块。
 * 铺开以后下半屏写着色值：上沿还盖着东西。
 */
@Composable
private fun ColorFlood(color: Rgb, pour: () -> Float, fold: () -> Float, peek: () -> Float, target: () -> Rect, onFold: (() -> Unit)?) {
    val fill = Color(color.argb)
    val ink = ToolboxTheme.colors.ink
    val paper = ToolboxTheme.colors.card
    val content = if (contrast(fill, ink) >= contrast(fill, paper)) ink else paper
    val hole = rememberHole()
    val path = remember { Path() }
    val foldLabel = stringResource(R.string.screencolor_fold)
    val name = colorName(color)
    val description = stringResource(R.string.colorpick_reading_description, color.hex, name)
    Box(
        Modifier
            .fillMaxSize()
            .then(
                if (onFold == null) {
                    Modifier.clearAndSetSemantics {}
                } else {
                    Modifier
                        .pointerInput(onFold) { detectTapGestures { onFold() } }
                        .clearAndSetSemantics {
                            contentDescription = description
                            liveRegion = LiveRegionMode.Polite
                            onClick(foldLabel) {
                                onFold()
                                true
                            }
                        }
                },
            )
            // 口子要连字一起擦掉，所以整层先画好再擦
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val open = peek()
                if (open > 0f) {
                    val center = hole()
                    val ring = SPOT_RADIUS.dp.toPx()
                    val radius = if (open <= 1f) ring * open else lerp(ring, hypot(size.width, size.height) / SPOT_SOLID, open - 1)
                    drawCircle(softSpot(Color.Black, center, radius), radius, center, blendMode = BlendMode.DstOut)
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val poured = pour()
            val folded = fold()
            when {
                // 还没开始铺：上一次收起的样子不能先露出来
                poured <= 0f -> Unit
                folded > 0f -> {
                    val rect = lerp(Rect(Offset.Zero, size), target(), folded)
                    drawRoundRect(fill, rect.topLeft, rect.size, CornerRadius(lerp(FULL_CORNER, SWATCH_CORNER, folded).dp.toPx()))
                }
                poured >= 1f -> drawRect(fill)
                else -> drawPour(fill, hole(), poured, path)
            }
        }
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 64.dp)
                .graphicsLayer { alpha = ((pour() - 0.8f) / 0.2f).coerceIn(0f, 1f) * (1 - fold() / 0.3f).coerceIn(0f, 1f) },
        ) {
            NumericText(color.hex, style = ToolboxTheme.typography.readingHex, color = content)
            Text(stringResource(R.string.colorpick_name, name), style = ToolboxTheme.typography.sectionLabel, color = content)
        }
    }
}

/** 边缘微微起伏的一团颜色，外面一圈淡的先到。 */
private fun DrawScope.drawPour(color: Color, center: Offset, progress: Float, path: Path) {
    val far = hypot(max(center.x, size.width - center.x), size.height - center.y)
    val rim = 18.dp.toPx()
    // 起伏最多让边缘缩进约 6%，多铺一点才盖得满
    val radius = far * 1.08f * progress
    fun blob(r: Float) {
        path.rewind()
        for (i in 0 until POUR_POINTS) {
            val a = 2 * PI.toFloat() * i / POUR_POINTS
            val wave = 1 + 0.035f * sin(5 * a + 3 * progress) + 0.02f * sin(9 * a - 4 * progress)
            val x = center.x + r * wave * cos(a)
            val y = center.y + r * wave * sin(a)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }
    blob(radius + rim)
    drawPath(path, color, alpha = 0.35f)
    blob(radius)
    drawPath(path, color)
}

private const val POUR_POINTS = 180
private const val FULL_CORNER = 40f
private const val SWATCH_CORNER = 14f

private fun contrast(a: Color, b: Color): Double = ColorMath.contrastRatio(a.luminance().toDouble(), b.luminance().toDouble())

@Composable
private fun colorName(color: Rgb): String {
    val index = remember(color) { ColorNames.nearestIndex(color) }
    return stringArrayResource(R.array.colorpick_names)[index]
}

/** 一张色卡：白卡片，上面一大块颜色，下面色值和色名。点它复制 HEX。 */
@Composable
internal fun SwatchCard(color: Rgb, onClick: () -> Unit, onSwatchPlaced: (Rect) -> Unit) {
    val colors = ToolboxTheme.colors
    val name = colorName(color)
    val description = stringResource(R.string.colorpick_reading_description, color.hex, name)
    Column(
        Modifier
            .fillMaxWidth()
            .pressable(onClickLabel = stringResource(R.string.colorpick_copy_hex_action), onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .clip(ToolboxTheme.shapes.viewfinder)
            .background(colors.card)
            .padding(24.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(194.dp)
                .onGloballyPositioned { onSwatchPlaced(it.boundsInRoot()) }
                .clip(ToolboxTheme.shapes.swatch)
                .background(Color(color.argb))
                // 接近白色时和卡片分得开
                .border(1.dp, colors.ink.copy(alpha = 0.08f), ToolboxTheme.shapes.swatch),
        )
        Spacer(Modifier.height(16.dp))
        NumericText(
            text = color.hex,
            style = ToolboxTheme.typography.readingHex.copy(fontSize = 44.sp, lineHeight = 48.sp),
            color = colors.ink,
        )
        Text(stringResource(R.string.colorpick_name, name), style = ToolboxTheme.typography.sectionLabel, color = colors.inkSecondary)
    }
}
