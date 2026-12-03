package dev.toolbox.feature.datasource

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 麦克风数据源页的计算：电平（dBFS）和峰值。纯函数，不依赖真实的麦克风，单元测试覆盖。
 *
 * 采样已归一化到 −1..1（见 `AudioFrame`），所以 0 dBFS 是满幅方波的均方根。
 * 满幅正弦波的均方根是 1/√2，约 −3.0 dBFS。
 */
object AudioLevelMath {

    /** 电平下限。全零的帧（静音、刚打开）返回它，而不是负无穷。 */
    const val FLOOR_DBFS = -120f

    /** 均方根。空数组返回 0。 */
    fun rms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s
        return sqrt(sum / samples.size).toFloat()
    }

    /** 均方根换算成 dBFS，不低于 [FLOOR_DBFS]。 */
    fun dbfs(rms: Float): Float {
        if (rms <= 0f || rms.isNaN()) return FLOOR_DBFS
        return max(FLOOR_DBFS, (20.0 * log10(rms.toDouble())).toFloat())
    }

    /** 一帧的电平。 */
    fun levelDbfs(samples: FloatArray): Float = dbfs(rms(samples))

    /** 一帧里绝对值最大的采样（判断削波）。空数组返回 0。 */
    fun peak(samples: FloatArray): Float {
        var p = 0f
        for (s in samples) {
            val a = abs(s)
            if (a > p) p = a
        }
        return p
    }
}
