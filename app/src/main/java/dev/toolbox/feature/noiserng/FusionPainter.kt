package dev.toolbox.feature.noiserng

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
    // 系统随机数到「混入」才用上，之前淡着
    val system = when {
        player.step == FusionStep.GATHER -> 1 - player.time
        player.time < 2f -> 0f
        else -> (player.time - 2) / 0.25f
    }.coerceIn(0f, 1f)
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
 * 画密钥的 256 格，画布正好是方格那么大。先后是：倒进各个源（[waves]）、异或上系统随机数、逐行取余，
 * 最后翻成 [dots]，或者中间让出 [window] 行写字。没有结果、正在采集时是空格子，采集时有光从两边往里走。
 *
 * @param trace 还没有结果时为 null，和 [waves] 一起。
 */
internal fun DrawScope.drawCells(
    palette: FusionPalette,
    player: FusionPlayer,
    flow: NoiseFlow,
    trace: FusionTrace?,
    waves: FusionWaves?,
    dots: BooleanArray?,
    window: Int,
) {
    val gathering = player.step == FusionStep.GATHER
    val clock = player.time
    // 采集时画的还是上次的结果，淡到全空
    val t = if (gathering) FusionPlayer.REST else clock
    val strength = player.strength * if (gathering) (1 - clock).coerceIn(0f, 1f) else 1f
    val glow = when {
        gathering -> clock * player.strength
        clock < 2f -> 1 - (clock - 1) / 0.2f
        else -> 0f
    }.coerceIn(0f, 1f)
    if (glow > 0f) flow.frame
    val pitch = size.width / 16
    val cell = pitch * CELL_SHARE
    val reading = if (player.step == FusionStep.REDUCE && t < 4f) t - 3 else -1f
    // 读到第几行，两头都从画面外进出；框和变淡的行在开头、结尾慢慢来
    val scan = reading * 17 - 0.5f
    val scanLevel = if (reading < 0) 0f else min(smooth(reading / 0.15f), smooth((1 - reading) / 0.12f))
    val look = CellLook()
    for (k in 0 until ToeplitzHash.OUT_BITS) {
        val col = k % 16
        val row = k / 16
        val center = Offset((col + 0.5f) * pitch, (row + 0.5f) * pitch)
        val empty = EMPTY_ALPHA + if (glow > 0f) glow * gatherGlow(col, row, flow.seconds) else 0f
        if (strength < 1f) drawCell(Color.White, center, cell, cell, empty * (1 - strength))
        if (strength <= 0f) continue
        when {
            trace == null || waves == null || t <= 1f -> look.set(false, written = 0f)
            t < 2f -> waves.read(k, t - 1, look)
            t < 3f -> look.turn(trace.hash[k], trace.key[k], ((t - 2) - corner(col, row) * 0.6f) / 0.4f)
            else -> look.set(trace.key[k])
        }
        var side = cell * (1 - 0.22f * look.dip)
        if (t > 4f) {
            // 从中心往外翻
            if (dots != null && look.written > 0f) look.show(dots[k], ((t - 4) - hypot(col - 7.5f, row - 7.5f) / 10.6f * 0.45f) / 0.5f)
            val away = abs(row - 7.5f) * 2
            if (away < window) {
                side *= 1 - smooth(((t - 4) - away / 16 * 0.3f) / 0.4f)
                if (side <= 0f) continue
            }
        }
        var alpha = empty + ((if (look.bit) 1f else 0.92f) - empty) * look.written
        if (scanLevel > 0f) {
            side += 1.6.dp.toPx() * scanLevel * (1 - abs(row - scan)).coerceAtLeast(0f)
            // 还没读到的行淡一些
            alpha *= 1 - 0.5f * scanLevel * (row - scan).coerceIn(0f, 1f)
        }
        drawCell(if (look.bit) palette.bit else Color.White, center, side * max(0.08f, look.width), side, alpha * strength)
    }
    if (scanLevel > 0f) {
        drawRoundRect(
            palette.deep,
            Offset(-3.dp.toPx(), scan.coerceIn(0f, 15f) * pitch - 1.dp.toPx()),
            Size(size.width + 6.dp.toPx(), pitch + 2.dp.toPx()),
            CornerRadius(5.dp.toPx()),
            alpha = scanLevel * strength,
            style = Stroke(2.dp.toPx()),
        )
    }
}

/** 采集时空格子上往里走的光：两边同时进来，在中间碰上。 */
private fun gatherGlow(col: Int, row: Int, seconds: Float): Float {
    if (seconds <= 0f) return 0f
    val inward = min(col, 15 - col) + abs(row - 7.5f) * 0.25f
    val wave = cos(2 * PI.toFloat() * (seconds * 1.2f - inward / 11f)).coerceAtLeast(0f)
    return 0.4f * wave * wave
}

private fun smooth(x: Float): Float = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

private fun DrawScope.drawCell(color: Color, center: Offset, width: Float, height: Float, alpha: Float) = drawRoundRect(
    color = color,
    topLeft = Offset(center.x - width / 2, center.y - height / 2),
    size = Size(width, height),
    cornerRadius = CornerRadius(min(3.dp.toPx(), min(width, height) / 2)),
    alpha = alpha,
)

/** 写成字的结果，一个字一个字地出来，和取余的先后一样；下次采集、换结果时整个淡掉。画在正中间。 */
internal fun DrawScope.drawWritten(text: TextLayoutResult, player: FusionPlayer, color: Color) {
    val at = Offset((size.width - text.size.width) / 2f, (size.height - text.size.height) / 2f)
    if (player.step == FusionStep.GATHER) {
        drawText(text, color, at, ((1 - player.time) * player.strength).coerceIn(0f, 1f))
        return
    }
    val time = player.time
    if (time <= TEXT_FROM) return
    if (time >= FusionPlayer.REST) {
        drawText(text, color, at, player.strength)
        return
    }
    val count = text.layoutInput.text.length
    for (i in 0 until count) {
        val alpha = smooth((time - TEXT_FROM - i.toFloat() / count * TEXT_SPREAD) / (1 - (TEXT_FROM - 4) - TEXT_SPREAD))
        if (alpha <= 0f) break
        val box = text.getBoundingBox(i)
        if (box.width <= 0f) continue
        clipRect(at.x + box.left, at.y + box.top, at.x + box.right, at.y + box.bottom) { drawText(text, color, at, alpha * player.strength) }
    }
}

/** 离右下角（系统随机数那边）多远，0..1。 */
private fun corner(col: Int, row: Int): Float = (hypot(15f - col, 15f - row) / 21.3f).coerceIn(0f, 1f)

/** 格子占格距的多少，其余是缝。 */
private const val CELL_SHARE = 11f / 13
private const val EMPTY_ALPHA = 0.28f

/** 窗口开了一半，第一个字才出来；到最后一个字一共错开多久。 */
private const val TEXT_FROM = 4.3f
private const val TEXT_SPREAD = 0.42f
