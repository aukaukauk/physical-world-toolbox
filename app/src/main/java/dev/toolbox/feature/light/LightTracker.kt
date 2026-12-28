package dev.toolbox.feature.light

/** 用哪一面的光线传感器。[BACK] 只有个别手机有，见 `HardwareInventory.backLight`。 */
enum class LightSide { FRONT, BACK }

/**
 * 当前这一面的统计和最近一条读数。前后两颗传感器朝向相反，读数不能混在一起算：换一面后从头统计。
 *
 * 换过去到新读数来，中间有一小段空当。这段时间留着旧数字，免得闪一下「—」；过了 [HOLD_NANOS] 还没有新读数
 * 就算没有（[silent]）。
 *
 * 不是线程安全的：读数在传感器线程上来，换面在主线程上，用的人自己加锁。时间都用调用方给的同一个单调时钟（纳秒）。
 */
class LightTracker {
    var side = LightSide.FRONT
        private set

    /** 这次注册以来最近一条读数；传感器停下、换了一面时清空，不拿旧读数补录。 */
    var latestLux: Float? = null
        private set

    private var stats = LightStats()

    /** 换面的时刻；新的一面来了读数后为 null。 */
    private var switchedNanos: Long? = null

    fun select(next: LightSide, nowNanos: Long) {
        if (next == side) return
        side = next
        latestLux = null
        switchedNanos = nowNanos
    }

    /** 收 [from] 那一面的一条读数；不是当前这一面的（换面时还在路上的）不要，返回 false。 */
    fun accept(from: LightSide, lux: Float, nowNanos: Long): Boolean {
        if (from != side) return false
        if (switchedNanos != null) {
            switchedNanos = null
            stats = LightStats()
        }
        stats.add(lux, nowNanos)
        latestLux = lux
        return true
    }

    /** 传感器停下了（页面退到后台、换面）：空当不计入平均。 */
    fun pause(nowNanos: Long) {
        stats.pause(nowNanos)
        latestLux = null
    }

    /** 换面后一直没有读数。 */
    fun silent(nowNanos: Long): Boolean = switchedNanos.let { it != null && nowNanos - it > HOLD_NANOS }

    fun min(nowNanos: Long): Float? = if (silent(nowNanos)) null else stats.min

    fun max(nowNanos: Long): Float? = if (silent(nowNanos)) null else stats.max

    fun average(nowNanos: Long): Float? = if (silent(nowNanos)) null else stats.average(nowNanos)

    /**
     * 一直没有新读数的话，从 [nowNanos] 起再过多少纳秒，这里的数字写成 [text] 会和这时不一样；不会再变时为 null。
     * 会自己变的有两样：平均按时间加权，读数不变它也在走；换过去的一面过了 [HOLD_NANOS] 还不来读数，旧数字要收掉。
     */
    fun nanosToNextChange(nowNanos: Long, text: (Float) -> String): Long? {
        if (silent(nowNanos)) return null
        val silence = switchedNanos?.let { it + HOLD_NANOS + 1 - nowNanos }
        val average = stats.nanosToNewAverage(nowNanos, text)
        return if (silence == null || average == null) silence ?: average else minOf(silence, average)
    }

    companion object {
        const val HOLD_NANOS = 500_000_000L
    }
}
