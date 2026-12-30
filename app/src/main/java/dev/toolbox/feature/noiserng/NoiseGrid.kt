package dev.toolbox.feature.noiserng

/**
 * 方格里闪动的噪声：每一格过一会儿换成下一位真的数据，各格错开，不会一起跳。
 * 只取计入熵的源，别的源变得慢，会一大片同色；都没有数据时才用别的。只在主线程上用。
 */
internal class NoiseGrid {
    private val now = arrayOfNulls<Boolean>(ToeplitzHash.OUT_BITS)
    private val next = arrayOfNulls<Boolean>(ToeplitzHash.OUT_BITS)

    /** 各格从不同的地方开始数，乘的数和格数互质，看不出规律。 */
    private val phase = FloatArray(ToeplitzHash.OUT_BITS) { it * SCATTER % ToeplitzHash.OUT_BITS / ToeplitzHash.OUT_BITS.toFloat() }
    private var taken = 0

    val filled: Boolean get() = now[0] != null

    /** 还空着的先填满。 */
    fun fill(traces: NoiseTraces) {
        val pool = pool(traces)
        if (filled || pool.isEmpty()) return
        for (k in now.indices) {
            now[k] = take(pool)
            next[k] = take(pool)
        }
    }

    fun advance(seconds: Float, traces: NoiseTraces) {
        val pool = pool(traces)
        if (pool.isEmpty()) return
        fill(traces)
        for (k in phase.indices) {
            phase[k] += seconds * CHANGES_PER_SECOND
            if (phase[k] < 1f) continue
            phase[k] %= 1f
            now[k] = next[k]
            next[k] = take(pool)
        }
    }

    /** 正在退下去的位和正在换上来的位；还没有数据是 null。 */
    fun now(k: Int): Boolean? = now[k]
    fun next(k: Int): Boolean? = next[k]

    /** 换了几成：前半段换，后半段停着。 */
    fun change(k: Int): Float = RowLock.smooth(phase[k] * 2.2f)

    private fun pool(traces: NoiseTraces): List<BooleanArray> {
        val any = traces.bits.filter { it.isNotEmpty() }
        return NoiseSource.entries.filter { it.counts }.mapNotNull { s -> traces.bits.getOrNull(s.ordinal)?.takeIf { it.isNotEmpty() } }.ifEmpty { any }
    }

    /** 几个源轮着取，每个源挨个往后取。 */
    private fun take(pool: List<BooleanArray>): Boolean {
        val i = taken++
        val bits = pool[i % pool.size]
        return bits[i / pool.size % bits.size]
    }

    private companion object {
        const val CHANGES_PER_SECOND = 11f
        const val SCATTER = 149
    }
}
