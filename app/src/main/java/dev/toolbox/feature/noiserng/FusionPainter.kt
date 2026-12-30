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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import kotlin.math.abs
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

/** 两边的 14 个源：名字和噪声格。[system] 是系统随机数有多浓，0..1。 */
internal fun DrawScope.drawLanes(geometry: FusionGeometry, palette: FusionPalette, system: Float, flow: NoiseFlow, lanes: List<LaneLook>) {
    flow.frame
    lanes.forEachIndexed { i, look -> drawLane(geometry, palette, flow, i, look, if (i == NoiseFlow.SYSTEM) 0.45f + 0.55f * system else 1f) }
}

private fun DrawScope.drawLane(g: FusionGeometry, palette: FusionPalette, flow: NoiseFlow, lane: Int, look: LaneLook, level: Float) {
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
                bit == true || lane == NoiseFlow.SYSTEM -> 1f
                else -> 0.75f
            }
            drawRoundRect(color, at, Size(size, size), corner, alpha = strength * level * if (look.strong) 1f else 0.55f)
        }
    }
}

/**
 * 画 256 格，画布正好是方格那么大。采集时是闪动的噪声；采完从上往下一行行停在 [bits] 上，
 * 最后翻成 [dots]，或者中间让出 [window] 行写字。没有结果时是空格子。
 *
 * @param bits 还没有结果时为 null。
 */
internal fun DrawScope.drawCells(
    palette: FusionPalette,
    player: FusionPlayer,
    flow: NoiseFlow,
    bits: Bits256?,
    dots: BooleanArray?,
    window: Int,
    pen: CellPen,
) {
    val level = player.strength
    val gather = if (player.step == FusionStep.GATHER) player.time.coerceIn(0f, 1f) else null
    // 采集一开始，上次的结果淡掉，噪声同时出来
    val noise = level * (gather ?: if (player.step == FusionStep.SETTLE) 1f else 0f)
    val result = level * (1 - (gather ?: 0f))
    // 停着的时候画的就是最后一刻
    val millis = if (player.step == FusionStep.SETTLE) (player.time - 1) * RowLock.MILLIS else RowLock.MILLIS.toFloat()
    if (noise > 0f) flow.frame
    val pitch = size.width / ResultDots.SIDE
    val cell = pitch * CELL_SHARE
    // 行锁定、缩放和让位只随行与时刻变化。每行只算一次，格子的顺序和时间点不变。
    val corner = 3.dp.toPx()
    val empty = if (player.step == FusionStep.SETTLE) 1 - level else 1 - noise - result
    for (row in 0 until ResultDots.SIDE) {
        val locked = RowLock.locked(row, millis)
        val loose = if (gather == null) noise * (1 - locked) else noise
        val y = (row + 0.5f) * pitch
        val showBits = bits != null && result > 0f && locked > 0f
        val alpha = if (showBits) result * RowLock.easeOut(locked) else 0f
        val side = if (showBits) cell * RowLock.size(locked) else 0f
        val textRow = dots == null && abs(row - (ResultDots.SIDE - 1) / 2f) * 2 < window
        val bitSide = if (showBits && textRow) side * (1 - RowLock.cleared(row, millis)) else side
        for (col in 0 until ResultDots.SIDE) {
            val k = row * ResultDots.SIDE + col
            val center = Offset((col + 0.5f) * pitch, y)
            if (empty > 0f) drawCell(pen, corner, Color.White, center, cell, EMPTY_ALPHA * empty)
            if (bits == null) {
                if (result > 0f) drawCell(pen, corner, Color.White, center, cell, EMPTY_ALPHA * result)
            } else if (showBits) {
                val bit = bits[k]
                if (dots != null) {
                    val shown = RowLock.shown(col, row, millis)
                    drawBit(pen, corner, palette, center, side, bit, landedAlpha(bit), dots[k], if (dots[k]) 1f else EMPTY_ALPHA, shown, alpha)
                } else {
                    drawCell(pen, corner, palette.of(bit), center, bitSide, alpha * landedAlpha(bit))
                }
            }
            if (loose > 0f) drawNoise(pen, corner, palette, flow.grid, k, center, cell * RowLock.NOISE_SIZE, loose)
        }
    }
}

/** 一格噪声：上一位退下去，下一位换上来。 */
private fun DrawScope.drawNoise(
    pen: CellPen,
    corner: Float,
    palette: FusionPalette,
    grid: NoiseGrid,
    k: Int,
    center: Offset,
    side: Float,
    alpha: Float,
) {
    val now = grid.now(k) ?: return drawCell(pen, corner, Color.White, center, side, EMPTY_ALPHA * alpha)
    val next = grid.next(k) ?: now
    drawBit(pen, corner, palette, center, side, now, noiseAlpha(now), next, noiseAlpha(next), grid.change(k), alpha)
}

/** 从一位换成另一位；两位一样时只画一次，不会在换到一半时变淡。 */
private fun DrawScope.drawBit(
    pen: CellPen,
    corner: Float,
    palette: FusionPalette,
    center: Offset,
    side: Float,
    from: Boolean,
    fromAlpha: Float,
    to: Boolean,
    toAlpha: Float,
    progress: Float,
    alpha: Float,
) {
    if (from == to) {
        drawCell(pen, corner, palette.of(to), center, side, alpha * (fromAlpha + (toAlpha - fromAlpha) * progress))
    } else {
        drawCell(pen, corner, palette.of(from), center, side, alpha * fromAlpha * (1 - progress))
        drawCell(pen, corner, palette.of(to), center, side, alpha * toAlpha * progress)
    }
}

private fun FusionPalette.of(bit: Boolean): Color = if (bit) this.bit else Color.White

private fun landedAlpha(bit: Boolean) = if (bit) 1f else 0.92f

private fun noiseAlpha(bit: Boolean) = if (bit) 0.55f else 0.7f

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

private fun DrawScope.drawCell(pen: CellPen, corner: Float, color: Color, center: Offset, side: Float, alpha: Float) {
    if (side <= 0f || alpha <= 0f) return
    val left = center.x - side / 2
    val top = center.y - side / 2
    val radius = min(corner, side / 2)
    drawContext.canvas.drawRoundRect(left, top, left + side, top + side, radius, radius, pen.fill(color, alpha.coerceAtMost(1f)))
}

/** 写成字的结果，格子让开以后出来；下次采集、换结果时淡掉。画在正中间。 */
internal fun DrawScope.drawWritten(text: TextLayoutResult, player: FusionPlayer, color: Color) {
    val shown = when (player.step) {
        FusionStep.GATHER -> 1 - player.time
        FusionStep.SETTLE -> RowLock.written((player.time - 1) * RowLock.MILLIS)
        null -> 1f
    }
    val alpha = (shown * player.strength).coerceIn(0f, 1f)
    if (alpha <= 0f) return
    // 只在出来时稍微放大，淡掉时大小不变
    val scale = if (player.step == FusionStep.SETTLE) 0.94f + 0.06f * shown else 1f
    scale(scale) { drawText(text, color, Offset((size.width - text.size.width) / 2f, (size.height - text.size.height) / 2f), alpha) }
}

/** 格子占格距的多少，其余是缝。 */
private const val CELL_SHARE = 11f / 13
private const val EMPTY_ALPHA = 0.28f
