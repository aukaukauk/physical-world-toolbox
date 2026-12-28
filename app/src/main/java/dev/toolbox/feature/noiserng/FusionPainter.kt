package dev.toolbox.feature.noiserng

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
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
import kotlin.math.sin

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
internal class LaneLook(val label: TextLayoutResult, val strong: Boolean, val active: Boolean, val captured: Boolean)

/** 主读数区里各样东西的位置，画和点都按它。坐标是像素，原点在画布左上角。 */
internal class FusionGeometry(private val width: Float, private val dp: Float) {
    val pitch = 13 * dp
    val cell = 11 * dp
    val grid = 16 * pitch
    val left = (width - grid) / 2
    val top = GRID_TOP * dp
    private val laneHeight = grid / ROWS

    fun isLeft(lane: Int) = lane < ROWS

    /** 源的名字和噪声格的中心。 */
    fun laneX(lane: Int): Float = if (isLeft(lane)) left / 2 + 3 * dp else width - left / 2 - 3 * dp

    fun laneY(lane: Int): Float = top + (lane % ROWS + 0.5f) * laneHeight

    fun onGrid(p: Offset): Boolean = p.x in left..(left + grid) && p.y in top..(top + grid)

    /** 点到了第几个源；没点到为 null。 */
    fun laneAt(p: Offset): Int? {
        if (p.y < top || p.y >= top + grid || onGrid(p)) return null
        val row = ((p.y - top) / laneHeight).toInt()
        return if (p.x < left) row else row + ROWS
    }

    companion object {
        /** 每边几个源。 */
        const val ROWS = 7

        /** 方格离主读数区上沿多远（dp）。 */
        const val GRID_TOP = 128
    }
}

/**
 * 画中间的 256 格密钥和两边的源。每一格都是真的：依次倒进每个源以后的哈希、异或后的密钥，都按 [trace] 画。
 *
 * @param trace 密码、密钥模式和还没有结果时为 null。
 * @param secret 有结果但不能画出来：所有格子一个样，也不扫描。
 */
internal fun DrawScope.drawFusion(
    geometry: FusionGeometry,
    palette: FusionPalette,
    player: FusionPlayer,
    flow: NoiseFlow,
    lanes: List<LaneLook>,
    trace: FusionTrace?,
    secret: Boolean,
) {
    val t = player.time
    flow.frame
    val pouring = if (player.step == FusionStep.COMPRESS) pouringSource(t) else -1
    lanes.forEachIndexed { i, look -> drawLane(geometry, palette, flow, i, look, dim = i == NoiseFlow.SYSTEM && t <= 2f && trace != null) }
    drawPouring(geometry, palette, lanes, t, pouring, mixing = player.step == FusionStep.MIX)
    drawCells(geometry, palette, player, t, trace, secret)
    if (player.step == FusionStep.REDUCE && !secret && trace != null && t < FusionPlayer.REST) {
        val row = min(15, floor((t - 3) * 16).toInt())
        drawRoundRect(
            palette.deep,
            Offset(geometry.left - 3.dp.toPx(), geometry.top + row * geometry.pitch - 1.dp.toPx()),
            Size(geometry.grid + 6.dp.toPx(), geometry.pitch + 2.dp.toPx()),
            CornerRadius(5.dp.toPx()),
            style = Stroke(2.dp.toPx()),
        )
    }
}

private fun DrawScope.drawLane(g: FusionGeometry, palette: FusionPalette, flow: NoiseFlow, lane: Int, look: LaneLook, dim: Boolean) {
    val x = g.laneX(lane)
    val y = g.laneY(lane)
    val alpha = when {
        look.captured -> 0.45f
        !look.active -> 0.32f
        look.strong -> 1f
        else -> 0.72f
    }
    val label = look.label.size
    drawText(look.label, palette.deep, Offset(x - label.width / 2f, y - 6.dp.toPx() - label.height / 2f), alpha)
    val size = 8.dp.toPx()
    val step = g.pitch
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
            if (look.captured) {
                drawRoundRect(palette.deep, at, Size(size, size), corner, Stroke(1.dp.toPx()), alpha = 0.4f)
                continue
            }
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
    if (look.captured) {
        val reach = 15.dp.toPx()
        val line = y - 6.dp.toPx()
        drawLine(palette.deep, Offset(x - reach, line), Offset(x + reach, line), 1.6.dp.toPx(), StrokeCap.Round)
    }
}

