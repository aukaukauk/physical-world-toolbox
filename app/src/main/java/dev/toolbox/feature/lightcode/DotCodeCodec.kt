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
    fun encode(bytes: ByteArray): ByteArray = encode(bytes, IntArray(symbols), IntArray(symbols))

    /** 连续发送时复用两个符号数组，返回的颜色仍各自独立，交给界面后不再改。 */
    internal class Writer {
        private val words = IntArray(symbols)
        private val rest = IntArray(symbols)
        fun encode(bytes: ByteArray): ByteArray = encode(bytes, words, rest)
    }

    private fun encode(bytes: ByteArray, words: IntArray, rest: IntArray): ByteArray {
        require(bytes.size == frameBytes) { "bad frame size" }
        // 两个 12 位符号正好装三个字节，高位在前。奇数个符号时，末尾四位仍补零。
        var offset = 0
        var word = 0
        while (offset + 2 < frameBytes) {
            val a = bytes[offset++].toInt() and 255
            val b = bytes[offset++].toInt() and 255
            val c = bytes[offset++].toInt() and 255
            words[word++] = (a shl 4) or (b ushr 4)
            words[word++] = ((b and 15) shl 8) or c
        }
        if (offset < frameBytes) words[word] = (bytes[offset].toInt() and 255) shl 4
        parity.fill(words, rest)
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

    internal class Workspace {
        val words = IntArray(symbols)
        val reader = parity.Reader(symbols)
    }

    /** 错得太多、改不回来时返回 null。 */
    fun decode(colors: ByteArray): ByteArray? = decode(colors, Workspace())

    internal fun decode(colors: ByteArray, workspace: Workspace): ByteArray? {
        val words = workspace.words
        val layout = DotCodeLayout
        var cell = 0
        for (i in words.indices) {
            var value = 0
            repeat(CELLS_PER_SYMBOL) {
                val color = colors[layout.dataCells[cell]].toInt() xor layout.mask[cell]
                value = (value shl 3) or color
                cell++
            }
            words[i] = value
        }
        if (!workspace.reader.correct(words)) return null
        val out = ByteArray(frameBytes)
        var offset = 0
        var word = 0
        while (offset + 2 < frameBytes) {
            val a = words[word++]
            val b = words[word++]
            out[offset++] = (a ushr 4).toByte()
            out[offset++] = ((a shl 4) or (b ushr 8)).toByte()
            out[offset++] = b.toByte()
        }
        if (offset < frameBytes) out[offset] = (words[word] ushr 4).toByte()
        return out
    }
}
