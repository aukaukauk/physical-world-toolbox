package dev.toolbox.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.SmoothCornerCovers
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.drawSmoothRoundRect

/** 取景框上叠的图形。 */
@Stable
sealed interface ViewfinderOverlay {
    /** 什么都不叠。 */
    data object None : ViewfinderOverlay

    /** 中心十字：两条 24 dp 的白线，对准用。 */
    data object Crosshair : ViewfinderOverlay

    /**
     * 取样圈（取色）：中心 56 dp 的圆，4 dp 白边，里面填当前取到的颜色。
     * [color] 在绘制阶段读，取色每秒变好几次也只重绘这一层。
     */
    class SampleRing(val color: () -> Color) : ViewfinderOverlay
}

/**
 * 相机取景框的外壳（v2 稿 ToolColorPick 的「相机画面」）：深灰底（viewfinder）、圆角 26、裁切，
 * 一般放在分类色主读数区 [InstrumentPanel] 里面（外框 36，里面 26）。
 *
 * - [content] 放真正的相机预览（`core/camera` 的 CameraPreview），铺满整个框。画面出来之前（页面打开的转场里、
 *   相机打开中）CameraPreview 自己盖着 [CameraViewfinderPlaceholder]，看起来是同一个取景框，不会闪。
 * - [overlay] 画在预览上面：十字或取样圈。
 * - [label] 左上角的小字，只写需要说明的状态（例如「已锁定」「预览已关闭」）；平常不写，画面本身就说明了。11 / 700，onViewfinder 色（4.6:1）。
 * - [outside] 取景框外面的颜色，一般就是主读数区的底色，外面是一整块纯色时都要给：相机画面每秒换几十次，按平滑圆角裁
 *   每次都要在 CPU 上重画一张蒙版；给了就改成画完用这个颜色把四个角盖圆（[SmoothCornerCovers]），看起来一样。不给时照旧裁。
 * - 读屏把整个取景框当一个元素，念 [contentDescription]（给 null 就念 [label]）。
 */
@Composable
fun CameraViewfinder(
    modifier: Modifier = Modifier,
    height: Dp = 250.dp,
    label: String? = null,
    overlay: ViewfinderOverlay = ViewfinderOverlay.None,
    contentDescription: String? = null,
    outside: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val colors = ToolboxTheme.colors
    val description = contentDescription ?: label
    val shape = ToolboxTheme.shapes.viewfinder
    val covers = remember { SmoothCornerCovers() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .then(
                if (outside.isSpecified) {
                    Modifier
                        .drawWithContent {
                            drawContent()
                            covers.draw(this, shape, outside)
                        }
                        .clipToBounds()
                } else {
                    Modifier.clip(shape)
                },
            )
            .insetBackdrop(shape, colors.viewfinder)
            .clearAndSetSemantics { if (description != null) this.contentDescription = description },
    ) {
        content()
        when (overlay) {
            ViewfinderOverlay.None -> Unit
            ViewfinderOverlay.Crosshair -> Canvas(Modifier.matchParentSize()) {
                val half = 12.dp.toPx()
                val w = 2.dp.toPx()
                drawLine(colors.onInk, Offset(center.x - half, center.y), Offset(center.x + half, center.y), w, StrokeCap.Round)
                drawLine(colors.onInk, Offset(center.x, center.y - half), Offset(center.x, center.y + half), w, StrokeCap.Round)
            }
            is ViewfinderOverlay.SampleRing -> LiveCanvas(Modifier.matchParentSize()) {
                val r = 28.dp.toPx()
                val border = 4.dp.toPx()
                drawCircle(overlay.color(), radius = r - border, center = center)
                drawCircle(colors.onInk, radius = r - border / 2f, center = center, style = Stroke(border))
            }
        }
        if (label != null) {
            Text(
                label,
                style = ToolboxTheme.typography.tag,
                color = colors.onViewfinder,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 14.dp, top = 12.dp),
            )
        }
    }
}

/**
 * 取景框左上角的蓝色角标（inkFill 底、onInk 字），放在 [CameraViewfinder] 的 content 里。
 * [text] 为 null 时不显示；换字、出现、消失都按状态变化淡入淡出。
 */
