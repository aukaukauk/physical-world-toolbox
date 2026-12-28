package dev.toolbox.feature.qrtransfer

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 彩点码的版式：72 × 72 的圆点方阵，四角顺着圆角收掉，外面一圈深色小点当边框。画码和读码共用这一份。
 *
 * 坐标以码的中心为原点、以相邻两点的间距为 1，x 向右、y 向下。
 * 改这里的任何常量都等于改协议，两端要一起换。
 */
object DotCodeLayout {
    const val GRID = 72

    /** 边框外沿到中心的距离，也就是整个码边长的一半。 */
    const val HALF = GRID / 2f + 1.2f

    /** 数据点、边框点的半径。 */
    const val DOT_RADIUS = 0.42f
    const val BORDER_DOT_RADIUS = 0.45f

    /** 码外面至少要留多宽的纯底色，读码靠它认出边框在哪里结束。 */
    const val QUIET = 3f

    private const val CORNER = HALF * 0.30f

    /** 边框点圆心所在的圆角方形：半边长和圆角半径。 */
    const val BORDER_HALF = HALF - 0.5f
    const val BORDER_CORNER = CORNER - 0.5f

    /** 每个点 8 种颜色，下标就是它代表的 3 位。 */
    val palette: IntArray = intArrayOf(
        0x2A1F4D, 0xFFFDF8, 0xC4262E, 0xFF8A3D, 0xFFD84A, 0x8E2C8F, 0xF48FB8, 0x2E8C8A,
    )
    const val GROUND = 0xE8D397
    const val COLORS = 8
    const val INK = 0
    const val WHITE = 1

    /** 留下来的格子，按行排；[cellX]、[cellY] 是第几列第几行。 */
    val cellX: IntArray
    val cellY: IntArray

    /** (列, 行) → 格子序号，被圆角收掉的是 -1。 */
    private val index = IntArray(GRID * GRID) { -1 }

    /** 校色点：颜色固定的格子，以及它们的颜色。 */
    val pilots: IntArray
    val pilotColors: IntArray

    /** 装数据的格子。相邻四个凑成一个 12 位符号，一处污损只坏少数几个符号。 */
    val dataCells: IntArray

    /** 每个数据格子固定叠加的一个数，免得整片同色。 */
    val mask: IntArray

    /** 边框点的圆心，从上边正中起顺时针；[borderDark] 为 false 的是缺口，用来认方向。 */
    val borderX: FloatArray
    val borderY: FloatArray
    val borderDark: BooleanArray

    init {
        val xs = ArrayList<Int>()
        val ys = ArrayList<Int>()
        val k = CORNER - (HALF - GRID / 2f)
        val keep = (k - 0.4f) * (k - 0.4f)
        for (y in 0 until GRID) for (x in 0 until GRID) {
            val dx = k - minOf(x + 0.5f, GRID - x - 0.5f)
            val dy = k - minOf(y + 0.5f, GRID - y - 0.5f)
            if (dx > 0 && dy > 0 && dx * dx + dy * dy > keep) continue
            index[y * GRID + x] = xs.size
            xs += x
            ys += y
        }
        cellX = xs.toIntArray()
        cellY = ys.toIntArray()

        pilots = cellX.indices.filter { cellX[it] % 4 == 1 && cellY[it] % 4 == 1 }.toIntArray()
        pilotColors = IntArray(pilots.size) { it % COLORS }
        for (i in pilotColors.size - 1 downTo 1) {
            val j = noise(PILOT_SEED, i, i + 1)
            pilotColors[i] = pilotColors[j].also { pilotColors[j] = pilotColors[i] }
        }

        val data = ArrayList<Int>()
        for (y in 0 until GRID step 2) for (x in 0 until GRID) for (row in y..y + 1) {
            val cell = index[row * GRID + x]
            if (cell >= 0 && !(x % 4 == 1 && row % 4 == 1)) data += cell
        }
        dataCells = data.toIntArray()
        mask = IntArray(dataCells.size) { noise(MASK_SEED, it, COLORS) }

        val side = 2 * (BORDER_HALF - BORDER_CORNER)
        val arc = PI.toFloat() / 2 * BORDER_CORNER
        val total = 4 * (side + arc)
        val count = (total / 4).roundToInt() * 4
        borderX = FloatArray(count)
        borderY = FloatArray(count)
        for (i in 0 until count) {
            var s = i * total / count + side / 2
            val turn = (s / (side + arc)).toInt()
            s -= turn * (side + arc)
            val x: Float
            val y: Float
            if (s <= side) {
                x = -side / 2 + s
                y = -BORDER_HALF
            } else {
                val a = (s - side) / BORDER_CORNER
                x = side / 2 + BORDER_CORNER * sin(a)
                y = -side / 2 - BORDER_CORNER * cos(a)
            }
            when (turn % 4) {
                0 -> { borderX[i] = x; borderY[i] = y }
                1 -> { borderX[i] = -y; borderY[i] = x }
                2 -> { borderX[i] = -x; borderY[i] = -y }
                else -> { borderX[i] = y; borderY[i] = -x }
            }
        }
        val quarter = count / 4
        borderDark = BooleanArray(count) { it % quarter >= (if (it < quarter) 3 else 1) }
    }

    /** 格子序号；不在码里的返回 -1。 */
    fun cellAt(x: Int, y: Int): Int = if (x in 0 until GRID && y in 0 until GRID) index[y * GRID + x] else -1

    fun centerX(cell: Int): Float = cellX[cell] + 0.5f - GRID / 2f
    fun centerY(cell: Int): Float = cellY[cell] + 0.5f - GRID / 2f

    private const val PILOT_SEED = 0x51L
    private const val MASK_SEED = 0x7DL

    /** 0 until [bound] 的固定伪随机数，两端逐位一致。 */
    private fun noise(seed: Long, i: Int, bound: Int): Int =
        java.lang.Long.remainderUnsigned(FountainCoefficients.mix((seed shl 32) + (i + 1) * FountainCoefficients.GOLDEN), bound.toLong()).toInt()
}
