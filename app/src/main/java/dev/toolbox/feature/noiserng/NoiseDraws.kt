package dev.toolbox.feature.noiserng

import java.math.BigInteger

/** 四种用法，顺序和界面上的选项一致。 */
enum class NoiseMode {
    INTEGER, PASSWORD, HEX, COIN;

    /** 结果要保密：格子、余数都不画。 */
    val secret: Boolean get() = this == PASSWORD || this == HEX
}

/** 密钥的字节数，顺序和界面上的选项一致。 */
internal val HEX_SIZES = intArrayOf(8, 16, 32)

/**
 * 密码用哪些字符，顺序和界面上的选项一致。带字母的两种去掉了容易看错的 0 O 1 l I。
 */
enum class PasswordCharset(val chars: String) {
    DIGITS("0123456789"),
    LETTERS_DIGITS("ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"),
    SYMBOLS(LETTERS_DIGITS.chars + "!@#\$%^&*-_=+?"),
}

/** 一次抽取要什么。 */
sealed interface DrawRequest {
    val mode: NoiseMode

    /** 每一格的取值个数 n：每格是一个 `0..n−1`。 */
    fun bounds(): LongArray

    /** 结果一共有多少种可能（证明里的 N）。 */
    val outcomes: BigInteger get() = bounds().fold(BigInteger.ONE) { acc, n -> acc * BigInteger.valueOf(n) }

    /** 1 是正面。 */
    data object Coin : DrawRequest {
        override val mode get() = NoiseMode.COIN
        override fun bounds() = longArrayOf(2)
    }

    /** `[min, max]` 里互不相同的 [count] 个整数；[count] 不超过 [maxCount]。 */
    data class Integer(val min: Int, val max: Int, val count: Int = 1) : DrawRequest {
        init {
            require(min <= max && count in 1..maxCount(min, max)) { "范围或个数不对" }
        }

        override val mode get() = NoiseMode.INTEGER

        // 第 i 个只在剩下的 size − i 个里抽，见 NoiseDraws.spread
        override fun bounds() = LongArray(count) { size(min, max) - it }

        companion object {
            /** 范围里有几个数。 */
            fun size(min: Int, max: Int): Long = max.toLong() - min + 1

            /** 一次最多抽几个：不超过范围里的个数，也不让全部可能超过 2^[NoiseParams.OUTCOME_BITS] 种。 */
            fun maxCount(min: Int, max: Int): Int {
                val size = size(min, max)
                var total = BigInteger.ONE
                var n = 0
                while (n < NoiseParams.INT_COUNT_MAX && n < size) {
                    total *= BigInteger.valueOf(size - n)
                    if (total.bitLength() > NoiseParams.OUTCOME_BITS) break
                    n++
                }
                return n.coerceAtLeast(1)
            }
        }
    }

    /** [length] 个字符，每个从 [charset] 里等概率抽。 */
    data class Password(val length: Int, val charset: PasswordCharset) : DrawRequest {
        override val mode get() = NoiseMode.PASSWORD
        override fun bounds() = LongArray(length) { charset.chars.length.toLong() }
    }

    /** [bytes] 个字节，最多 32 个：256 位正好是整把密钥。 */
    data class Hex(val bytes: Int) : DrawRequest {
        override val mode get() = NoiseMode.HEX
        override fun bounds() = LongArray(bytes) { 256 }
    }
}

/**
 * 一次抽取的结果。
 *
 * @property number 第几次（从 1 起）。
 * @property values 硬币是 0 / 1（1 是正面）；整数是数本身；密码是字符的下标；密钥是各字节（0..255）。
 * @property trusted 哪些源有通过检测的块进了哈希。
 * @property mixed 哪些源有数据进了哈希。
 * @property trace 密码和密钥没有。
 */
class DrawResult(
    val number: Int,
    val request: DrawRequest,
    val values: List<Long>,
    val trusted: Set<NoiseSource>,
    val mixed: Set<NoiseSource>,
    val trace: FusionTrace?,
) {
    val mode: NoiseMode get() = request.mode

    /** 不到两个可信的源：截获一个就没了，只能靠系统随机数。 */
    val systemOnly: Boolean get() = trusted.size < NoiseParams.TRUSTED_SOURCES
}

/** 密钥换成结果：取余，商接着取余。等于密钥对全部可能数 N 取一次余，再按各格拆开。 */
object NoiseDraws {
    /** 密钥 [key] 对应的结果。 */
    fun decode(request: DrawRequest, key: BigInteger): List<Long> {
        var rest = key
        val values = request.bounds().map { n ->
            val (quotient, remainder) = rest.divideAndRemainder(BigInteger.valueOf(n))
            rest = quotient
            remainder.toLong()
        }
        return if (request is DrawRequest.Integer) spread(values).map { it + request.min } else values
    }

    /**
     * 从高位往低位、每次读 16 位，边读边取余：每读完一行，到此为止的结果是什么。最后一个就是 [decode]。
     * 这是长除法，页面一行一行扫过去时显示它。
     */
    fun steps(request: DrawRequest, key: Bits256): List<List<Long>> {
        val n = request.outcomes
        val whole = key.toBigInteger()
        var acc = BigInteger.ZERO
        return List(ROWS) { row ->
            val part = whole.shiftRight(ROW_BITS * (ROWS - 1 - row)).and(ROW_MASK)
            acc = (acc.shiftLeft(ROW_BITS) + part).mod(n)
            decode(request, acc)
        }
    }

    /**
     * 第 i 个值是「剩下的数里第几个」，换成数本身：前面抽走的从小到大看，每遇到一个不大于它的就往后让一位。
     * 各种抽法一一对应，所以每种结果的概率相同；不用把整个范围列出来。
     */
    private fun spread(ranks: List<Long>): List<Long> {
        val taken = sortedSetOf<Long>()
        return ranks.map { rank ->
            var v = rank
            for (t in taken) if (t <= v) v++ else break
            taken += v
            v
        }
    }

    const val ROWS = 16
    const val ROW_BITS = 16
    private val ROW_MASK = BigInteger.valueOf((1L shl ROW_BITS) - 1)
}
