package dev.toolbox.feature.lightcode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.createBitmap
import dev.toolbox.ui.components.liveDrawWithCache
import kotlin.math.ceil
import kotlin.math.floor

/**
 * 画一帧彩点码，居中、占满正方形。码占的那一块连底色一起涂。
 *
 * 一帧有五千多个点，每秒最多换三十次。圆点不能一个个画：硬件画布会把每个圆都当成一条轮廓，在 CPU 上算，
 * 有的手机一帧要三百多毫秒。所以换帧时只做一张每格一个像素的小图，放大成色块，再覆上一张事先挖好圆孔并画好边框的遮罩图，
 * 不用每帧多开一张离屏图来裁。
 *
 * @param background 外面的底色，要和放它的面板同一个值，不一样会露出一个方块。
 * @param colors 每个格子的颜色，[DotCodeCodec.encode] 的结果；在画的时候读，换一帧只重画这一块。返回 null 时接着画上一帧。
 * @param margin 四周已经有多宽的纯底色。不够 [DotCodeLayout.QUIET] 时码往里缩，读码要靠这圈底色找边。
 */
@Composable
internal fun DotCodeCanvas(
    colors: () -> ByteArray?,
    margin: Dp,
    background: Color,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val dots = remember { DotPainter() }
    val bgArgb = background.toArgb()
    Spacer(
        modifier
            .semantics { this.contentDescription = contentDescription }
            .liveDrawWithCache {
                val side = size.minDimension
                val code = 2 * DotCodeLayout.HALF
                val pitch = minOf(side / code, (side + 2 * margin.toPx()) / (code + 2 * QUIET_DRAWN))
                dots.place(pitch, size.width / 2, size.height / 2, bgArgb)
                colors()?.let(dots::show)
                onDrawBehind { drawIntoCanvas { dots.draw(it.nativeCanvas) } }
            },
    )
}

/** 实际留的底色比读码要求的宽一点。 */
private const val QUIET_DRAWN = DotCodeLayout.QUIET + 0.4f

/** 和内容无关的部分（底色圆孔遮罩 + 边框合在一张图里）只在大小或底色变了时画一遍。 */
private class DotPainter {
    private val layout = DotCodeLayout
    private var pitch = 0f
    private var cx = 0f
    private var cy = 0f
    private var bgArgb = 0

    /** 整个码占的地方，左上角落在整像素上；[grid] 是其中的方阵。 */
    private val bounds = RectF()
    private val grid = RectF()
    private var overlay: Bitmap? = null
    private var blocks: Bitmap? = null
    // createBitmap 会拷走颜色；渲染线程可能仍在用上一张位图，但不会再访问这个填色数组。
    private val pixels = IntArray(DotCodeLayout.GRID * DotCodeLayout.GRID)

    // 不插值：放大后每格是一块纯色，格子的交界正好在两个圆点之间，被遮罩盖住
    private val blockPaint = Paint().apply { isFilterBitmap = false }

    /** 转场时整页在缩放，圆点的边要插值才不毛糙。 */
    private val overlayPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

    /** 点距、中心或底色变了才重画。 */
    fun place(pitch: Float, cx: Float, cy: Float, bgArgb: Int) {
        if (pitch <= 0 || pitch == this.pitch && cx == this.cx && cy == this.cy && bgArgb == this.bgArgb) return
        this.pitch = pitch
        this.cx = cx
        this.cy = cy
        this.bgArgb = bgArgb
        val half = DotCodeLayout.HALF * pitch
        bounds.set(floor(cx - half), floor(cy - half), ceil(cx + half), ceil(cy + half))
        val block = DotCodeLayout.GRID / 2f * pitch
        grid.set(cx - block, cy - block, cx + block, cy + block)

        overlay = picture { canvas ->
            // 填满面板底色，挖出数据圆孔露出底下的色块，再把边框圆点直接画在同一张图上
            canvas.drawColor(bgArgb)
            for (cell in layout.cellX.indices) {
                canvas.drawCircle(cx + layout.centerX(cell) * pitch, cy + layout.centerY(cell) * pitch, DotCodeLayout.DOT_RADIUS * pitch, clearPaint)
            }
            val ink = dot(DotCodeLayout.INK)
            val white = dot(DotCodeLayout.WHITE)
            for (i in layout.borderX.indices) {
                val paint = if (layout.borderDark[i]) ink else white
                canvas.drawCircle(cx + layout.borderX[i] * pitch, cy + layout.borderY[i] * pitch, DotCodeLayout.BORDER_DOT_RADIUS * pitch, paint)
            }
        }
    }

    /** 换成这一帧：每格一个像素的小图，没有格子的地方透明。每帧新建一张：上一张可能还在渲染线程上用。 */
    fun show(colors: ByteArray) {
        for (cell in colors.indices) {
            pixels[layout.cellY[cell] * DotCodeLayout.GRID + layout.cellX[cell]] = OPAQUE or DotCodeLayout.palette[colors[cell].toInt()]
        }
        blocks = Bitmap.createBitmap(pixels, DotCodeLayout.GRID, DotCodeLayout.GRID, Bitmap.Config.ARGB_8888)
    }

    fun draw(canvas: Canvas) {
        val blocks = blocks ?: return
        val overlay = overlay ?: return
        canvas.drawBitmap(blocks, null, grid, blockPaint)
        canvas.drawBitmap(overlay, bounds.left, bounds.top, overlayPaint)
    }

    /** 画一张和 [bounds] 一样大的图，坐标和外面一致。遮罩也用四通道的：只有透明度的图不是到处都能拿来裁。 */
    private inline fun picture(paint: (Canvas) -> Unit): Bitmap {
        val bitmap = createBitmap(bounds.width().toInt(), bounds.height().toInt())
        val canvas = Canvas(bitmap)
        canvas.translate(-bounds.left, -bounds.top)
        paint(canvas)
        return bitmap
    }

    private fun dot(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = OPAQUE or DotCodeLayout.palette[color] }

    private companion object {
        const val OPAQUE = 0xFF shl 24
    }
}
