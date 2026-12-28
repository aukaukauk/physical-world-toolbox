package dev.toolbox.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline

/**
 * 按 [shape] 填一块底色，[color] 在绘制阶段读：颜色在过渡时只重画，不重组。颜色不变的用 `Modifier.background(color, shape)`。
 *
 * 不要写成先 `clip(shape)` 再铺满：我们的圆角是连续曲率的（[dev.toolbox.ui.theme.SmoothCornerShape]），系统没有现成的裁法，
 * 每次重画都要在内存里现画一张和卡片一样大的蒙版传给显卡，转场、滚动的每一帧一张卡片一张。直接把形状画出来几乎不花时间。
 * 只有里面的东西真的会画到圆角外面（图片、滚动的内容、满铺的画布）才用 `clip`。
 */
fun Modifier.filled(shape: Shape, color: () -> Color): Modifier = filled({ shape }, color)

/** 形状也会变的版本（按钮的圆角变形）：[shape] 同样在绘制阶段读。 */
fun Modifier.filled(shape: () -> Shape, color: () -> Color): Modifier = drawWithCache {
    val outline = shape().createOutline(size, layoutDirection, this)
    onDrawBehind { drawOutline(outline, color()) }
}
