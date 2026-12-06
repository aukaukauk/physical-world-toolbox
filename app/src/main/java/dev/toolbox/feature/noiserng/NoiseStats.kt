package dev.toolbox.feature.noiserng

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 最近 [capacity] 位（一位占一个字节，简单直接）。位图和统计都从这里取；只用来显示，不参与计入和输出。
 */
class BitRing(val capacity: Int = NoiseParams.RING_BITS) {
    private val bits = ByteArray(capacity)
    private var next = 0

    var size: Int = 0
        private set

    fun add(bit: Int) {
        bits[next] = (bit and 1).toByte()
        next = (next + 1) % capacity
        if (size < capacity) size++
    }

    /** 每个字节高位在前展开。 */
    fun addBytes(bytes: ByteArray) {
        for (b in bytes) {
            val v = b.toInt()
            for (i in 7 downTo 0) add((v ushr i) and 1)
        }
    }

    /** 按时间先后的副本。 */
    fun copyBits(): ByteArray {
        val out = ByteArray(size)
        val start = (next - size + capacity) % capacity
        for (i in 0 until size) out[i] = bits[(start + i) % capacity]
        return out
    }

    /**
     * 最近 [NoiseParams.MAP_BITS] 位装进 4 个 `Long`：第 i 位（最早的是 0）在第 `i / 64` 个的第 `63 − i % 64` 位。
     * 还不够 256 位时只填前面那些。
     */
    fun recentMap(): LongArray {
        val map = LongArray(NoiseParams.MAP_BITS / Long.SIZE_BITS)
        val n = minOf(size, NoiseParams.MAP_BITS)
        val start = (next - n + capacity) % capacity
        for (i in 0 until n) {
            if (bits[(start + i) % capacity].toInt() != 0) map[i / Long.SIZE_BITS] = map[i / Long.SIZE_BITS] or (1L shl (63 - i % Long.SIZE_BITS))
        }
        return map
    }

    fun clear() {
        bits.fill(0)
        next = 0
        size = 0
    }

    /** 给界面的一份：位图和统计。 */
    fun view(): BitView {
        val copy = copyBits()
        val stats = BitStats.of(copy, copy.size)
        copy.fill(0)
        return BitView(recentMap(), minOf(size, NoiseParams.MAP_BITS), stats)
    }
}

/**
 * 位图卡的一个视图。
 *
 * @property map 最近 256 位（见 [BitRing.recentMap]）。
 * @property mapBits 其中有效的位数（不足 256 时后面是空的）。
 */
class BitView(val map: LongArray, val mapBits: Int, val stats: BitStats) {
    /** 位图里 1 的个数。 */
    val mapOnes: Int get() = map.sumOf { java.lang.Long.bitCount(it) }

    /** 位图第 [i] 格（最早的是 0）。[mapBits] 以后的格子在 [map] 里也是 0，要和真的 0 分开。 */
    fun slot(i: Int): MapSlot = when {
        i >= mapBits -> MapSlot.EMPTY
        ((map[i / Long.SIZE_BITS] ushr (63 - i % Long.SIZE_BITS)) and 1L) == 1L -> MapSlot.ONE
        else -> MapSlot.ZERO
    }

    companion object {
        val EMPTY = BitView(LongArray(NoiseParams.MAP_BITS / Long.SIZE_BITS), 0, BitStats.TooFew(0))
    }
}

/** 位图的一格：1、0，或者还没有位。 */
enum class MapSlot { ONE, ZERO, EMPTY }

/**
 * 冯·诺依曼纠偏：两位一组，01 记 0、10 记 1，00 和 11 丢掉。能去掉偏向（前提是各位独立），去不掉前后相关，
 * 至少丢掉四分之三。只给位图看，正式输出不走这一步。
 */
class VonNeumann {
    private var held = -1

    /** 送进一位；凑成一组且两位不同时返回纠偏后的那一位，否则 null。 */
    fun add(bit: Int): Int? {
        if (held < 0) {
            held = bit
            return null
        }
        val first = held
        held = -1
        return if (first != bit) first else null
    }

    fun reset() {
        held = -1
    }

    companion object {
        fun debias(bits: IntArray): IntArray {
            val vn = VonNeumann()
            return bits.asList().mapNotNull { vn.add(it) }.toIntArray()
        }
    }
}

/**
 * 几个只能发现明显毛病的统计：1 的比例、游程、4 位一组的卡方。看起来随机不等于有熵。
 */
sealed interface BitStats {
    /** 不够 [NoiseParams.STATS_MIN_BITS] 位。 */
    data class TooFew(val n: Int) : BitStats

    /**
     * @property z1 单比特 z：`(ones − n/2) / √(n/4)`。
     * @property runs 游程数。
     * @property zRuns Wald–Wolfowitz 游程 z；全 0 或全 1 时没有。
     * @property chi2 4 位一组 16 格的卡方（自由度 15）。
     * @property zChi 卡方按 Wilson–Hilferty 换成的 z。
     */
    data class Ready(
        val n: Int,
        val ones: Int,
        val z1: Double,
        val runs: Int,
        val zRuns: Double?,
        val chi2: Double,
        val zChi: Double,
    ) : BitStats {
        /** 三个 z 里有一个到了 [NoiseParams.Z_LIMIT]。 */
        val biased: Boolean get() = max(max(abs(z1), abs(zRuns ?: 0.0)), abs(zChi)) >= NoiseParams.Z_LIMIT
    }

    companion object {
        /** [bits] 的前 [n] 位（每个字节 0 或 1）。 */
        fun of(bits: ByteArray, n: Int): BitStats {
            if (n < NoiseParams.STATS_MIN_BITS) return TooFew(n)
            var ones = 0
            var runs = 1
            for (i in 0 until n) {
                ones += bits[i]
                if (i > 0 && bits[i] != bits[i - 1]) runs++
            }
            val zeros = n - ones
            val z1 = (ones - n / 2.0) / sqrt(n / 4.0)
            val zRuns = if (ones == 0 || zeros == 0) {
                null
            } else {
                val mu = 2.0 * zeros * ones / n + 1
                val variance = (mu - 1) * (mu - 2) / (n - 1)
                (runs - mu) / sqrt(variance)
            }
            val groups = n / 4
            val cells = IntArray(16)
            for (g in 0 until groups) {
                val v = (bits[4 * g].toInt() shl 3) or (bits[4 * g + 1].toInt() shl 2) or
                    (bits[4 * g + 2].toInt() shl 1) or bits[4 * g + 3].toInt()
                cells[v]++
            }
            val expected = groups / 16.0
            var chi2 = 0.0
            for (c in cells) chi2 += (c - expected) * (c - expected) / expected
            val zChi = ((chi2 / 15).pow(1.0 / 3) - (1 - 2.0 / 135)) / sqrt(2.0 / 135)
            return Ready(n, ones, z1, runs, zRuns, chi2, zChi)
        }
    }
}
