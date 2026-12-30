package dev.toolbox.feature.noiserng

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 方格用的颜色，从分类色里调出来。[bit] 是 1 的格子，[deep] 是字和框。 */
@Immutable
internal class FusionPalette(val bit: Color, val deep: Color)

@Composable
internal fun rememberFusionPalette(): FusionPalette {
    val category = Category.OTHER.color
    return remember(category) {
        val c = category.container
        val deep = category.onContainerSecondary
        // 分类色叠自己三次变深，还是同一个紫；直接和深色混会发灰
        fun power(v: Float) = v * v * v * v
        FusionPalette(bit = lerp(Color(power(c.red), power(c.green), power(c.blue)), deep, 0.3f), deep = deep)
    }
}

/** 一个源在画面上的状态。 */
internal class LaneLook(val label: TextLayoutResult, val strong: Boolean, val active: Boolean)

/** 主读数区里各样东西的位置，画和点都按它。坐标是像素，原点在主读数区左上角。 */
internal class FusionGeometry(private val width: Float, private val dp: Float) {
    private val grid = GRID * dp
    private val left = (width - grid) / 2
    private val top = GRID_TOP * dp
    private val laneHeight = grid / ROWS

    fun isLeft(lane: Int) = lane < ROWS

    /** 源的名字和噪声格的中心。 */
    fun laneX(lane: Int): Float = if (isLeft(lane)) left / 2 + 1.5f * dp else width - left / 2 - 1.5f * dp

    fun laneY(lane: Int): Float = top + (lane % ROWS + 0.5f) * laneHeight

    /** 点到了第几个源；没点到为 null。 */
    fun laneAt(p: Offset): Int? {
        if (p.y < top || p.y >= top + grid || p.x in left..(left + grid)) return null
        val row = ((p.y - top) / laneHeight).toInt()
        return if (p.x < left) row else row + ROWS
    }

    companion object {
        /** 每边几个源。 */
        const val ROWS = 7

        /** 方格的边长，和离主读数区上沿多远（dp）。 */
        const val GRID = 232
        const val GRID_TOP = 20
    }
}

/** 两边的 14 个源：名字和噪声格。正在倒进去的那个流得最快。 */
internal fun DrawScope.drawLanes(geometry: FusionGeometry, palette: FusionPalette, player: FusionPlayer, flow: NoiseFlow, lanes: List<LaneLook>) {
    flow.frame
    val waiting = player.time <= 2f
    lanes.forEachIndexed { i, look -> drawLane(geometry, palette, flow, i, look, dim = i == NoiseFlow.SYSTEM && waiting) }
}

private fun DrawScope.drawLane(g: FusionGeometry, palette: FusionPalette, flow: NoiseFlow, lane: Int, look: LaneLook, dim: Boolean) {
    val x = g.laneX(lane)
    val y = g.laneY(lane)
    val alpha = when {
        !look.active -> 0.32f
        look.strong -> 1f
        else -> 0.72f
    }
    val label = look.label.size
    drawText(look.label, palette.deep, Offset(x - label.width / 2f, y - 6.dp.toPx() - label.height / 2f), alpha)
    val size = 8.dp.toPx()
    val step = 13.dp.toPx()
    val top = y + 2.5.dp.toPx()
    // 窗口正好三格宽，停着的时候格子居中，两边不露出半格
    val half = step * 1.5f
    val offset = flow.offset(lane)
    clipRect(x - half, top - 1.dp.toPx(), x + half, top + size + 1.dp.toPx()) {
        for (k in 0 until NoiseFlow.CELLS) {
            // 第 0 格从外侧进来，往方格那边走
            val along = -half + (k - 1 + offset) * step + (step - size) / 2
            val left = if (g.isLeft(lane)) x + along else x - along - size
            val corner = CornerRadius(2.4.dp.toPx())
            val at = Offset(left, top)
            val bit = flow.cell(lane, k)
            val color = if (bit == true && lane != NoiseFlow.SYSTEM) palette.bit else Color.White
            val strength = when {
                !look.active || bit == null && lane != NoiseFlow.SYSTEM -> 0.28f
                dim -> 0.45f
                bit == true || lane == NoiseFlow.SYSTEM -> 1f
                else -> 0.75f
            }
            drawRoundRect(color, at, Size(size, size), corner, alpha = strength * if (look.strong) 1f else 0.55f)
        }
    }
}

