package dev.toolbox.feature.gnsstime

import dev.toolbox.core.audio.AudioGenerator
import dev.toolbox.feature.metronome.MetronomeMath

/**
 * 整秒嘀声：按 [plan] 在每个卫星整秒对应的那一帧叠上一声「嘀」，平常 880 Hz，每分钟第 0 秒 1760 Hz。
 * 位置完全由采样位置决定（`startFrame + i`），和线程什么时候被调度无关。[plan] 为 null 时只出静音。
 * 两声的波形在构造时备好，[render] 里不分配。
 */
class SecondTickGenerator(sampleRate: Int) : AudioGenerator {

    /** 页面每个历元重算后写进来；[render] 开头读一次，这一段里不变。 */
    @Volatile
    var plan: TickPlan? = null

    private val rate = sampleRate.toLong()
    private val normal = MetronomeMath.click(NORMAL_HZ, AMPLITUDE, sampleRate)
    private val minute = MetronomeMath.click(MINUTE_HZ, AMPLITUDE, sampleRate)
    private val length = maxOf(normal.size, minute.size).toLong()

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        out.fill(0f, 0, frames)
        val p = plan ?: return
        val end = startFrame + frames
        // 从可能还在响的那一声开始（上一声的尾巴跨进了这一段）
        var k = Math.floorDiv(startFrame - length + 1 - p.anchorFrame, rate)
        while (true) {
            val tick = p.anchorFrame + k * rate
            if (tick >= end) break
            val click = if (Math.floorMod(p.anchorSecondOfMinute + k, 60L) == 0L) minute else normal
            val from = maxOf(startFrame, tick)
            val to = minOf(end, tick + click.size)
            for (f in from until to) out[(f - startFrame).toInt()] += click[(f - tick).toInt()]
            k++
        }
    }

    companion object {
        const val NORMAL_HZ = 880.0
        const val MINUTE_HZ = 1760.0
        const val AMPLITUDE = 0.8
    }
}