/** 正在倒进去的那个源和方格之间的一小段连线。 */
private fun DrawScope.drawPouring(g: FusionGeometry, palette: FusionPalette, lanes: List<LaneLook>, t: Float, pouring: Int, mixing: Boolean) {
    val lane = if (mixing) NoiseFlow.SYSTEM else pouring
    if (lane < 0 || !lanes[lane].active) return
    val f = if (mixing) t - 2 else ((t - 1) * SOURCES) % 1f
    val x = g.laneX(lane)
    val y = g.laneY(lane) + 6.5.dp.toPx()
    val gap = 21.dp.toPx()
    val edge = 3.dp.toPx()
    val (from, to) = if (g.isLeft(lane)) x + gap to g.left - edge else x - gap to g.left + g.grid + edge
    if (abs(to - from) < 1f) return
    drawLine(palette.bit, Offset(from, y), Offset(to, y), 2.dp.toPx(), StrokeCap.Round, alpha = bump(f))
}

private fun DrawScope.drawCells(g: FusionGeometry, palette: FusionPalette, player: FusionPlayer, t: Float, trace: FusionTrace?, secret: Boolean) {
    val scan = if (player.step == FusionStep.REDUCE && !secret && t < FusionPlayer.REST) (t - 3) * 16 else -1f
    val look = CellLook()
    val flipped = player.flip?.let { trace?.flips?.getOrNull(it) }
    for (k in 0 until ToeplitzHash.OUT_BITS) {
        val col = k % 16
        val row = k / 16
        when {
            secret -> look.set(true, 1f, if (t <= 1f) 0f else if (t < 2f) t - 1 else 1f)
            trace == null || t <= 1f -> look.set(false, 1f, 0f)
            t < 2f -> look.compress(trace, k, col, row, t - 1)
            t < 3f -> look.turn(trace.hash[k], trace.key[k], ((t - 2) - corner(col, row) * 0.6f) / 0.4f)
            flipped != null -> look.turn(trace.key[k], trace.key[k] != flipped[k], (player.flipProgress - corner(col, row) * 0.6f) / 0.4f)
            else -> look.set(trace.key[k], 1f, 1f)
        }
        var side = g.cell
        if (scan >= 0) {
            val near = abs(row + 0.5f - scan)
            if (near < 1) side += 1.6.dp.toPx() * (1 - near)
        }
        val width = side * max(0.08f, look.width)
        val center = Offset(g.left + (col + 0.5f) * g.pitch, g.top + (row + 0.5f) * g.pitch)
        val alpha = when {
            look.written < 0.02f -> 0.28f
            secret -> 0.55f * look.written + 0.28f * (1 - look.written)
            // 还没读到的行淡一些
            scan >= 0 && row > scan -> 0.45f
            look.bit -> 1f
            else -> 0.92f
        }
        drawRoundRect(
            color = if (look.written >= 0.02f && look.bit) palette.bit else Color.White,
            topLeft = Offset(center.x - width / 2, center.y - side / 2),
            size = Size(width, side),
            cornerRadius = CornerRadius(min(3.dp.toPx(), width / 2)),
            alpha = alpha,
        )
    }
}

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
        if (from == to) set(to, 1f, 1f) else set(if (f < 0.5f) from else to, abs(cos(PI.toFloat() * f)), 1f)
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

private fun bump(f: Float): Float = sin(PI.toFloat() * f.coerceIn(0f, 1f))

private val SOURCES = NoiseSource.entries.size
private val LAST_SOURCE = SOURCES - 1
