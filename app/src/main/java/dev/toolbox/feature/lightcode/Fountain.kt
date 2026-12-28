package dev.toolbox.feature.lightcode

import java.nio.ByteBuffer

/**
 * 喷泉码：系统码 + GF(2) 上的随机线性组合。前 k 帧原样发各块，之后每帧是若干块的逐字节异或；
 * 接收端收够约 k + 2 个线性无关的帧就能用高斯消元还原，漏掉哪几帧都不要紧。
 *
 * 系数由 (sessionId, seq) 决定，两端必须逐位一致，所以随机数算法（SplitMix64）写死在这里，
 * 不用 `kotlin.random` / `java.util.Random`。改这里的任何常量都等于改协议，要同时换帧头的首字节。
 */
object FountainCoefficients {

    /** k 块需要几个 64 位字。第 i 块在第 `i ushr 6` 个字的第 `i and 63` 位。 */
    fun words(k: Int): Int = (k + 63) / 64

    /** 第 [seq] 帧用了哪几块。 */
    fun of(sessionId: Int, seq: Long, k: Int): LongArray {
        require(k >= 1) { "k must be positive" }
        val out = LongArray(words(k))
        if (seq < k) {
            setBit(out, seq.toInt())
            return out
        }
        var state = (sessionId.toLong() shl 32) xor (seq and 0xFFFFFFFFL)
        for (w in out.indices) {
            state += GOLDEN
            out[w] = mix(state)
        }
        val tail = k and 63
        if (tail != 0) out[out.size - 1] = out[out.size - 1] and ((1L shl tail) - 1)
        if (out.all { it == 0L }) setBit(out, (seq % k).toInt())
        return out
    }

    /** SplitMix64 的一步：[state] 是加过 [GOLDEN] 之后的状态。 */
    internal fun mix(state: Long): Long {
        var z = state
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBuL.toLong()
        return z xor (z ushr 31)
    }

    internal val GOLDEN = 0x9E3779B97F4A7C15uL.toLong()

    internal fun setBit(words: LongArray, i: Int) {
        words[i ushr 6] = words[i ushr 6] or (1L shl (i and 63))
    }

    internal fun testBit(words: LongArray, i: Int): Boolean = ((words[i ushr 6] ushr (i and 63)) and 1L) == 1L

    /** 最低的置位；全 0 时为 -1。从第 [fromWord] 个字开始找（更低的字已知为 0）。 */
    internal fun lowestBit(words: LongArray, fromWord: Int = 0): Int {
        for (w in fromWord until words.size) {
            if (words[w] != 0L) return (w shl 6) + java.lang.Long.numberOfTrailingZeros(words[w])
        }
        return -1
    }
}

/** 一块数据按 64 位一组存，末尾不足一组的补 0：异或一次算 8 个字节。 */
private object BlockWords {
    fun count(bytes: Int): Int = (bytes + 7) / 8

    /** 取 [source] 从 [from] 起的 [length] 个字节，补 0 到 [blockSize]。 */
    fun of(source: ByteArray, from: Int, length: Int, blockSize: Int): LongArray {
        val padded = ByteArray(8 * count(blockSize))
        source.copyInto(padded, 0, from, from + length)
        return LongArray(count(blockSize)).also { ByteBuffer.wrap(padded).asLongBuffer().get(it) }
    }

    fun copyTo(words: LongArray, target: ByteArray, at: Int, length: Int) {
        val bytes = ByteBuffer.allocate(8 * words.size)
        bytes.asLongBuffer().put(words)
        bytes.array().copyInto(target, at, 0, length)
    }

    fun xorInto(target: LongArray, source: LongArray) {
        for (i in target.indices) target[i] = target[i] xor source[i]
    }
}

/**
 * 发送端：把整段数据（容器）切成 [blockSize] 字节的块，最后一块补 0，按 seq 生成每一帧。
 * 平均每帧异或一半的块，数据最大时约 500 KB，所以按 64 位一组异或。不是线程安全的，发送循环自己持有一个。
 */
class FountainEncoder(stream: ByteArray, val blockSize: Int, val sessionId: Int) {
    val streamLen: Int = stream.size
    val k: Int = TransferFrame.blockCount(stream.size, blockSize)
    private val blocks = Array(k) { i -> BlockWords.of(stream, i * blockSize, minOf(blockSize, stream.size - i * blockSize), blockSize) }

