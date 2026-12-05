package dev.toolbox.feature.noiserng

import kotlin.math.max

/** 五种玩法，顺序和界面上的选项一致。 */
enum class NoiseMode { COIN, DICE, INTEGER, HEX, PICK }

/** 骰子的面数，顺序和界面上的选项一致。 */
internal val DICE_FACES = intArrayOf(4, 6, 8, 10, 12, 20, 100)

/** 十六进制的字节数，顺序和界面上的选项一致。 */
internal val HEX_SIZES = intArrayOf(16, 32, 64)

/** 一次抽取要什么。 */
sealed interface DrawRequest {
    val mode: NoiseMode

    /** 每一格的取值个数 n：每格抽一个 `0..n−1`。 */
    fun bounds(): LongArray

    /** 抽一位：1 是正面。 */
    data object Coin : DrawRequest {
        override val mode get() = NoiseMode.COIN
        override fun bounds() = longArrayOf(2)
    }

    /** [count] 颗 [faces] 面骰。 */
    data class Dice(val faces: Int, val count: Int) : DrawRequest {
        override val mode get() = NoiseMode.DICE
        override fun bounds() = LongArray(count) { faces.toLong() }
    }

    /** `[min, max]` 里的一个整数。 */
    data class Integer(val min: Int, val max: Int) : DrawRequest {
        override val mode get() = NoiseMode.INTEGER
        override fun bounds() = longArrayOf(max.toLong() - min + 1)
    }

    /** [bytes] 个字节，直接取缓冲里的位。 */
    data class Hex(val bytes: Int) : DrawRequest {
        override val mode get() = NoiseMode.HEX
        override fun bounds() = LongArray(bytes) { 256 }
    }

    /** 从 [items] 里抽一项（可以重复抽到）。 */
    data class Pick(val items: List<String>) : DrawRequest {
        override val mode get() = NoiseMode.PICK
        override fun bounds() = longArrayOf(items.size.toLong())
    }
}

/**
 * 一次抽取的结果。
 *
 * @property number 第几次抽取（从 1 起）。
 * @property values 硬币是 0 / 1（1 是正面）；骰子是点数（1 起）；整数是数本身；十六进制是各字节（0..255）；抽签是下标。
 * @property bitsUsed 这次一共取了多少位（含重抽作废的）。
 */
class DrawResult(
    val number: Int,
    val request: DrawRequest,
    val values: List<Long>,
    val bitsUsed: Long,
    val rejections: Int,
) {
    val mode: NoiseMode get() = request.mode
}

/** 拒绝采样的位数和平均用量。 */
object NoiseDraws {
    /** 抽 `0..n−1` 要几位：`(n − 1)` 的二进制位数；n = 1 时不取位。 */
    fun bitsFor(n: Long): Int {
        require(n >= 1) { "至少一种可能" }
        return 64 - java.lang.Long.numberOfLeadingZeros(n - 1)
    }

    /** 平均每次用几位：每轮 k 位、收下的概率 n / 2^k。 */
    fun averageBits(n: Long): Double {
        val k = bitsFor(n)
        if (k == 0) return 0.0
        return k * Math.scalb(1.0, k) / n
    }

    /** 一次请求平均一共用几位。 */
    fun averageBits(request: DrawRequest): Double = request.bounds().sumOf { averageBits(it) }
}

/**
 * 一次还没抽完的抽取：逐格做拒绝采样。每格取 k 位得 x，`x < n` 收下，否则这 k 位作废、重抽，不取余数
 * （取余会让小的数更常出现）。位不够时停在原地，等缓冲进了新块再接着抽；取过的位不放回。
 */
class PendingDraw(val request: DrawRequest) {
    private val bounds = request.bounds()
    private val values = LongArray(bounds.size)
    private var index = 0

    var bitsUsed: Long = 0
        private set
    var rejections: Int = 0
        private set

    val done: Boolean get() = index == bounds.size

    /** 从 [source] 尽量往下抽；抽完了返回 true。 */
    fun advance(source: BitSource): Boolean {
        while (index < bounds.size) {
            val n = bounds[index]
            val k = NoiseDraws.bitsFor(n)
            val x = source.take(k) ?: return false
            bitsUsed += k
            if (x < n) {
                values[index++] = x
            } else {
                rejections++
            }
        }
        return true
    }

    /** 缓冲里有 [available] 位时还差多少位（按剩下的每格都不重抽算）。 */
    fun shortfall(available: Int): Int {
        var need = 0L
        for (i in index until bounds.size) need += NoiseDraws.bitsFor(bounds[i])
        return max(0L, need - available).toInt()
    }

    /** 抽完后的结果；[number] 是第几次。 */
    fun result(number: Int): DrawResult {
        check(done) { "还没抽完" }
        val mapped = when (val r = request) {
            DrawRequest.Coin, is DrawRequest.Hex, is DrawRequest.Pick -> values.toList()
            is DrawRequest.Dice -> values.map { it + 1 }
            is DrawRequest.Integer -> values.map { it + r.min }
        }
        values.fill(0)
        return DrawResult(number, request, mapped, bitsUsed, rejections)
    }

    /** 取消：已经取出的位作废。 */
    fun discard() {
        values.fill(0)
        index = 0
    }
}