/**
 * 画密钥的 256 格，画布正好是方格那么大。每一格都是真的：依次倒进每个源以后的哈希、异或后的密钥，都按 [trace] 画；
 * 最后翻成 [dots]，或者中间让出 [window] 行写字。
 *
 * @param trace 密码、密钥模式和还没有结果时为 null。
 * @param secret 有结果但不能画出来：所有格子一个样，也不扫描。
 */
internal fun DrawScope.drawCells(
    palette: FusionPalette,
    player: FusionPlayer,
    trace: FusionTrace?,
    secret: Boolean,
    dots: BooleanArray?,
    window: Int,
    pen: CellPen,
) {
    val clearing = player.step == FusionStep.GATHER
    val clock = player.time
    // 采集时画的还是上次的结果，淡到全空
    val t = if (clearing) FusionPlayer.REST else clock
    val strength = if (clearing) (1 - clock).coerceIn(0f, 1f) else 1f
    val pitch = size.width / 16
    val cell = pitch * CELL_SHARE
    val corner = 3.dp.toPx()
    val scan = if (player.step == FusionStep.REDUCE && !secret && trace != null && t < 4f) (t - 3) * 16 else -1f
    val look = CellLook()
    for (k in 0 until ToeplitzHash.OUT_BITS) {
        val col = k % 16
        val row = k / 16
        val center = Offset((col + 0.5f) * pitch, (row + 0.5f) * pitch)
        if (strength < 1f) drawCell(pen, corner, Color.White, center, cell, cell, EMPTY_ALPHA * (1 - strength))
        if (strength <= 0f) continue
        when {
            secret -> look.set(true, 1f, (t - 1).coerceIn(0f, 1f))
            trace == null || t <= 1f -> look.set(false, 1f, 0f)
            t < 2f -> look.compress(trace, k, col, row, t - 1)
            t < 3f -> look.turn(trace.hash[k], trace.key[k], ((t - 2) - corner(col, row) * 0.6f) / 0.4f)
            else -> look.set(trace.key[k], 1f, 1f)
        }
        var side = cell
        if (t > 4f) {
            // 从中心往外翻
            if (dots != null && look.written > 0f) look.show(dots[k], ((t - 4) - hypot(col - 7.5f, row - 7.5f) / 10.6f * 0.45f) / 0.5f)
            val away = abs(row - 7.5f) * 2
            if (away < window) {
                side *= 1 - (((t - 4) - away / 16 * 0.3f) / 0.4f).coerceIn(0f, 1f)
                if (side <= 0f) continue
            }
        }
        if (scan >= 0) {
            val near = abs(row + 0.5f - scan)
            if (near < 1) side += 1.6.dp.toPx() * (1 - near)
        }
        val alpha = when {
            look.written < 0.02f -> EMPTY_ALPHA
            secret -> 0.55f * look.written + EMPTY_ALPHA * (1 - look.written)
            // 还没读到的行淡一些
            scan >= 0 && row > scan -> 0.45f
            look.bit -> 1f
            else -> 0.92f
        }
        drawCell(pen, corner, if (look.written >= 0.02f && look.bit) palette.bit else Color.White, center, side * max(0.08f, look.width), side, alpha * strength)
    }
    if (scan >= 0) {
        val row = min(15, floor(scan).toInt())
        drawRoundRect(
            palette.deep,
            Offset(-3.dp.toPx(), row * pitch - 1.dp.toPx()),
            Size(size.width + 6.dp.toPx(), pitch + 2.dp.toPx()),
            CornerRadius(5.dp.toPx()),
            style = Stroke(2.dp.toPx()),
        )
    }
}

