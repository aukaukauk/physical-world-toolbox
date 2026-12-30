package dev.toolbox.feature.noiserng

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 「逐行落定」的时间表：噪声从上往下一行行停住，停住就不再变；快停完时从中间翻成结果，或者让出中间几行写字。
 *
 * 时间都是从数据采完算起的毫秒，进度都是 0 到 1。纯函数，单元测试覆盖。
 */
internal object RowLock {
    /** 整段多长。 */
    const val MILLIS = 1_050

    private const val SIDE = ResultDots.SIDE

    /** 相邻两行隔多久停、一行停住用多久。 */
    private const val ROW_STEP = 42f
    private const val ROW_MILLIS = 130f

    /** 结果从中间往外翻：什么时候起、传到最外面要多久、一格翻多久。 */
    private const val DOTS_FROM = 700f
    private const val DOTS_TRAVEL = 130f
    private const val DOTS_MILLIS = 200f
    private const val FARTHEST = 10.6f

    /** 让出中间几行：什么时候起、往外每行晚多少、一行收多久。 */
    private const val WINDOW_FROM = 680f
    private const val WINDOW_STEP = 20f
    private const val WINDOW_MILLIS = 180f

    private const val TEXT_FROM = 780f
    private const val TEXT_MILLIS = 240f

    /** 第 [row] 行停住了几成。 */
    fun locked(row: Int, millis: Float): Float = ((millis - row * ROW_STEP) / ROW_MILLIS).coerceIn(0f, 1f)

    /** 停住时格子多大：从噪声的大小长到整格，路上稍微过一点。 */
    fun size(locked: Float): Float =
        NOISE_SIZE + (1 - NOISE_SIZE) * easeOut(locked) + 0.14f * sin(PI.toFloat() * locked)

    /** 第 [col] 列、第 [row] 行翻成结果翻了几成。 */
    fun shown(col: Int, row: Int, millis: Float): Float {
        val away = hypot(col - CENTER, row - CENTER) / FARTHEST
        return smooth((millis - DOTS_FROM - away * DOTS_TRAVEL) / DOTS_MILLIS)
    }

    /** 中间要让出来的那几行，收掉了几成。 */
    fun cleared(row: Int, millis: Float): Float =
        smooth((millis - WINDOW_FROM - abs(row - CENTER) * WINDOW_STEP) / WINDOW_MILLIS)

    /** 写成字的结果出来了几成。 */
    fun written(millis: Float): Float = smooth((millis - TEXT_FROM) / TEXT_MILLIS)

    /** 第 [lane] 个源还在不在流：它旁边的那几行都停住了，它也停。 */
    fun pouring(lane: Int, millis: Float): Boolean =
        millis < (lane % FusionGeometry.ROWS + 1f) * SIDE / FusionGeometry.ROWS * ROW_STEP

    /** 噪声格的边长占整格多少。 */
    const val NOISE_SIZE = 0.5f

    private const val CENTER = (SIDE - 1) / 2f

    fun easeOut(x: Float): Float = 1 - (1 - x) * (1 - x) * (1 - x)

    fun smooth(x: Float): Float = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
}
