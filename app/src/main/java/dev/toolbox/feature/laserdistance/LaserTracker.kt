package dev.toolbox.feature.laserdistance

/**
 * 逐条吃读数：挑出可信的，记住最近一次可信读数的时刻和测到过的最短距离。
 * 读数在后台线程上来，「重测最短」和取状态在主线程上，所以方法都加锁。
 */
class LaserTracker {
    private var lastReliableNanos: Long? = null
    private var heardNanos: Long? = null
    private var previousMm: Float? = null
    private var shortest: Float? = null

    /** 锁定读数期间不更新最短：这时手机多半已经拿开了。 */
    @get:Synchronized
    @set:Synchronized
    var paused: Boolean = false
        set(value) {
            field = value
            previousMm = null
        }

    /** 测到过的最短距离（mm）；还没有为 null。 */
    @get:Synchronized
    val shortestMm: Float? get() = shortest

    /** 收一条读数，[sample] 为 null 表示解析不了。可信的返回距离（mm），不可信的返回 null。 */
    @Synchronized
    fun accept(sample: TofSample?, nanos: Long): Float? {
        heardNanos = nanos
        val mm = sample?.takeIf { it.reliable }?.distanceMm
        if (mm != null) {
            lastReliableNanos = nanos
            // 连续两条都到过才算：孤零零一条偏短的读数会一直留在「最短」里
            val before = previousMm
            if (before != null && !paused) {
                val both = maxOf(before, mm)
                shortest = minOf(shortest ?: both, both)
            }
        }
        previousMm = mm
        return mm
    }

    @Synchronized
    fun signal(nanos: Long): LaserSignal = when {
        lastReliableNanos.within(nanos) -> LaserSignal.OK
        heardNanos.within(nanos) -> LaserSignal.LOST
        else -> LaserSignal.WAITING
    }

    @Synchronized
    fun resetShortest() {
        shortest = null
        previousMm = null
    }

    private fun Long?.within(nanos: Long): Boolean = this != null && nanos - this <= HOLD_NANOS

    private companion object {
        /** 断这么久以内接着显示上一个读数。实测扫过边缘时最多连着 9 条不可信，约 0.33 秒。 */
        const val HOLD_NANOS = 500_000_000L
    }
}

/** 现在有没有读数。 */
enum class LaserSignal {
    /** 传感器还没给过读数，或者停了。 */
    WAITING,

    /** 有可信的读数。 */
    OK,

    /** 传感器在报，但都不可信：太远，或者反光太弱。 */
    LOST,
}
