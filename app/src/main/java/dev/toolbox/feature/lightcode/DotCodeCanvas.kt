package dev.toolbox.feature.lightcode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.createBitmap
import dev.toolbox.ui.components.liveDrawWithCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    val bgArgb = background.toArgb()
    val dots = remember { DotPainter() }
    // 遮罩要画五千多个圆，占几十毫秒，放在后台画，不挡页面展开；这时码还被卡片的底色盖着，看不出来
    var place by remember { mutableStateOf<DotPlace?>(null) }
    var overlay by remember(bgArgb) { mutableStateOf<DotOverlay?>(null) }
    val density = LocalDensity.current
    val inspecting = LocalInspectionMode.current
    LaunchedEffect(bgArgb, place) {
        val at = place ?: return@LaunchedEffect
        if (overlay?.place != at) overlay = withContext(Dispatchers.Default) { DotOverlay(at, bgArgb) }
    }
    Spacer(
        modifier
            .semantics { this.contentDescription = contentDescription }
            .onSizeChanged {
                val at = with(density) { dotPlace(Size(it.width.toFloat(), it.height.toFloat()), margin.toPx()) }
                place = at
                // 预览只画一遍，等不到后台
                if (inspecting && at != null) overlay = DotOverlay(at, bgArgb)
            }
            .liveDrawWithCache {
                colors()?.let(dots::show)
                onDrawBehind { overlay?.let { drawIntoCanvas { canvas -> dots.draw(canvas.nativeCanvas, it) } } }
            },
    )
}

/** 码画在哪：点距和中心（像素）。没地方时为 null。 */
private data class DotPlace(val pitch: Float, val cx: Float, val cy: Float)

private fun dotPlace(size: Size, margin: Float): DotPlace? {
    val side = size.minDimension
    val code = 2 * DotCodeLayout.HALF
    val pitch = minOf(side / code, (side + 2 * margin) / (code + 2 * QUIET_DRAWN))
    return if (pitch > 0f) DotPlace(pitch, size.width / 2, size.height / 2) else null
}

/** 实际留的底色比读码要求的宽一点。 */
private const val QUIET_DRAWN = DotCodeLayout.QUIET + 0.4f

/** 和内容无关的部分：底色圆孔遮罩和边框合在一张图里，大小或底色变了才重画。可以在后台线程上建，建好就不再变。 */
private class DotOverlay(val place: DotPlace, bgArgb: Int) {
    /** 整个码占的地方，左上角落在整像素上；[grid] 是其中的方阵。 */
    val bounds: RectF
    val grid: RectF
    val picture: Bitmap

    init {
        val (pitch, cx, cy) = place
        val half = DotCodeLayout.HALF * pitch
        bounds = RectF(floor(cx - half), floor(cy - half), ceil(cx + half), ceil(cy + half))
        val block = DotCodeLayout.GRID / 2f * pitch
        grid = RectF(cx - block, cy - block, cx + block, cy + block)
        // 遮罩也用四通道的：只有透明度的图不是到处都能拿来裁
        picture = createBitmap(bounds.width().toInt(), bounds.height().toInt())
        val canvas = Canvas(picture)
        canvas.translate(-bounds.left, -bounds.top)
        // 填满面板底色，挖出数据圆孔露出底下的色块，再把边框圆点直接画在同一张图上
        canvas.drawColor(bgArgb)
        val layout = DotCodeLayout
        val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        for (cell in layout.cellX.indices) {
            canvas.drawCircle(cx + layout.centerX(cell) * pitch, cy + layout.centerY(cell) * pitch, DotCodeLayout.DOT_RADIUS * pitch, clear)
        }
        val ink = dot(DotCodeLayout.INK)
        val white = dot(DotCodeLayout.WHITE)
        for (i in layout.borderX.indices) {
            val paint = if (layout.borderDark[i]) ink else white
            canvas.drawCircle(cx + layout.borderX[i] * pitch, cy + layout.borderY[i] * pitch, DotCodeLayout.BORDER_DOT_RADIUS * pitch, paint)
        }
        // 现在就准备好给显卡用的那份，第一次画时不用等
        picture.prepareToDraw()
    }

    private fun dot(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = OPAQUE or DotCodeLayout.palette[color] }
}

private const val OPAQUE = 0xFF shl 24

/** 会变的部分：每一帧码的颜色。 */
private class DotPainter {
    private val layout = DotCodeLayout
    private var blocks: Bitmap? = null

    // 不插值：放大后每格是一块纯色，格子的交界正好在两个圆点之间，被遮罩盖住
    private val blockPaint = Paint().apply { isFilterBitmap = false }

    /** 转场时整页在缩放，圆点的边要插值才不毛糙。 */
    private val overlayPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** 换成这一帧：每格一个像素的小图，没有格子的地方透明。每帧新建一张：上一张可能还在渲染线程上用。 */
    fun show(colors: ByteArray) {
        val pixels = IntArray(DotCodeLayout.GRID * DotCodeLayout.GRID)
        for (cell in colors.indices) {
            pixels[layout.cellY[cell] * DotCodeLayout.GRID + layout.cellX[cell]] = OPAQUE or DotCodeLayout.palette[colors[cell].toInt()]
        }
        blocks = Bitmap.createBitmap(pixels, DotCodeLayout.GRID, DotCodeLayout.GRID, Bitmap.Config.ARGB_8888)
    }

    fun draw(canvas: Canvas, overlay: DotOverlay) {
        val blocks = blocks ?: return
        canvas.drawBitmap(blocks, null, overlay.grid, blockPaint)
        canvas.drawBitmap(overlay.picture, overlay.bounds.left, overlay.bounds.top, overlayPaint)
    }
}