@Composable
fun BoxScope.ViewfinderBadge(text: String?) {
    Crossfade(
        targetState = text,
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(12.dp),
        animationSpec = ToolboxTheme.motion.stateChange(),
        label = "viewfinder-badge",
    ) { t ->
        if (t != null) StatusChip(t, ToolboxTheme.colors.inkFill, ToolboxTheme.colors.onInk)
    }
}

/**
 * 取景框的深色底，四边往里收 1 px 再画。
 *
 * 圆角裁切在弧线上的像素是半覆盖的，抗锯齿对每一次绘制分别算：底色先按覆盖率混进外面的浅色主读数区，
 * 相机画面再按同样的覆盖率盖上去，结果这些像素里留着一部分深色底，四个角上看着是一圈 1 px 的黑边。
 * 底色收进去以后弧线上没有它，只剩画面直接和外面混合。没有画面时占位图铺满整个框，角上照样是深色。
 */
private fun Modifier.insetBackdrop(shape: Shape, color: Color): Modifier = drawWithCache {
    val inset = 1f
    val outline = shape.createOutline(Size(size.width - 2 * inset, size.height - 2 * inset), layoutDirection, this)
    onDrawBehind { translate(inset, inset) { drawOutline(outline, color) } }
}

/**
 * 还没有相机画面时取景框里的样子：取景框底色（viewfinder），正中一个淡淡的相机图形（onViewfinder，三成不透明）。
 * 不转圈、不写字，打开转场里和真画面出来前看着都是安静的、做完的页面。铺满父布局，不拦触摸、读屏不念。
 */
@Composable
fun CameraViewfinderPlaceholder(modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val body = remember { SmoothRoundRectPath() }
    Canvas(modifier) {
        drawRect(colors.viewfinder)
        val glyph = colors.onViewfinder.copy(alpha = GLYPH_ALPHA)
        val stroke = 2.dp.toPx()
        val bodyW = 30.dp.toPx()
        val bodyH = 22.dp.toPx()
        val left = center.x - bodyW / 2f
        val top = center.y - bodyH / 2f + 2.dp.toPx()
        // 机身
        drawSmoothRoundRect(
            body,
            glyph,
            topLeft = Offset(left, top),
            size = Size(bodyW, bodyH),
            cornerRadius = 5.dp.toPx(),
            style = Stroke(stroke),
        )
        // 机身顶上的取景器凸起
        val bumpW = 10.dp.toPx()
        drawLine(glyph, Offset(center.x - bumpW / 2f, top - 4.dp.toPx()), Offset(center.x + bumpW / 2f, top - 4.dp.toPx()), stroke, StrokeCap.Round)
        drawLine(glyph, Offset(center.x - bumpW / 2f, top - 4.dp.toPx()), Offset(center.x - bumpW / 2f - 2.dp.toPx(), top), stroke, StrokeCap.Round)
        drawLine(glyph, Offset(center.x + bumpW / 2f, top - 4.dp.toPx()), Offset(center.x + bumpW / 2f + 2.dp.toPx(), top), stroke, StrokeCap.Round)
        // 镜头
        drawCircle(glyph, radius = 6.dp.toPx(), center = Offset(center.x, top + bodyH / 2f), style = Stroke(stroke))
    }
}

private const val GLYPH_ALPHA = 0.3f

@Preview(name = "相机取景框", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun CameraViewfinderPreview() {
    ToolboxTheme(reducedMotion = true) {
        val light = ToolboxTheme.categories.light
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            InstrumentPanel(light.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CameraViewfinder(overlay = ViewfinderOverlay.SampleRing { Color(0xFF5E8DB5) })
            }
            InstrumentPanel(light.container) {
                StatusChip("检测到闪烁")
                CameraViewfinder(height = 200.dp, label = "已锁定", overlay = ViewfinderOverlay.Crosshair)
            }
            InstrumentPanel(light.container) {
                CameraViewfinder(height = 200.dp) {
                    CameraViewfinderPlaceholder(Modifier.matchParentSize())
                }
            }
        }
    }
}
