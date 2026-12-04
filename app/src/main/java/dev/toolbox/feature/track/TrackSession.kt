package dev.toolbox.feature.track

import kotlin.math.max

/**
 * 一次卫星定位结果，记录用。
 *
 * @property timeMillis 定位时刻，开机以来的毫秒数（和 `SystemClock.elapsedRealtime` 同一个时钟），过滤和用时按它算。
 * @property accuracyMeters 水平精度（68% 置信半径）；系统没给为 null。
 * @property utcMillis 定位时刻的 UTC 时间（GNSS 时间换算来的），导出 GPX 的 `<time>` 用；没有为 null。
 * @property mslAltitudeMeters 海平面高（不是椭球高），导出 GPX 的 `<ele>` 用；系统给不出（Android 14 以下、2D 定位）为 null。
 * @property segment 第几段：每次「继续记录」开始新的一段（从 0 起），导出时分成几个 `<trkseg>`。
 *   距离、面积照旧把各段首尾连起来算。
 */
internal data class TrackPoint(
    val position: GeoPoint,
    val accuracyMeters: Float?,
    val timeMillis: Long,
    val utcMillis: Long? = null,
    val mslAltitudeMeters: Double? = null,
    val segment: Int = 0,
)

internal enum class RecordState {
    /** 还没开始，或者刚清空。 */
    IDLE,
    RECORDING,

    /** 停下了（手动，或者退到后台自动停下），点继续会接着这条轨迹记。 */
    STOPPED,
}

/** 最近一次定位结果是怎么处理的，页面据此提示。 */
internal enum class FixDecision {
    ACCEPTED,

    /** 精度太差（大于 [TrackFilter.MAX_ACCURACY_M]），不记。 */
    POOR_ACCURACY,

    /** 离上一个点太近（站着不动时的漂移），不记。 */
    TOO_CLOSE,

    /** 和上一个点比速度不合理（定位跳了），先不记；连续几次都落在一致的新位置才认。 */
    JUMP,

    /** 时间不比上一个点新（重复或乱序的结果）。 */
    STALE,
}

/** 过滤抖动的门槛。 */
internal object TrackFilter {
    /** 精度差于这个值的点不记：楼间、树下、室内时卫星定位常在 20 m 以上。 */
    const val MAX_ACCURACY_M = 20f

    /** 相邻两点至少隔这么远；精度更差时按精度半径算，站着不动的漂移不会被当成走路。 */
    const val MIN_SPACING_M = 3.0

    /** 超过这个速度（180 km/h）视为定位跳了。 */
    const val MAX_SPEED_MPS = 50.0

    /** 连续这么多次「跳」到彼此一致的位置，就承认确实到了那里（比如开始时的位置本来就偏了）。 */
    const val JUMPS_TO_ACCEPT = 3

    fun requiredSpacing(accuracyMeters: Float?): Double = max(MIN_SPACING_M, accuracyMeters?.toDouble() ?: 0.0)

    /** 从 [from] 到 [to] 在这段时间里最远能走多远（速度上限加上两点的精度半径）。 */
    fun reachable(from: TrackPoint, to: TrackPoint): Double {
        val seconds = (to.timeMillis - from.timeMillis) / 1000.0
        return MAX_SPEED_MPS * seconds + (from.accuracyMeters ?: 0f) + (to.accuracyMeters ?: 0f)
    }
}

/**
 * 一条轨迹的记录状态（纯数据，所有变化都是返回新对象的纯函数，有单元测试）。
 *
 * 时间都用开机以来的毫秒数：[recordedMillis] 是已经结束的各段记录时长之和，[runningSince] 是这一段开始的时刻。
 * [segment] 是正在记的这一段的编号，停下后再继续就加一，新记的点带着它（[TrackPoint.segment]）。
 */
