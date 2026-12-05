package dev.toolbox.feature.elevator

import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/**
 * 测试用的合成电梯曲线：竖直加速度是分段线性的梯形脉冲（0.5 秒爬升、保持、0.5 秒回落），
 * 先加速到 [vmax]、匀速、再对称地减速，整段走 [height] 米。前后各有 [pre]、[post] 秒静止。
 */
internal class SyntheticRide(
    val accel: Double = 0.8,
    val vmax: Double = 1.75,
    val height: Double = 30.0,
    val pre: Double = 1.0,
    val post: Double = 1.0,
    val sign: Int = 1,
) {
    private val ramp = 0.5
    private val hold = vmax / accel - ramp
    private val pulse = hold + 2 * ramp
    private val cruise = (height - vmax * pulse) / vmax

    /** 真正开始加速的时刻（秒）。 */
    val startSeconds: Double get() = pre

    /** 减速结束的时刻（秒）。 */
    val stopSeconds: Double get() = pre + 2 * pulse + cruise

    val totalSeconds: Double get() = stopSeconds + post

    private val knots: List<Pair<Double, Double>> = run {
        val k = ArrayList<Pair<Double, Double>>()
        var t = 0.0
        fun at(dt: Double, v: Double) {
            t += dt
            k += t to v
        }
        k += 0.0 to 0.0
        at(pre, 0.0)
        at(ramp, accel)
        at(hold, accel)
        at(ramp, 0.0)
        at(cruise, 0.0)
        at(ramp, -accel)
        at(hold, -accel)
        at(ramp, 0.0)
        at(post, 0.0)
        k
    }

    /** 第 [t] 秒的竖直加速度（带方向）。 */
    fun a(t: Double): Double {
        for (i in 1 until knots.size) {
            val (t1, v1) = knots[i]
            if (t <= t1) {
                val (t0, v0) = knots[i - 1]
                val f = if (t1 > t0) (t - t0) / (t1 - t0) else 1.0
                return sign * (v0 + (v1 - v0) * f)
            }
        }
        return 0.0
    }

    /** 第 [t] 秒的竖直高度（带方向），数值积分（1 ms 步长）得到，用来给气压。 */
    fun heightAt(t: Double): Double {
        val step = 0.001
        var v = 0.0
        var h = 0.0
        var tau = 0.0
        while (tau < t) {
            val dt = minOf(step, t - tau)
            val a0 = a(tau)
            val a1 = a(tau + dt)
            val v1 = v + (a0 + a1) / 2 * dt
            h += (v + v1) / 2 * dt
            v = v1
            tau += dt
        }
        return h
    }

    /** 按 [rate] Hz 采样：时间（秒）和加速度，另加常数偏置、线性漂移、9 Hz 手抖和白噪。 */
    fun sample(
        rate: Double = 60.0,
        bias: Double = 0.0,
        drift: Double = 0.0,
        tremor: Double = 0.0,
        noise: Double = 0.0,
        seed: Long = 1L,
    ): Pair<DoubleArray, DoubleArray> {
        val n = (totalSeconds * rate).toInt() + 1
        val random = Random(seed)
        val t = DoubleArray(n) { it / rate }
        val a = DoubleArray(n) {
            val ti = t[it]
            a(ti) + bias + drift * ti + tremor * sin(2 * PI * 9.0 * ti) + noise * random.nextGaussian()
        }
        return t to a
    }
}
