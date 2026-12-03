package dev.toolbox.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.pingPong
import dev.toolbox.ui.theme.rememberLoopProgress

/*
 * 首页七个分类色块上的循环小图形（环境动效），照原型 Main.dc.html 的 CSS 关键帧一比一画。
 * 尺寸以原型的 34 px 为基准，传入别的 size 时整体等比缩放。
 * 动画进度在绘制阶段读取，只重绘不重组。「减少动态效果」时停在原型不加 transform 的样子。
 * 都是装饰图形，没有读屏文字。
 *
 * 旧首页（v0.0.1 方案 A）和旧分类页头部用，页面换完后可删。v2 稿的首页色块和分类页头部改用静态的 [CategoryIcons]，
 * 不再有循环动画。
 */

private val Base = 34.dp

/** 在 [size] 的画布上按 34 单位的坐标系画。 */
private inline fun DrawScope.inUnits(size: Dp, block: DrawScope.(u: Float) -> Unit) {
    block(size.toPx() / 34f)
}

/** 光与色：实心圆点，缩放 0.6 ↔ 1，周期 2.2 s。 */
@Composable
fun PulseDotGlyph(modifier: Modifier = Modifier, size: Dp = Base, color: Color = ToolboxTheme.colors.ink) {
    val progress = rememberLoopProgress(2200)
    Canvas(modifier.size(size)) {
        val scale = progress?.let { lerp(0.6f, 1f, pingPong(it.value)) } ?: 1f
        drawCircle(color, radius = this.size.minDimension / 2f * scale)
    }
}

/**
 * 声音：一排竖条从底部伸缩，高度 0.3 ↔ 1，周期 0.9 s，各条错开相位。
 * 默认是首页的 4 条（宽 6、间距 4、高 34）；分类页头部用 5 条（宽 8、间距 5、高 52）。
 */
@Composable
fun EqualizerBarsGlyph(
    modifier: Modifier = Modifier,
    barCount: Int = 4,
    barWidth: Dp = 6.dp,
    barGap: Dp = 4.dp,
    height: Dp = Base,
    color: Color = ToolboxTheme.colors.ink,
) {
    val progress = rememberLoopProgress(900)
    // 原型的 animation-delay：0、−0.3、−0.6、−0.15、−0.45 s，换算成周期的比例
    val phases = floatArrayOf(0f, 1f / 3f, 2f / 3f, 1f / 6f, 0.5f)
    Canvas(Modifier.then(modifier).size(barWidth * barCount + barGap * (barCount - 1), height)) {
        val w = barWidth.toPx()
        val gap = barGap.toPx()
        val full = this.size.height
        for (i in 0 until barCount) {
            val scale = progress?.let { lerp(0.3f, 1f, pingPong(it.value, phases[i % phases.size])) } ?: 1f
            val h = full * scale
            val x = i * (w + gap)
            drawRoundRect(
                color = color,
                topLeft = Offset(x, full - h),
                size = Size(w, h),
                cornerRadius = CornerRadius(minOf(w / 2f, h / 2f)),
            )
        }
    }
}

/** 运动与振动：14 的圆点在 (−9, 5) 和 (9, −6) 之间来回漂，周期 1.6 s。 */
@Composable
fun DriftingDotGlyph(modifier: Modifier = Modifier, size: Dp = Base, color: Color = ToolboxTheme.colors.ink) {
    val progress = rememberLoopProgress(1600)
    Canvas(modifier.size(size)) {
        inUnits(size) { u ->
            val t = progress?.let { pingPong(it.value) }
            val dx = if (t == null) 0f else lerp(-9f, 9f, t)
            val dy = if (t == null) 0f else lerp(5f, -6f, t)
            drawCircle(color, radius = 7f * u, center = Offset((17f + dx) * u, (17f + dy) * u))
        }
    }
}

/**
 * 尺寸与角度：一个 L 形直角（线宽 5，外角圆角 6），底边上有一根 30 × 5 的杆
 * 绕左端在 −28° 和 34° 之间摆动，周期 3 s。
 */