internal data class TrackSession(
    val state: RecordState = RecordState.IDLE,
    val points: List<TrackPoint> = emptyList(),
    val distanceMeters: Double = 0.0,
    val closedManually: Boolean = false,
    val recordedMillis: Long = 0,
    val runningSince: Long? = null,
    val autoStopped: Boolean = false,
    val lastDecision: FixDecision? = null,
    val segment: Int = 0,
    private val jumpRun: Int = 0,
    private val jumpAnchor: TrackPoint? = null,
) {
    val recording: Boolean get() = state == RecordState.RECORDING

    /** 累计记录时长（停下的时间不算）。 */
    fun elapsedMillis(now: Long): Long = recordedMillis + (runningSince?.let { (now - it).coerceAtLeast(0) } ?: 0)

    fun start(now: Long): TrackSession =
        if (recording) {
            this
        } else {
            copy(
                state = RecordState.RECORDING,
                segment = if (state == RecordState.STOPPED) segment + 1 else segment,
                runningSince = now,
                autoStopped = false,
                lastDecision = null,
                jumpRun = 0,
                jumpAnchor = null,
            )
        }

    /** 停下。[auto] 表示是退到后台时自动停的，页面会说明。 */
    fun stop(now: Long, auto: Boolean = false): TrackSession =
        if (!recording) {
            this
        } else {
            copy(state = RecordState.STOPPED, recordedMillis = elapsedMillis(now), runningSince = null, autoStopped = auto)
        }

    /** 去掉最后一个点，距离重新累加。 */
    fun undo(): TrackSession {
        if (points.isEmpty()) return this
        val rest = points.dropLast(1)
        return copy(
            points = rest,
            distanceMeters = TrackMath.pathLength(rest.map { it.position }),
            closedManually = closedManually && rest.size >= 3,
            lastDecision = null,
            jumpRun = 0,
            jumpAnchor = null,
        )
    }

    /** 手动闭合（直接连回起点算面积）或取消。不到 3 个点时没有意义。 */
    fun toggleClosed(): TrackSession = if (points.size < 3) this else copy(closedManually = !closedManually)

    /** 新的定位结果：只在记录中处理，按精度、间距、速度过滤后决定记不记。 */
    fun onFix(p: TrackPoint): TrackSession {
        if (!recording) return this
        val accuracy = p.accuracyMeters
        if (accuracy != null && accuracy > TrackFilter.MAX_ACCURACY_M) return copy(lastDecision = FixDecision.POOR_ACCURACY)
        val last = points.lastOrNull() ?: return accept(p, 0.0)
        if (p.timeMillis <= last.timeMillis) return copy(lastDecision = FixDecision.STALE)
        val d = TrackMath.distanceMeters(last.position, p.position)
        if (d < TrackFilter.requiredSpacing(accuracy)) {
            return copy(lastDecision = FixDecision.TOO_CLOSE, jumpRun = 0, jumpAnchor = null)
        }
        if (d > TrackFilter.reachable(last, p)) {
            // 跳点：和上一次跳到的位置一致（从那里过来速度合理）才累计次数，否则从这一次重新数
            val anchor = jumpAnchor
            val consistent = anchor != null && p.timeMillis > anchor.timeMillis &&
                TrackMath.distanceMeters(anchor.position, p.position) <= TrackFilter.reachable(anchor, p)
            val run = if (consistent) jumpRun + 1 else 1
            if (run < TrackFilter.JUMPS_TO_ACCEPT) return copy(lastDecision = FixDecision.JUMP, jumpRun = run, jumpAnchor = p)
            return acceptJump(p)
        }
        return accept(p, d)
    }

    /**
     * 连续几次都跳到了一致的新位置，承认确实在那里。之前那个孤立的点（只有它一个点，比如开始时第一个点就偏了；
     * 或者它前一个点能正常走到新位置，说明它是个尖刺）是坏点：换成新位置，跳过去的那段不算距离、不进面积。
     * 否则是真的快速移动了（坐车），新位置接在后面，这一段照常累加。
     */
    private fun acceptJump(p: TrackPoint): TrackSession {
        val before = points.getOrNull(points.size - 2)
        val lastIsOutlier = before == null ||
            (p.timeMillis > before.timeMillis && TrackMath.distanceMeters(before.position, p.position) <= TrackFilter.reachable(before, p))
        if (!lastIsOutlier) return accept(p, TrackMath.distanceMeters(points.last().position, p.position))
        val replaced = points.dropLast(1) + p.copy(segment = segment)
        return copy(
            points = replaced,
            distanceMeters = TrackMath.pathLength(replaced.map { it.position }),
            closedManually = closedManually && replaced.size >= 3,
            lastDecision = FixDecision.ACCEPTED,
            jumpRun = 0,
            jumpAnchor = null,
        )
    }

    private fun accept(p: TrackPoint, length: Double) = copy(
        points = points + p.copy(segment = segment),
        distanceMeters = distanceMeters + length,
        lastDecision = FixDecision.ACCEPTED,
        jumpRun = 0,
        jumpAnchor = null,
    )
}

/**
 * 由轨迹点算出的形状：局部平面坐标、是否闭合、面积、离起点多远。
 *
 * @property closed 手动闭合了，或者自动闭合：至少 3 个点、走出去过（最远点离起点超过闭合半径的 3 倍）、
 *   最后一个点又回到了起点的闭合半径以内。
 * @property areaSquareMeters 闭合时的面积；没闭合为 null。
 * @property gapToStartMeters 最后一个点到起点的距离；不到 2 个点为 null。
 */
internal data class TrackShape(
    val local: List<LocalPoint>,
    val closed: Boolean,
    val autoClosed: Boolean,
    val areaSquareMeters: Double?,
    val gapToStartMeters: Double?,
    val closeRadiusMeters: Double,
) {
    companion object {
        /** 回到起点这么近就算闭合；最后一个点精度更差时按精度半径算。 */
        const val CLOSE_RADIUS_M = 10.0

        fun of(points: List<TrackPoint>, closedManually: Boolean): TrackShape {
            val radius = max(CLOSE_RADIUS_M, points.lastOrNull()?.accuracyMeters?.toDouble() ?: 0.0)
            if (points.isEmpty()) return TrackShape(emptyList(), false, false, null, null, radius)
            val origin = points.first().position
            val local = points.map { TrackMath.toLocal(origin, it.position) }
            val gap = if (local.size >= 2) TrackMath.planarDistance(local.first(), local.last()) else null
            val farthest = local.maxOf { TrackMath.planarDistance(local.first(), it) }
            val autoClosed = local.size >= 3 && gap != null && gap <= radius && farthest >= 3 * radius
            val closed = local.size >= 3 && (closedManually || autoClosed)
            return TrackShape(
                local = local,
                closed = closed,
                autoClosed = autoClosed,
                areaSquareMeters = if (closed) TrackMath.shoelaceArea(local) else null,
                gapToStartMeters = gap,
                closeRadiusMeters = radius,
            )
        }
    }
}