/** 只用于本页方格，颜色或透明度变化时才需要更新画笔。 */
internal class CellPen {
    private val paint = Paint()
    private var previous = Color.Unspecified
    private var opacity = 0f

    fun fill(color: Color, alpha: Float): Paint {
        if (color != previous || alpha != opacity) {
            paint.color = if (alpha == 1f) color else color.copy(alpha = color.alpha * alpha)
            previous = color
            opacity = alpha
        }
        return paint
    }
}

/** 整格只填色。同一支画笔不参与文字和扫描框，不必为每个格子反复重设画笔样式。 */
private fun DrawScope.drawCell(
    pen: CellPen,
    corner: Float,
    color: Color,
    center: Offset,
    width: Float,
    height: Float,
    alpha: Float,
) {
    val left = center.x - width / 2
    val top = center.y - height / 2
    val radius = min(corner, min(width, height) / 2)
    drawContext.canvas.drawRoundRect(left, top, left + width, top + height, radius, radius, pen.fill(color, alpha))
}

/** 写成字的结果有多显眼：窗口开了一半才浮出来，下次采集时淡掉。 */
internal fun textAlpha(player: FusionPlayer): Float = when {
    player.step == FusionStep.GATHER -> 1 - player.time
    else -> (player.time - 4.4f) / 0.5f
}.coerceIn(0f, 1f)

/** 一格此刻的样子：哪一位、翻到一半时有多宽、写进去了没有。 */
private class CellLook {
    var bit = false
    var width = 1f
    var written = 0f

    fun set(bit: Boolean, width: Float, written: Float) {
        this.bit = bit
        this.width = width
        this.written = written
    }

    /** 从 [from] 翻到 [to]，相同就不动。 */
    fun turn(from: Boolean, to: Boolean, progress: Float) {
        val f = progress.coerceIn(0f, 1f)
        if (from == to) set(to, 1f, 1f) else set(if (f < 0.5f) from else to, flipWidth(f), 1f)
    }

    /** 翻成结果：亮的格子是 1，其余的像没写过。 */
    fun show(lit: Boolean, progress: Float) {
        val f = progress.coerceIn(0f, 1f)
        width = flipWidth(f)
        if (f < 0.5f) return
        bit = lit
        written = if (lit) 1f else 0f
    }

    /** 压缩：13 个源依次倒进来，从它所在的那一侧往外翻。 */
    fun compress(trace: FusionTrace, k: Int, col: Int, row: Int, progress: Float) {
        val p = progress * SOURCES
        val source = min(LAST_SOURCE, floor(p).toInt())
        val fromLeft = source < FusionGeometry.ROWS
        val y = (source % FusionGeometry.ROWS + 0.5f) * 16 / FusionGeometry.ROWS
        val order = (hypot((if (fromLeft) col else 15 - col).toFloat(), (row - y) * 0.8f) / 18).coerceIn(0f, 1f)
        val f = ((p - source - order * 0.45f) / 0.55f).coerceIn(0f, 1f)
        turn(trace.stages[source][k], trace.stages[source + 1][k], f)
        if (source == 0) written = f
    }
}

/** 压缩时正在倒进去的是第几个源。 */
internal fun pouringSource(time: Float): Int = floor((time - 1) * SOURCES).toInt().coerceIn(0, LAST_SOURCE)

/** 离右下角（系统随机数那边）多远，0..1。 */
private fun corner(col: Int, row: Int): Float = (hypot(15f - col, 15f - row) / 21.3f).coerceIn(0f, 1f)

/** 翻转前后都是原宽，只为中间的帧算余弦。 */
private fun flipWidth(t: Float): Float =
    if (t == 0f || t == 1f) 1f else abs(cos(PI.toFloat() * t))

private val SOURCES = NoiseSource.entries.size
private val LAST_SOURCE = SOURCES - 1

/** 格子占格距的多少，其余是缝。 */
private const val CELL_SHARE = 11f / 13
private const val EMPTY_ALPHA = 0.28f
