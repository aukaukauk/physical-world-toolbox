package dev.toolbox.feature.colortemp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * 色温计的办法和累积窗口（纯逻辑，单元测试覆盖）。
 *
 * - **代数**：相机离开 Open（退后台、关掉、出错）、重新进入 Open、换办法时一律加一。分析线程每帧开头看一眼，
 *   变了就清空最近的窗口，所以回到前台后不会拿旧场景的帧和新场景的帧一起算中位数。
 *   主线程（相机状态）和分析线程（发现不报白平衡结果）都会改它，用 [AtomicInteger]。
 * - **办法**：相机打开后按能力选；某台相机已经被发现不报白平衡结果时，记住它，之后重新打开直接用日光预设，
 *   不再先试自动白平衡、过 [noNeutralFrames] 帧再退回（那样白平衡要来回切两次）。
 *
 * 办法相关的方法互斥（`@Synchronized`）；窗口相关的（[beginFrame]、[neutralSeen]、[add]）只在分析线程上调用。
 */
internal class CctTracker(
    private val window: Int = WINDOW,
    private val minFrames: Int = MIN_FRAMES,
    private val publishIntervalNanos: Long = PUBLISH_INTERVAL_NANOS,
    private val noNeutralFrames: Int = NO_NEUTRAL_FRAMES,
) {
    private val generationCounter = AtomicInteger(0)

    /** 当前代数。 */
    val generation: Int get() = generationCounter.get()

    private val _method = MutableStateFlow<CctMethod?>(null)

    /** 估计办法；相机还没打开过时为 null。在锁里改，主线程和分析线程的改动不会乱序。 */
    val method: StateFlow<CctMethod?> = _method.asStateFlow()

    private var open = false
    private var cameraId: String? = null
    private var daylightSupported = false

    /** 已经发现不报白平衡结果的相机。 */
    private val silentCameras = HashSet<String>()

    /** 相机打开了（主线程）。返回选好的办法；代数加一，调用方清空显示的读数。 */
    @Synchronized
    fun cameraOpened(cameraId: String, hasCalibration: Boolean, daylightSupported: Boolean): CctMethod {
        open = true
        this.cameraId = cameraId
        this.daylightSupported = daylightSupported
        val m = when {
            hasCalibration && cameraId !in silentCameras -> CctMethod.AWB_NEUTRAL
            daylightSupported -> CctMethod.DAYLIGHT_PRESET
            else -> CctMethod.UNSUPPORTED
        }
        _method.value = m
        generationCounter.incrementAndGet()
        return m
    }

    /** 相机状态离开了 Open（主线程）。原来是打开的就让代数加一并返回 true（调用方清空显示的读数）。 */
    @Synchronized
    fun cameraLeft(): Boolean {
        if (!open) return false
        open = false
        generationCounter.incrementAndGet()
        return true
    }

    // ── 只在分析线程上用 ──
    private var seenGeneration = -1
    private val mireds = ArrayDeque<Double>()
    private val duvs = ArrayDeque<Double>()
    private val times = ArrayDeque<Long>()
    private var withoutNeutral = 0
    private var lastPublish = Long.MIN_VALUE

    /** 每帧开头调用：代数变了就清空窗口。返回这一帧所属的代数。 */
    fun beginFrame(): Int {
        val g = generation
        if (seenGeneration != g) {
            seenGeneration = g
            mireds.clear()
            duvs.clear()
            times.clear()
            withoutNeutral = 0
            lastPublish = Long.MIN_VALUE
        }
        return g
    }

    /** 这一帧有白平衡结果。 */
    fun neutralSeen() {
        withoutNeutral = 0
    }

    /**
     * 这一帧没有白平衡结果（[frameGeneration] 是 [beginFrame] 的返回值）。连续 [noNeutralFrames] 帧后记住这台相机、
     * 改用日光预设（不支持时 UNSUPPORTED），代数加一，返回新办法；否则返回 null。
     */
    fun neutralMissing(frameGeneration: Int): CctMethod? {
        if (++withoutNeutral < noNeutralFrames) return null
        return fallBack(frameGeneration)
    }

    @Synchronized
    private fun fallBack(frameGeneration: Int): CctMethod? {
        // 这期间相机关过、重开过，这些帧不算数
        if (generation != frameGeneration || _method.value != CctMethod.AWB_NEUTRAL) return null
        cameraId?.let(silentCameras::add)
        val m = if (daylightSupported) CctMethod.DAYLIGHT_PRESET else CctMethod.UNSUPPORTED
        _method.value = m
        generationCounter.incrementAndGet()
        return m
    }

    /** 一帧的估计进窗口。到了发布的时候返回窗口的中位数（色温按 mired 取中位数，Duv），否则 null。 */
    fun add(kelvin: Double, duv: Double, nanos: Long): Pair<Double, Double>? {
        mireds.addLast(1e6 / kelvin)
        duvs.addLast(duv)
        times.addLast(nanos)
        // 帧率随明暗变：按时间留，暗处帧少时至少留够 [minFrames] 帧
        while (mireds.size > window || (mireds.size > minFrames && nanos - times.first() >= WINDOW_NANOS)) {
            mireds.removeFirst()
            duvs.removeFirst()
            times.removeFirst()
        }
        if (mireds.size < minFrames) return null
        if (lastPublish != Long.MIN_VALUE && nanos - lastPublish < publishIntervalNanos) return null
        lastPublish = nanos
        return 1e6 / median(mireds) to median(duvs)
    }

    /** 窗口里现在有几帧（测试用）。 */
    val windowSize: Int get() = mireds.size

    companion object {
        /** 窗口：最近 1 秒，最多 60 帧。 */
        const val WINDOW_NANOS = 1_000_000_000L
        const val WINDOW = 60
        const val MIN_FRAMES = 5
        const val PUBLISH_INTERVAL_NANOS = 250_000_000L
        const val NO_NEUTRAL_FRAMES = 40

        fun median(values: Collection<Double>): Double {
            val sorted = values.sorted()
            val n = sorted.size
            return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
        }
    }
}