    init {
        require(blockSize >= TransferFrame.MIN_BLOCK) { "block too small" }
        require(k in 1..TransferFrame.MAX_K) { "bad block count" }
    }

    fun payload(seq: Long): ByteArray {
        val sum = LongArray(BlockWords.count(blockSize))
        val coef = FountainCoefficients.of(sessionId, seq, k)
        for (i in 0 until k) if (FountainCoefficients.testBit(coef, i)) BlockWords.xorInto(sum, blocks[i])
        return ByteArray(blockSize).also { BlockWords.copyTo(sum, it, 0, blockSize) }
    }

    fun frame(seq: Long): TransferFrame = TransferFrame(sessionId, k, streamLen, seq, payload(seq))
}

/** 一帧对解码有没有用。 */
enum class FountainOffer {
    /** 和已有的帧线性无关，秩加一。 */
    USEFUL,

    /** 能由已有的帧组合出来，没带来新东西。 */
    DUPLICATE,
}

/**
 * 接收端：在线高斯消元。每来一帧就消到「最低置位还没有主元」为止，存成那一位的主元；
 * 每个主元的最低置位恰是它的位置，所以消元一定结束。秩到 k 后回代，拼出整段数据。
 *
 * 不是线程安全的：只在相机分析线程上用。
 */
class FountainDecoder(val k: Int, val blockSize: Int, private val sessionId: Int) {
    private class Row(val coef: LongArray, val data: LongArray)

    private val pivots = arrayOfNulls<Row>(k)

    var rank: Int = 0
        private set

    val complete: Boolean get() = rank == k

    fun offer(seq: Long, payload: ByteArray): FountainOffer {
        require(payload.size == blockSize) { "block size mismatch" }
        if (complete) return FountainOffer.DUPLICATE
        val coef = FountainCoefficients.of(sessionId, seq, k)
        val data = BlockWords.of(payload, 0, blockSize, blockSize)
        var c = FountainCoefficients.lowestBit(coef)
        while (c >= 0) {
            val pivot = pivots[c]
            if (pivot == null) {
                pivots[c] = Row(coef, data)
                rank++
                return FountainOffer.USEFUL
            }
            for (w in (c ushr 6) until coef.size) coef[w] = coef[w] xor pivot.coef[w]
            BlockWords.xorInto(data, pivot.data)
            c = FountainCoefficients.lowestBit(coef, c ushr 6)
        }
        return FountainOffer.DUPLICATE
    }

    /**
     * 回代并拼出前 [streamLen] 字节。只能在 [complete] 之后调用一次（会就地改主元）。
     * 从高位往低位：处理到第 c 行时，更高的各行已经只剩自己那一位，把它们异或进来就消掉了第 c 行的高位。
     */
    fun solve(streamLen: Int): ByteArray {
        check(complete) { "not enough frames" }
        for (c in k - 1 downTo 0) {
            val row = pivots[c]!!
            var j = nextAbove(row.coef, c)
            while (j >= 0) {
                // 第 j 行此时只剩第 j 位，异或它只改数据、清掉这一位
                BlockWords.xorInto(row.data, pivots[j]!!.data)
                row.coef[j ushr 6] = row.coef[j ushr 6] and (1L shl (j and 63)).inv()
                j = nextAbove(row.coef, j)
            }
        }
        val out = ByteArray(streamLen)
        for (c in 0 until k) {
            val from = c * blockSize
            if (from >= streamLen) break
            BlockWords.copyTo(pivots[c]!!.data, out, from, minOf(blockSize, streamLen - from))
        }
        return out
    }

    /** 高于 [c] 的最低置位；没有时为 -1。 */
    private fun nextAbove(coef: LongArray, c: Int): Int {
        val start = c + 1
        if (start >= k) return -1
        var w = start ushr 6
        var word = coef[w] and (-1L shl (start and 63))
        while (true) {
            if (word != 0L) return (w shl 6) + java.lang.Long.numberOfTrailingZeros(word)
            w++
            if (w >= coef.size) return -1
            word = coef[w]
        }
    }
}
