package dev.toolbox.feature.lightcode

/**
 * 在从画面中心放射出去的射线上找边框外沿：深色之后连着一段纯底色的地方。
 *
 * 码有多大事先不知道，同一批射线要按好几种大小各找一遍。一个位置前面够不够深、从那里起纯色连着多长，
 * 和按哪种大小找没有关系，所以一帧只在 [scan] 里从头看一遍，把有可能的位置记下来，[find] 只核对记下来的那几处。
 * 没对着码的画面大多一处也记不下来，几种大小都立刻找完；找出来的位置和每种大小都从头扫一遍完全一样。
 *
 * 不是线程安全的，[DotCodeReader] 自己持有一个。
 *
 * @param rays 一共几条射线。
 */
internal class EdgeSearch(private val rays: Int) {
    private var values = FloatArray(0)
    private var starts = IntArray(0)

    /** 记下来的位置（[values] 里的下标），以及从那里起纯色连着几个值。第 r 条射线的在 [bounds] 的第 r 和第 r + 1 个数之间。 */
    private var spots = IntArray(0)
    private var lengths = IntArray(0)
    private val bounds = IntArray(rays + 1)

    /** 看一遍这一帧的射线：[values] 是一条接一条排好的亮度，第 r 条从 [starts] 的第 r 个数开始、到第 r + 1 个数为止。 */
    fun scan(values: FloatArray, starts: IntArray) {
        this.values = values
        this.starts = starts
        if (spots.size < values.size) {
            spots = IntArray(values.size)
            lengths = IntArray(values.size)
        }
        var count = 0
        for (ray in 0 until rays) {
            bounds[ray] = count
            val end = starts[ray + 1]
            for (at in starts[ray] + LOOK_BACK + 1..end - MIN_RUN) {
                val v = values[at]
                // 这一段最亮处不低于 MIN_GROUND、起伏又不超过 flat 的允许值，那么它的第一个值不会低于 44，
                // 平均也不会高过 (v + 3) / 0.94；下面两条各放宽了一点，只用来先筛掉大多数位置
                if (v < 43.9f || darkBefore(at) > v * 0.8f + 2.5f) continue
                val length = flat(at, end)
                if (length < MIN_RUN) continue
                spots[count] = at
                lengths[count] = length
                count++
            }
        }
        bounds[rays] = count
    }

    /**
     * 第 [ray] 条射线上，离起点至少 [from] 处的第一道外沿离起点多远：深色之后连着 [run] 个（不少于 [MIN_RUN]）都是纯底色。
     * 找不到返回 -1。
     */
    fun find(ray: Int, from: Int, run: Int): Float {
        val start = starts[ray]
        for (i in bounds[ray] until bounds[ray + 1]) {
            val at = spots[i]
            if (at - start < from || lengths[i] < run) continue
            val edge = edge(start, at, run)
            if (edge > 0) return edge
        }
        return -1f
    }

    /** 核对 [at] 这一处，是外沿就返回它离 [start] 多远（精确到两个值之间），不是返回 -1。 */
    private fun edge(start: Int, at: Int, run: Int): Float {
        val p = values
        var low = p[at]
        var high = p[at]
        for (i in at + 1 until at + run) {
            low = minOf(low, p[i])
            high = maxOf(high, p[i])
        }
        if (high < MIN_GROUND) return -1f
        val bright = (low + high) / 2
        val dark = darkBefore(at)
        if (dark > bright * 0.75f) return -1f
        val half = (bright + dark) / 2
        var k = at
        while (k > at - LOOK_BACK && p[k - 1] > half) k--
        val span = p[k] - p[k - 1]
        return if (span > 0.5f) k - start - (p[k] - half) / span else (k - start).toFloat()
    }

    /** [at] 前面几个值里最暗的。 */
    private fun darkBefore(at: Int): Float {
        var dark = values[at - 1]
        for (back in 2..LOOK_BACK) dark = minOf(dark, values[at - back])
        return dark
    }

    /** 从 [at] 起（连它自己）有几个值差不多亮，数到射线的尽头 [end] 为止。 */
    private fun flat(at: Int, end: Int): Int {
        var low = values[at]
        var high = values[at]
        var i = at + 1
        while (i < end) {
            low = minOf(low, values[i])
            high = maxOf(high, values[i])
            if (high - low > 3f + high * 0.06f) break
            i++
        }
        return i - at
    }

    companion object {
        /** 纯底色至少要连着几个值，再小的码也按这么多找。 */
        const val MIN_RUN = 5

        /** 纯底色至少这么亮。 */
        private const val MIN_GROUND = 50f

        /** 往回看几个值找深色。 */
        private const val LOOK_BACK = 5
    }
}
