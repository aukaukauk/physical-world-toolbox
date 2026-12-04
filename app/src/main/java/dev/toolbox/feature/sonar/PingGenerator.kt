package dev.toolbox.feature.sonar

import dev.toolbox.core.audio.AudioGenerator
import kotlin.math.roundToLong

/**
 * 发声：先静音 [leadSeconds]（避开开头的淡入，也让录音先跑起来），然后每 [SonarMath.PING_PERIOD_SECONDS] 发一声 chirp，
 * 一共 [pings] 声（[Int.MAX_VALUE] 为一直发）。发完之后只出静音。位置全按采样位置算。
 */
class PingGenerator(
    sampleRate: Int,
    private val pings: Int = Int.MAX_VALUE,
    leadSeconds: Double = LEAD_SECONDS,
) : AudioGenerator {

    private val chirp = SonarMath.chirp(sampleRate, SonarMath.CHIRP_AMPLITUDE)
    private val period = SonarMath.periodSamples(sampleRate).toLong()
    private val lead = (leadSeconds * sampleRate).roundToLong()

    /** 第 [index] 声从第几帧开始。 */
    fun frameOf(index: Int): Long = lead + index * period

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        out.fill(0f, 0, frames)
        val end = startFrame + frames
        // 从可能还没响完的那一声开始（周期比 chirp 长得多，最多跨进来一声）
        var j = if (startFrame <= lead) 0L else (startFrame - lead) / period
        while (j < pings) {
            val begin = lead + j * period
            if (begin >= end) break
            val from = maxOf(startFrame, begin)
            val to = minOf(end, begin + chirp.size)
            for (f in from until to) out[(f - startFrame).toInt()] = chirp[(f - begin).toInt()]
            j++
        }
    }

    companion object {
        const val LEAD_SECONDS = 0.1
    }
}
