package dev.toolbox.feature.pdr

import kotlin.math.max

/** 轨迹上的一个点：以起点为原点，[east] 向右、[north] 向上（米）；[floor] 是走到这里时的楼层变化。 */
internal data class PdrPoint(val east: Double, val north: Double, val floor: Int = 0)

internal enum class PdrState {
    /** 还没开始，或者刚清空。 */
    IDLE,
    RECORDING,

    /** 停下了（手动、退到后台、到了上限），点继续会接着这条轨迹走。 */
    STOPPED,
}

/** 方向从哪里来。 */
internal enum class HeadingMode {
    /** 游戏旋转向量（加速度计 + 陀螺仪，不用磁力计）：参照方向任意，图的上方是出发时的前方。 */
    GYRO,

    /** 旋转向量（带磁力计）：图的上方是磁北。 */
    COMPASS,
}

/**
 * 一次步行记录（纯数据，所有变化都是返回新对象的纯函数，有单元测试）。
 *
 * 时间都是开机以来的纳秒数（和传感器时间戳同一个时钟）：[recordedNanos] 是已经结束的各段记录时长之和，
 * [runningSince] 是这一段开始的时刻，早于它的步子（数据源重放的旧事件）不记。
 *
 * @property points 第一个点是原点；之后每走一步（有方向时）加一个点。
 * @property headingRef 陀螺模式下本次记录第一步的方位角，之后的方向都相对它算；继续记录时沿用。
 * @property lastStepNanos 上一步的时刻，下一步取方向平均时从这里起算。
 * @property limitReached 走到了 [MAX_STEPS]，自动停下，不能再继续。
 */
internal data class PdrSession(
    val state: PdrState = PdrState.IDLE,
    val mode: HeadingMode = HeadingMode.GYRO,
    val points: List<PdrPoint> = emptyList(),
    val steps: Int = 0,
    val distanceMeters: Double = 0.0,
    val recordedNanos: Long = 0,
    val runningSince: Long? = null,
    val autoStopped: Boolean = false,
    val limitReached: Boolean = false,
    val headingRef: Float? = null,
    val lastStepNanos: Long? = null,
) {
    val recording: Boolean get() = state == PdrState.RECORDING

    /** 还能开始或继续。 */
    val canStart: Boolean get() = !recording && !limitReached

    /** 累计记录时长（毫秒，停下的时间不算）。 */
    fun elapsedMillis(nowNanos: Long): Long =
        (recordedNanos + (runningSince?.let { (nowNanos - it).coerceAtLeast(0) } ?: 0)) / 1_000_000

    /** 只在待机时能换方向参照：记过的轨迹按原来的参照算，中途换会让轨迹折一下。 */
    fun withMode(newMode: HeadingMode): PdrSession = if (state == PdrState.IDLE) copy(mode = newMode) else this

    fun start(nowNanos: Long): PdrSession = when {
        !canStart -> this
        state == PdrState.IDLE -> PdrSession(
            state = PdrState.RECORDING,
            mode = mode,
            points = listOf(PdrPoint(0.0, 0.0)),
            runningSince = nowNanos,
        )
        else -> copy(state = PdrState.RECORDING, runningSince = nowNanos, autoStopped = false)
    }

    /** 停下。[auto] 表示是退到后台时自动停的，页面会说明。 */
    fun stop(nowNanos: Long, auto: Boolean = false): PdrSession =
        if (!recording) {
            this
        } else {
            val since = runningSince ?: nowNanos
            copy(
                state = PdrState.STOPPED,
                recordedNanos = recordedNanos + (nowNanos - since).coerceAtLeast(0),
                runningSince = null,
                autoStopped = auto,
            )
        }

    /**
     * 在 [stepNanos] 落地的这一步取哪段时间的方向平均：从上一步（最多往前 [HEADING_WINDOW_NANOS]）到这一步，
     * 抵掉走路时手的左右摆；本次记录的第一步往前取 [FIRST_STEP_WINDOW_NANOS]。
     */
    fun headingWindow(stepNanos: Long): LongRange {
        val last = lastStepNanos
        val from = if (last == null) stepNanos - FIRST_STEP_WINDOW_NANOS else max(last, stepNanos - HEADING_WINDOW_NANOS)
        return from..stepNanos
    }

    /**
     * 走了一步。只在记录中、而且这一步不早于这一段开始（也不早于上一步）时记。
     *
     * @param headingDeg 这一步的方位角（参照系由 [mode] 决定）；为 null 时只加步数，不挪位置。
     * @param floor 这时的楼层变化，记在新的点上。
     */
    fun onStep(stepNanos: Long, headingDeg: Float?, strideMeters: Double, floor: Int): PdrSession {
        if (!recording) return this
        val since = runningSince ?: return this
        if (stepNanos < since) return this
        val last = lastStepNanos
        if (last != null && stepNanos <= last) return this
        val counted = steps + 1
        val next = if (headingDeg == null || !headingDeg.isFinite()) {
            copy(steps = counted, lastStepNanos = stepNanos)
        } else {
            val ref = headingRef ?: headingDeg
            val relative = when (mode) {
                HeadingMode.GYRO -> headingDeg.toDouble() - ref
                HeadingMode.COMPASS -> headingDeg.toDouble()
            }
            val from = points.lastOrNull() ?: PdrPoint(0.0, 0.0)
            val moved = PdrMath.advance(from, strideMeters, relative).copy(floor = floor)
            copy(
                points = points + moved,
                steps = counted,
                distanceMeters = distanceMeters + strideMeters,
                headingRef = if (mode == HeadingMode.GYRO) ref else headingRef,
                lastStepNanos = stepNanos,
            )
        }
        return if (counted >= MAX_STEPS) next.stop(stepNanos).copy(limitReached = true) else next
    }

    /** 清空，回到待机，方向参照照旧。 */
    fun cleared(): PdrSession = PdrSession(mode = mode)

    companion object {
        /** 一次最多记这么多步（约 3.5 km），到了自动停下。 */
        const val MAX_STEPS = 5_000

        /** 两步之间取方向平均，最多往前看这么久（慢慢走时两步隔得久，太早的方向已经不代表这一步）。 */
        const val HEADING_WINDOW_NANOS = 1_000_000_000L

        /** 本次记录第一步往前看这么久。 */
        const val FIRST_STEP_WINDOW_NANOS = 500_000_000L
    }
}
