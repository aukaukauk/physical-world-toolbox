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
    private val localDecoder = ThreadLocal.withInitial { ReedSolomonDecoder4096(paritySymbols) }

    /** [bytes] 长度必须是 [frameBytes]；返回每个格子的颜色下标。 */
    fun encode(bytes: ByteArray): ByteArray {
        require(bytes.size == frameBytes) { "bad frame size" }
        val words = IntArray(symbols)
        var bi = 0
        var wi = 0
        while (bi + 2 < frameBytes) {
            val b0 = bytes[bi].toInt() and 0xFF
            val b1 = bytes[bi + 1].toInt() and 0xFF
            val b2 = bytes[bi + 2].toInt() and 0xFF
            words[wi] = (b0 shl 4) or (b1 ushr 4)
            words[wi + 1] = ((b1 and 0x0F) shl 8) or b2
            bi += 3
            wi += 2
        }
        if (bi < frameBytes) {
            val b0 = bytes[bi].toInt() and 0xFF
            val b1 = if (bi + 1 < frameBytes) bytes[bi + 1].toInt() and 0xFF else 0
            words[wi] = (b0 shl 4) or (b1 ushr 4)
        }
        parity.fill(words)
        val colors = ByteArray(DotCodeLayout.cellX.size)
        val layout = DotCodeLayout
        val pilots = layout.pilots
        val pilotColors = layout.pilotColors
        for (i in pilots.indices) colors[pilots[i]] = pilotColors[i].toByte()
        val dataCells = layout.dataCells
        val mask = layout.mask
        var ci = 0
        for (s in 0 until symbols) {
            val w = words[s]
            colors[dataCells[ci]] = (((w ushr 9) and 7) xor mask[ci]).toByte()
            colors[dataCells[ci + 1]] = (((w ushr 6) and 7) xor mask[ci + 1]).toByte()
            colors[dataCells[ci + 2]] = (((w ushr 3) and 7) xor mask[ci + 2]).toByte()
            colors[dataCells[ci + 3]] = ((w and 7) xor mask[ci + 3]).toByte()
            ci += 4
        }
        while (ci < dataCells.size) {
            colors[dataCells[ci]] = mask[ci].toByte()
            ci++
        }
        return colors
    }

    /** 错得太多、改不回来时返回 null。 */
    fun decode(colors: ByteArray): ByteArray? = decode(colors, localDecoder.get()!!, IntArray(symbols))

    /** 复用解码器与工作数组，消除每帧分配（相机分析线程用）。 */
    internal fun decode(colors: ByteArray, decoder: ReedSolomonDecoder4096, words: IntArray): ByteArray? {
        val layout = DotCodeLayout
        val dataCells = layout.dataCells
        val mask = layout.mask
        var ci = 0
        for (s in 0 until symbols) {
            val v0 = (colors[dataCells[ci]].toInt() and 7) xor mask[ci]
            val v1 = (colors[dataCells[ci + 1]].toInt() and 7) xor mask[ci + 1]
            val v2 = (colors[dataCells[ci + 2]].toInt() and 7) xor mask[ci + 2]
            val v3 = (colors[dataCells[ci + 3]].toInt() and 7) xor mask[ci + 3]
            words[s] = (v0 shl 9) or (v1 shl 6) or (v2 shl 3) or v3
            ci += 4
        }
        if (!decoder.decode(words)) return null
        val out = ByteArray(frameBytes)
        var bi = 0
        var wi = 0
        while (bi + 2 < frameBytes) {
            val w0 = words[wi]
            val w1 = words[wi + 1]
            out[bi] = (w0 ushr 4).toByte()
            out[bi + 1] = (((w0 and 0x0F) shl 4) or (w1 ushr 8)).toByte()
            out[bi + 2] = (w1 and 0xFF).toByte()
            bi += 3
            wi += 2
        }
        if (bi < frameBytes) {
            val w0 = words[wi]
            out[bi] = (w0 ushr 4).toByte()
            if (bi + 1 < frameBytes) out[bi + 1] = ((w0 and 0x0F) shl 4).toByte()
        }
        return out
    }
}
