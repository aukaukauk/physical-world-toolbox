package dev.toolbox.feature.qrtransfer

import android.graphics.Paint
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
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
 * 一帧有五千多个点，每秒换十几次：同色的点攒成一批，一次画完，不逐个画圆。
 *
 * @param colors 每个格子的颜色，[DotCodeCodec.encode] 的结果。
 * @param margin 四周已经有多宽的纯底色。不够 [DotCodeLayout.QUIET] 时码往里缩，读码要靠这圈底色找边。
 */
@Composable
internal fun DotCodeCanvas(colors: ByteArray, margin: Dp, contentDescription: String, modifier: Modifier = Modifier) {
    Spacer(
        modifier
            .semantics { this.contentDescription = contentDescription }
            .drawWithCache {
                val side = size.minDimension
                val code = 2 * DotCodeLayout.HALF
                val pitch = minOf(side / code, (side + 2 * margin.toPx()) / (code + 2 * QUIET_DRAWN))
                val batches = batches(colors, pitch, size.width / 2, size.height / 2)
                onDrawBehind {
                    drawIntoCanvas { canvas -> for (b in batches) canvas.nativeCanvas.drawPoints(b.points, b.paint) }
                }
            },
    )
}

/** 实际留的底色比读码要求的宽一点。 */
private const val QUIET_DRAWN = DotCodeLayout.QUIET + 0.4f

/** 同一种颜色、同样大小的一批点；[points] 里 x、y 交替排。 */
private class Batch(val points: FloatArray, val paint: Paint)

private fun batches(colors: ByteArray, pitch: Float, cx: Float, cy: Float): List<Batch> {
    val layout = DotCodeLayout
    val border = layout.borderX.indices
    val dots = List(DotCodeLayout.COLORS) { color ->
        batch(colors.indices.filter { colors[it].toInt() == color }, color, DotCodeLayout.DOT_RADIUS * pitch) {
            cx + layout.centerX(it) * pitch to cy + layout.centerY(it) * pitch
        }
    }
    val edges = listOf(true to DotCodeLayout.INK, false to DotCodeLayout.WHITE).map { (dark, color) ->
        batch(border.filter { layout.borderDark[it] == dark }, color, DotCodeLayout.BORDER_DOT_RADIUS * pitch) {
            cx + layout.borderX[it] * pitch to cy + layout.borderY[it] * pitch
        }
    }
    return dots + edges
}

private inline fun batch(items: List<Int>, color: Int, radius: Float, at: (Int) -> Pair<Float, Float>): Batch {
    val points = FloatArray(items.size * 2)
    items.forEachIndexed { n, item ->
        val (x, y) = at(item)
        points[2 * n] = x
        points[2 * n + 1] = y
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = OPAQUE or DotCodeLayout.palette[color]
        strokeWidth = 2 * radius
        strokeCap = Paint.Cap.ROUND
    }
    return Batch(points, paint)
}

private const val OPAQUE = 0xFF shl 24
