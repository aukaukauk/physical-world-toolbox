package dev.toolbox.feature.spectrum

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import kotlin.math.floor
import kotlin.math.min

/**
 * 频谱图的格子，一次画完。最多一千六百个，一个个 `drawRect` 的话，每多一行主线程就要重写一千多条绘制命令，渲染线程再逐条读；
 * 拼成三角形只有一条。每个格子一种颜色，边都对着整数像素、不需要抗锯齿，画出来和逐个画的一样。
 *
 * 数组留着下次用；系统在画的时候就把里面的数抄走。只在主线程用，一张图一份。
 */
internal class SpectrogramCells {
    private val corners = FloatArray(CELLS * 8)
    private val colors = IntArray(CELLS * 4)

    /** 一个格子四个角、两个三角形；画多少个都从头用。 */
    private val triangles = ShortArray(CELLS * 6) { i -> (i / 6 * 4 + CORNER_ORDER[i % 6]).toShort() }

    /** 顶点的颜色会和画笔的颜色相乘，白色的画笔乘上去才是原来的颜色。 */
    private val paint = Paint().apply { color = android.graphics.Color.WHITE }

    /**
     * 横向是频段，纵向是时间，[rows] 的第一行画在最上面。
     *
     * @param ink 最响时的颜色，越轻越淡；没有数据、低于显示范围的格子不画。
     * @param alpha 整张图的不透明度（淡入淡出用）。
     */
    fun draw(scope: DrawScope, rows: List<FloatArray>, ink: Color, alpha: Float) {
        val width = scope.size.width
        val height = scope.size.height
        var n = 0
        for (r in 0 until min(rows.size, ROWS)) {
            val row = rows[r]
            val top = floor(height * r / ROWS)
            val bottom = floor(height * (r + 1) / ROWS)
            for (c in 0 until COLUMNS) {
                val level = SpectrumMath.fraction(row[c])
                if (level <= 0f) continue
                val left = floor(width * c / COLUMNS)
                val right = floor(width * (c + 1) / COLUMNS)
                val i = n * 8
                corners[i] = left
                corners[i + 1] = top
                corners[i + 2] = right
                corners[i + 3] = top
                corners[i + 4] = left
                corners[i + 5] = bottom
                corners[i + 6] = right
                corners[i + 7] = bottom
                colors.fill(ink.copy(alpha = ink.alpha * (level * alpha)).toArgb(), n * 4, n * 4 + 4)
                n++
            }
        }
        if (n == 0) return
        scope.drawContext.canvas.nativeCanvas.drawVertices(
            Canvas.VertexMode.TRIANGLES, n * 8, corners, 0, null, 0, colors, 0, triangles, 0, n * 6, paint,
        )
    }

    private companion object {
        const val COLUMNS = SpectrumMath.BANDS
        const val ROWS = SpectrumMath.SPECTROGRAM_ROWS
        const val CELLS = COLUMNS * ROWS

        /** 角的编号：左上、右上、左下、右下。 */
        val CORNER_ORDER = intArrayOf(0, 1, 2, 2, 1, 3)
    }
}
