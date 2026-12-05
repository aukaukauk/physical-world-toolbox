package dev.toolbox.feature.mains

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** 电网频率表测试用的合成信号。 */
object MainsSignals {
    /** 一个正弦分量：频率是电网频率的 [multiplier] 倍（[multiplier] 为 0 时 [hz] 是固定频率）。 */
    data class Part(val multiplier: Int, val amplitude: Double, val hz: Double = 0.0)

    /**
     * 一段连续的信号：电网频率按 [mainsHz]（第几秒 → 频率）走，各分量的相位逐采样累加，频率变化时也连续；
     * 加标准差 [sigma] 的高斯白噪声。按 [frameSize] 一帧一帧取。
     */
    class Source(
        private val rate: Int,
        private val parts: List<Part>,
        private val sigma: Double,
        private val mainsHz: (Double) -> Double,
        seed: Int = 11,
    ) {
        private val random = Random(seed)
        private val phases = DoubleArray(parts.size)

        /** 已经取了多少个采样。 */
        var position = 0L
            private set

        fun next(frameSize: Int): FloatArray = FloatArray(frameSize) {
            val t = position.toDouble() / rate
            val f = mainsHz(t)
            var x = gaussian(random) * sigma
            for ((i, p) in parts.withIndex()) {
                x += p.amplitude * sin(phases[i])
                val hz = if (p.multiplier == 0) p.hz else p.multiplier * f
                phases[i] = (phases[i] + 2 * PI * hz / rate) % (2 * PI)
            }
            position++
            x.toFloat()
        }
    }

    /** Box–Muller。 */
    fun gaussian(r: Random): Double {
        var u = r.nextDouble()
        while (u <= 1e-300) u = r.nextDouble()
        return sqrt(-2.0 * ln(u)) * cos(2 * PI * r.nextDouble())
    }

    /**
     * 把 [source] 的 [seconds] 秒一帧一帧喂给 [analyzer]，返回它发出的全部帧。
     * 时间戳是帧末尾的采样时刻，从 [startNanos] 起算；[gapAfterSeconds] 之后时间戳跳过 [gapNanos]（信号照样接着走）。
     */
    fun run(
        analyzer: MainsAnalyzer,
        source: Source,
        seconds: Double,
        rate: Int = 48_000,
        frameSize: Int = rate / 50,
        startNanos: Long = 1_000_000_000L,
        gapAfterSeconds: Double = Double.POSITIVE_INFINITY,
        gapNanos: Long = 0L,
    ): List<MainsFrame> {
        val out = ArrayList<MainsFrame>()
        val frames = (seconds * rate / frameSize).toInt()
        var shift = 0L
        for (k in 0 until frames) {
            val samples = source.next(frameSize)
            val end = source.position
            if (shift == 0L && end.toDouble() / rate > gapAfterSeconds) shift = gapNanos
            val ts = startNanos + shift + end * 1_000_000_000L / rate
            analyzer.process(samples, rate, ts)?.let(out::add)
        }
        return out
    }
}
