package dev.toolbox.feature.colorpick

import dev.toolbox.core.camera.YuvMean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 取样的平滑和发布节拍（纯逻辑，单元测试覆盖）。
 *
 * 取消冻结、相机离开 Open（退后台、关掉、出错）时任何线程调 [reset]：代数加一，分析线程下一帧看到后
 * 丢掉平滑器里的旧颜色、从这一帧重新开始，所以不会把旧场景的颜色混进新的读数。
 * [add] 只在分析线程上调用。
 */
internal class LiveColorSampler(private val publishIntervalNanos: Long = ColorPickMath.PUBLISH_INTERVAL_NANOS) {
    private val generationCounter = AtomicInteger(0)

    val generation: Int get() = generationCounter.get()

    fun reset() {
        generationCounter.incrementAndGet()
    }

    // ── 只在分析线程上用 ──
    private var seenGeneration = -1
    private var smoothed: YuvMean? = null
    private var lastFrame = 0L
    private var lastPublish = Long.MIN_VALUE

    /** 每帧开头调用：代数变了就丢掉旧的平滑值。返回这一帧所属的代数。 */
    fun beginFrame(): Int {
        val g = generation
        if (g != seenGeneration) {
            seenGeneration = g
            smoothed = null
            lastPublish = Long.MIN_VALUE
        }
        return g
    }

    /** 一帧的平均值进平滑器；到了发布的时候返回平滑后的值，否则 null。 */
    fun add(mean: YuvMean, nanos: Long): YuvMean? {
        val s = ColorPickMath.smooth(smoothed, mean, ColorPickMath.smoothingWeight(nanos - lastFrame))
        smoothed = s
        lastFrame = nanos
        if (lastPublish != Long.MIN_VALUE && nanos - lastPublish < publishIntervalNanos) return null
        lastPublish = nanos
        return s
    }
}
