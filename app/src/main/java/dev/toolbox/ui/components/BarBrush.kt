package dev.toolbox.ui.components

import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb

/**
 * 画上下圆角大小不同的柱子，给柱子每帧都在变的图用。
 *
 * 用路径画的话，每根每帧都要重搭一条路径、再整条抄进显示列表，振动频谱几十根柱子就占掉主线程的三成；
 * 这里一根只记几个数，画出来是一样的。一张图一份，只在绘制时用。
 */
internal class BarBrush {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = RectF()
    private val radii = FloatArray(8)

    // 平台上能给四个角分别指定圆角、又不用路径的只有「两层圆角矩形」：里面那层给空的，就只剩外面一层
    private val hole = RectF()
    private val holeRadii = FloatArray(8)

    /** 上面两个角、下面两个角的半径（px）。柱子太矮放不下时系统会按比例收小。 */
    fun corners(top: Float, bottom: Float) {
        radii.fill(top, 0, 4)
        radii.fill(bottom, 4, 8)
    }

    fun draw(scope: DrawScope, left: Float, top: Float, right: Float, bottom: Float, color: Color) {
        paint.color = color.toArgb()
        bar.set(left, top, right, bottom)
        scope.drawContext.canvas.nativeCanvas.drawDoubleRoundRect(bar, radii, hole, holeRadii, paint)
    }
}
