package dev.toolbox.feature.lightcode

import android.graphics.Paint
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp

/**
 * 画一帧彩点码，居中、占满正方形。底色就是外面的分类色，这里不涂。
 *
 * 一帧有五千多个点，每秒最多换三十次：点的位置只在大小变了时算一遍，换帧时把同色的点归到一起，一次画完。
 *
 * @param colors 每个格子的颜色，[DotCodeCodec.encode] 的结果。
 * @param margin 四周已经有多宽的纯底色。不够 [DotCodeLayout.QUIET] 时码往里缩，读码要靠这圈底色找边。
 */
@Composable
internal fun DotCodeCanvas(colors: ByteArray, margin: Dp, contentDescription: String, modifier: Modifier = Modifier) {
    val dots = remember { DotPainter() }
    Spacer(
        modifier
            .semantics { this.contentDescription = contentDescription }
            .drawWithCache {
                val side = size.minDimension
                val code = 2 * DotCodeLayout.HALF
                val pitch = minOf(side / code, (side + 2 * margin.toPx()) / (code + 2 * QUIET_DRAWN))
                dots.place(pitch, size.width / 2, size.height / 2)
                val batches = dots.group(colors)
                onDrawBehind {
                    drawIntoCanvas { canvas ->
                        for (color in batches.indices) canvas.nativeCanvas.drawPoints(batches[color], dots.cellPaints[color])
                        canvas.nativeCanvas.drawPoints(dots.borderInk, dots.borderPaints[0])
                        canvas.nativeCanvas.drawPoints(dots.borderWhite, dots.borderPaints[1])
                    }
                }
            },
    )
}

/** 实际留的底色比读码要求的宽一点。 */
private const val QUIET_DRAWN = DotCodeLayout.QUIET + 0.4f

/** 点的位置和画笔。坐标数组里 x、y 交替排，直接交给 `drawPoints`。 */
private class DotPainter {
    private val layout = DotCodeLayout
    private val cells = layout.cellX.size
    private val at = FloatArray(2 * cells)
    private var pitch = 0f
    private var cx = 0f
    private var cy = 0f

    val cellPaints = Array(DotCodeLayout.COLORS) { paint(it) }
    val borderPaints = arrayOf(paint(DotCodeLayout.INK), paint(DotCodeLayout.WHITE))
    var borderInk = FloatArray(0)
        private set
    var borderWhite = FloatArray(0)
        private set

    /** 点距、中心变了才重算。 */
    fun place(pitch: Float, cx: Float, cy: Float) {
        if (pitch == this.pitch && cx == this.cx && cy == this.cy) return
        this.pitch = pitch
        this.cx = cx
        this.cy = cy
        for (cell in 0 until cells) {
            at[2 * cell] = cx + layout.centerX(cell) * pitch
            at[2 * cell + 1] = cy + layout.centerY(cell) * pitch
        }
        borderInk = border(true)
        borderWhite = border(false)
        cellPaints.forEach { it.strokeWidth = 2 * DotCodeLayout.DOT_RADIUS * pitch }
        borderPaints.forEach { it.strokeWidth = 2 * DotCodeLayout.BORDER_DOT_RADIUS * pitch }
    }

    /** 按颜色分组。 */
    fun group(colors: ByteArray): Array<FloatArray> {
        val count = IntArray(DotCodeLayout.COLORS)
        for (c in colors) count[c.toInt()]++
        val out = Array(DotCodeLayout.COLORS) { FloatArray(2 * count[it]) }
        count.fill(0)
        for (cell in 0 until cells) {
            val color = colors[cell].toInt()
            val n = count[color]++
            out[color][2 * n] = at[2 * cell]
            out[color][2 * n + 1] = at[2 * cell + 1]
        }
        return out
    }

    private fun border(dark: Boolean): FloatArray {
        val shown = layout.borderX.indices.filter { layout.borderDark[it] == dark }
        return FloatArray(2 * shown.size) { n ->
            val i = shown[n / 2]
            if (n % 2 == 0) cx + layout.borderX[i] * pitch else cy + layout.borderY[i] * pitch
        }
    }

    private fun paint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = (0xFF shl 24) or DotCodeLayout.palette[color]
        strokeCap = Paint.Cap.ROUND
    }
}
