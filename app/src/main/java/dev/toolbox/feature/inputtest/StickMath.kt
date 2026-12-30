package dev.toolbox.feature.inputtest

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/** 摇杆的一个位置（系统换算后的 −1..1，Y 向下为正）。 */
data class StickPoint(val x: Float, val y: Float)

/**
 * 圆度误差：[error] 是 0..（例如 0.041 = 4.1%）；扇区还不够时为 null，[missingSectors] 是还差几段才出数。
 */
data class Roundness(val error: Float?, val missingSectors: Int)

/** 摇杆漂移：采样的平均位置、平均位置离中心多远、各采样离平均位置最远多少、中途有没有被推动。 */
data class RestResult(val meanX: Float, val meanY: Float, val offset: Float, val jitter: Float, val moved: Boolean)

/** 轨迹的拷贝（从旧到新），交给界面画折线。轨迹没变过时 [StickTracker.trail] 给的是同一个对象，变没变只比对象。 */
class StickTrail(val xs: FloatArray, val ys: FloatArray) {
    val size: Int get() = xs.size

    companion object {
        val EMPTY = StickTrail(FloatArray(0), FloatArray(0))
    }
}

/** 摇杆的统计算法。 */
object StickMath {
    /** 一圈分几段。 */
    const val SECTORS = 36

    /** 有值的段到这么多才给圆度误差（转满一圈、允许漏掉几段）。 */
    const val SECTORS_NEEDED = 32

    /** 推到这么远以外的采样才进圆度统计：中间来回的路过点不算。 */
    const val ROUNDNESS_MIN_RADIUS = 0.5f

    /** 测摇杆漂移时，任一采样超过这个半径就算「被推动了」。 */
    const val MOVED_RADIUS = 0.5f

    /** 角度（atan2，−π..π）落在第几段。 */
    fun sectorOf(x: Float, y: Float): Int {
        val a = atan2(y.toDouble(), x.toDouble())
        val i = floor((a + PI) / (2 * PI) * SECTORS).toInt()
        return i.coerceIn(0, SECTORS - 1)
    }

    /**
     * 摇杆漂移：[samples] 是测量期间每帧取的一次最近值。空列表返回 null。
     * 每帧取一次而不是只用收到的事件：摇杆不动时系统不发事件，只用事件会偏向抖动的那几下。
     */
    fun rest(samples: List<StickPoint>): RestResult? {
        if (samples.isEmpty()) return null
        var sx = 0.0
        var sy = 0.0
        var moved = false
        for (p in samples) {
            sx += p.x
            sy += p.y
            if (hypot(p.x, p.y) > MOVED_RADIUS) moved = true
        }
        val mx = (sx / samples.size).toFloat()
        val my = (sy / samples.size).toFloat()
        var jitter = 0f
        for (p in samples) jitter = max(jitter, hypot(p.x - mx, p.y - my))
        return RestResult(mx, my, hypot(mx, my), jitter, moved)
    }
}

/**
 * 一个摇杆的轨迹和圆度统计。只在主线程用。
 *
 * - 轨迹：最近 [capacity] 个点的环形缓冲。
 * - 圆度：半径 ≥ [StickMath.ROUNDNESS_MIN_RADIUS] 的采样按角度分进 36 段，每段记推到的最远半径；
 *   有值的段 ≥ [StickMath.SECTORS_NEEDED] 时，误差 = 各段 |最远半径 − 1| 的平均。
 *   正圆 0%；半径只到 0.9 是 10%；输出是整个正方形（对角到 1.41）约 16.6%。
 */
class StickTracker(private val capacity: Int = TRAIL_CAPACITY) {
    private val xs = FloatArray(capacity)
    private val ys = FloatArray(capacity)
    private var head = 0
    private var count = 0
    private val sectorMax = FloatArray(StickMath.SECTORS) { EMPTY_SECTOR }

    /** 上次给出去的拷贝；之后又有新的点就作废。 */
    private var copied: StickTrail? = null
    private var measured: Roundness? = null

    /** 最近的位置；还没收到过数据时是 (0, 0)。 */
    var x = 0f
        private set
    var y = 0f
        private set

    /** 收到过数据没有。 */
    var hasData = false
        private set

    val trailSize: Int get() = count

    fun add(x: Float, y: Float) {
        this.x = x
        this.y = y
        hasData = true
        copied = null
        val slot = (head + count) % capacity
        xs[slot] = x
        ys[slot] = y
        if (count < capacity) count++ else head = (head + 1) % capacity
        val r = hypot(x, y)
        if (r >= StickMath.ROUNDNESS_MIN_RADIUS) {
            val s = StickMath.sectorOf(x, y)
            if (r > sectorMax[s]) {
                sectorMax[s] = r
                measured = null
            }
        }
    }

    fun roundness(): Roundness = measured ?: measureRoundness().also { measured = it }

    private fun measureRoundness(): Roundness {
        var filled = 0
        var sum = 0.0
        for (r in sectorMax) {
            if (r == EMPTY_SECTOR) continue
            filled++
            sum += abs(r - 1f)
        }
        if (filled < StickMath.SECTORS_NEEDED) return Roundness(null, StickMath.SECTORS_NEEDED - filled)
        return Roundness((sum / filled).toFloat(), 0)
    }

    /** 当前位置。 */
    fun point(): StickPoint = StickPoint(x, y)

    /** 轨迹的拷贝，从旧到新。没有新的点时还是上一次那一份。 */
    fun trail(): StickTrail {
        if (count == 0) return StickTrail.EMPTY
        copied?.let { return it }
        val outX = FloatArray(count)
        val outY = FloatArray(count)
        val first = minOf(count, capacity - head)
        xs.copyInto(outX, 0, head, head + first)
        ys.copyInto(outY, 0, head, head + first)
        if (first < count) {
            xs.copyInto(outX, first, 0, count - first)
            ys.copyInto(outY, first, 0, count - first)
        }
        return StickTrail(outX, outY).also { copied = it }
    }

    /** 清掉轨迹和各段的统计；当前位置留着。 */
    fun clear() {
        head = 0
        count = 0
        copied = null
        measured = null
        sectorMax.fill(EMPTY_SECTOR)
    }

    companion object {
        const val TRAIL_CAPACITY = 512
        private const val EMPTY_SECTOR = -1f
    }
}