@Composable
fun SwayingAngleGlyph(modifier: Modifier = Modifier, size: Dp = Base, color: Color = ToolboxTheme.colors.ink) {
    val progress = rememberLoopProgress(3000)
    Canvas(modifier.size(size)) {
        inUnits(size) { u ->
            // L 形：外框只有左下角是圆角，减去内侧的矩形
            val outer = Path().apply {
                addRoundRect(
                    RoundRect(
                        left = 0f, top = 0f, right = 34f * u, bottom = 34f * u,
                        topLeftCornerRadius = CornerRadius.Zero,
                        topRightCornerRadius = CornerRadius.Zero,
                        bottomRightCornerRadius = CornerRadius.Zero,
                        bottomLeftCornerRadius = CornerRadius(6f * u),
                    ),
                )
            }
            val inner = Path().apply {
                addRoundRect(
                    RoundRect(
                        left = 5f * u, top = 0f, right = 34f * u, bottom = 29f * u,
                        topLeftCornerRadius = CornerRadius.Zero,
                        topRightCornerRadius = CornerRadius.Zero,
                        bottomRightCornerRadius = CornerRadius.Zero,
                        bottomLeftCornerRadius = CornerRadius(1f * u),
                    ),
                )
            }
            drawPath(Path.combine(PathOperation.Difference, outer, inner), color)
            val angle = progress?.let { lerp(-28f, 34f, pingPong(it.value)) } ?: 0f
            val pivot = Offset(5f * u, 31.5f * u)
            rotate(angle, pivot) {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(5f * u, 29f * u),
                    size = Size(30f * u, 5f * u),
                    cornerRadius = CornerRadius(2.5f * u),
                )
            }
        }
    }
}

/** 位置与导航：圆环（线宽 4）里一根 5 × 22 的指针，在 −28° 和 34° 之间摆动，周期 2.6 s。 */
@Composable
fun CompassNeedleGlyph(modifier: Modifier = Modifier, size: Dp = Base, color: Color = ToolboxTheme.colors.ink) {
    val progress = rememberLoopProgress(2600)
    Canvas(modifier.size(size)) {
        inUnits(size) { u ->
            drawCircle(color, radius = 15f * u, style = Stroke(width = 4f * u))
            val angle = progress?.let { lerp(-28f, 34f, pingPong(it.value)) } ?: 0f
            rotate(angle, center) {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(14.5f * u, 6f * u),
                    size = Size(5f * u, 22f * u),
                    cornerRadius = CornerRadius(2.5f * u),
                )
            }
        }
    }
}

/** 无线信号：四根由矮到高的信号柱（10 / 18 / 26 / 34），依次闪烁，透明度 0.25 ↔ 1，周期 1.6 s。 */
@Composable
fun SignalBarsGlyph(modifier: Modifier = Modifier, size: Dp = Base, color: Color = ToolboxTheme.colors.ink) {
    val progress = rememberLoopProgress(1600)
    val heights = floatArrayOf(10f, 18f, 26f, 34f)
    // 宽 4 × 6 + 3 × 4 = 36，比高度多 2
    Canvas(modifier.size(size * (36f / 34f), size)) {
        inUnits(size) { u ->
            heights.forEachIndexed { i, h ->
                // 原型的 animation-delay 是 0.2 s × i，相当于相位落后 i / 8 个周期
                val alpha = progress?.let { lerp(0.25f, 1f, pingPong(it.value, -i / 8f)) } ?: 1f
                drawRoundRect(
                    color = color,
                    alpha = alpha,
                    topLeft = Offset(i * 10f * u, (34f - h) * u),
                    size = Size(6f * u, h * u),
                    cornerRadius = CornerRadius(3f * u),
                )
            }
        }
    }
}

/** 设备本体：26 的圆角方框（线宽 4，圆角 8），匀速旋转，8 s 一圈。 */
@Composable
fun SpinningSquareGlyph(modifier: Modifier = Modifier, size: Dp = 26.dp, color: Color = ToolboxTheme.colors.ink) {
    val progress = rememberLoopProgress(8000)
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 26f
        val angle = progress?.let { it.value * 360f } ?: 0f
        withTransform({ rotate(angle, center) }) {
            drawRoundRect(
                color = color,
                topLeft = Offset(2f * u, 2f * u),
                size = Size(22f * u, 22f * u),
                cornerRadius = CornerRadius(6f * u),
                style = Stroke(width = 4f * u),
            )
        }
    }
}

@Preview(name = "分类小图形", backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun CategoryGlyphsPreview() {
    ToolboxTheme(reducedMotion = true) {
        val c = ToolboxTheme.categories
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlyphSwatch(c.light.container) { PulseDotGlyph() }
            GlyphSwatch(c.sound.container) { EqualizerBarsGlyph() }
            GlyphSwatch(c.motion.container) { DriftingDotGlyph() }
            GlyphSwatch(c.size.container) { SwayingAngleGlyph() }
            GlyphSwatch(c.position.container) { CompassNeedleGlyph() }
            GlyphSwatch(c.wireless.container) { SignalBarsGlyph() }
            GlyphSwatch(c.device.container) { SpinningSquareGlyph() }
        }
    }
}

@Composable
private fun GlyphSwatch(color: Color, content: @Composable () -> Unit) {
    Box(
        Modifier
            .background(color, ToolboxTheme.shapes.card)
            .padding(10.dp),
    ) { content() }
}
