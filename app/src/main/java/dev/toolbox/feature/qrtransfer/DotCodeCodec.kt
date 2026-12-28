package dev.toolbox.feature.qrtransfer

import com.google.zxing.common.reedsolomon.GenericGF
import com.google.zxing.common.reedsolomon.ReedSolomonDecoder
import com.google.zxing.common.reedsolomon.ReedSolomonEncoder
import com.google.zxing.common.reedsolomon.ReedSolomonException

/**
 * 字节 ↔ 每个格子的颜色。整帧是一个 GF(4096) 上的 Reed-Solomon 码，一个符号 12 位、占四个相邻格子；
 * 约五分之一是校验，能改正约十分之一读错的符号。
 */
object DotCodeCodec {
    private const val CELLS_PER_SYMBOL = 4

    val symbols: Int = DotCodeLayout.dataCells.size / CELLS_PER_SYMBOL
    val paritySymbols: Int = symbols / 10 * 2
    private val dataSymbols = symbols - paritySymbols

    /** 一帧装多少字节（含 [TransferFrame] 的帧头）。 */
    val frameBytes: Int = dataSymbols * 12 / 8

    private val encoder = ReedSolomonEncoder(GenericGF.AZTEC_DATA_12)
    private val decoder = ReedSolomonDecoder(GenericGF.AZTEC_DATA_12)

    /** [bytes] 长度必须是 [frameBytes]；返回每个格子的颜色下标。 */
    fun encode(bytes: ByteArray): ByteArray {
        require(bytes.size == frameBytes) { "bad frame size" }
        val words = IntArray(symbols)
        for (bit in 0 until frameBytes * 8) {
            val b = (bytes[bit ushr 3].toInt() ushr (7 - (bit and 7))) and 1
            words[bit / 12] = words[bit / 12] or (b shl (11 - bit % 12))
        }
        // 编码器会缓存生成多项式，不是线程安全的
        synchronized(encoder) { encoder.encode(words, paritySymbols) }
        val colors = ByteArray(DotCodeLayout.cellX.size)
        val layout = DotCodeLayout
        for (i in layout.pilots.indices) colors[layout.pilots[i]] = layout.pilotColors[i].toByte()
        for (i in layout.dataCells.indices) {
            val symbol = i / CELLS_PER_SYMBOL
            val value = if (symbol < symbols) (words[symbol] ushr (9 - 3 * (i % CELLS_PER_SYMBOL))) and 7 else 0
            colors[layout.dataCells[i]] = (value xor layout.mask[i]).toByte()
        }
        return colors
    }

    /** 错得太多、改不回来时返回 null。 */
    fun decode(colors: ByteArray): ByteArray? {
        val words = IntArray(symbols)
        val layout = DotCodeLayout
        for (i in 0 until symbols * CELLS_PER_SYMBOL) {
            val value = colors[layout.dataCells[i]].toInt() xor layout.mask[i]
            words[i / CELLS_PER_SYMBOL] = (words[i / CELLS_PER_SYMBOL] shl 3) or value
        }
        try {
            decoder.decode(words, paritySymbols)
        } catch (_: ReedSolomonException) {
            return null
        }
        val out = ByteArray(frameBytes)
        for (bit in 0 until frameBytes * 8) {
            val b = (words[bit / 12] ushr (11 - bit % 12)) and 1
            out[bit ushr 3] = (out[bit ushr 3].toInt() or (b shl (7 - (bit and 7)))).toByte()
        }
        return out
    }
}
