package dev.toolbox.feature.lightcode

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

    private val parity = ReedSolomonParity(paritySymbols)

    /** [bytes] 长度必须是 [frameBytes]；返回每个格子的颜色下标。 */
    fun encode(bytes: ByteArray): ByteArray {
        require(bytes.size == frameBytes) { "bad frame size" }
        val words = IntArray(symbols)
        // 三个字节正好是两个符号；最后不满三个字节的后面补 0
        fun byteAt(i: Int) = if (i < frameBytes) bytes[i].toInt() and 0xFF else 0
        for (s in 0 until dataSymbols) {
            val at = s * 3 / 2
            words[s] = if (s % 2 == 0) (byteAt(at) shl 4) or (byteAt(at + 1) ushr 4) else ((byteAt(at) and 0x0F) shl 8) or byteAt(at + 1)
        }
        parity.fill(words)
        val layout = DotCodeLayout
        val colors = ByteArray(layout.cellX.size)
        for (i in layout.pilots.indices) colors[layout.pilots[i]] = layout.pilotColors[i].toByte()
        for (i in layout.dataCells.indices) {
            val s = i / CELLS_PER_SYMBOL
            // 一个符号从高位起每格 3 位；凑不满一个符号的几格当作 0
            val bits = if (s < symbols) (words[s] ushr (9 - 3 * (i % CELLS_PER_SYMBOL))) and 7 else 0
            colors[layout.dataCells[i]] = (bits xor layout.mask[i]).toByte()
        }
        return colors
    }

    /** [decode] 用的纠错器，读码器自己留一个，不用每帧新建。只能在一个线程上用。 */
    internal fun newDecoder() = ReedSolomonDecoder4096(paritySymbols)

    /** 错得太多、改不回来时返回 null。 */
    internal fun decode(colors: ByteArray, decoder: ReedSolomonDecoder4096 = newDecoder()): ByteArray? {
        val layout = DotCodeLayout
        val words = IntArray(symbols)
        for (i in 0 until symbols * CELLS_PER_SYMBOL) {
            val s = i / CELLS_PER_SYMBOL
            words[s] = (words[s] shl 3) or ((colors[layout.dataCells[i]].toInt() and 7) xor layout.mask[i])
        }
        if (!decoder.decode(words)) return null
        return ByteArray(frameBytes) { i ->
            val w = i / 3 * 2
            when (i % 3) {
                0 -> words[w] ushr 4
                1 -> (words[w] shl 4) or (words[w + 1] ushr 8)
                else -> words[w + 1]
            }.toByte()
        }
    }
}
