package dev.toolbox.feature.pairrange

import dev.toolbox.feature.sonar.SonarMath
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** 和 [PairMath.chirp] 同一条连续时间的 chirp（幅度 1），可以放在小数采样位置上。[t] 是距 chirp 起点的秒数。 */
internal fun chirpAt(t: Double, rate: Int): Double {
    val n = (PairMath.CHIRP_SECONDS * rate).roundToInt()
    val length = (n - 1).toDouble() / rate
    if (t < 0 || t > length) return 0.0
    val k = (SonarMath.CHIRP_HIGH_HZ - SonarMath.CHIRP_LOW_HZ) / PairMath.CHIRP_SECONDS
    val window = 0.5 - 0.5 * cos(2 * PI * t / length)
    return window * sin(2 * PI * (SonarMath.CHIRP_LOW_HZ * t + k * t * t / 2))
}

/** 高斯白噪（Box–Muller），固定种子。 */
internal fun Random.gaussian(): Double {
    val u = nextDouble().coerceAtLeast(1e-12)
    val v = nextDouble()
    return sqrt(-2 * ln(u)) * cos(2 * PI * v)
}

/**
 * 合成录音：[seconds] 秒，各 chirp（起点的采样位置可以是小数, 幅度）叠加，再加标准差 [noise] 的高斯白噪。
 */
internal fun recording(
    rate: Int,
    seconds: Double,
    chirps: List<Pair<Double, Double>>,
    noise: Double,
    seed: Int = 5,
): FloatArray {
    val n = (seconds * rate).toInt()
    val x = DoubleArray(n)
    val length = PairMath.CHIRP_SECONDS * rate + 2
    for ((start, amplitude) in chirps) {
        val from = maxOf(0, start.toInt())
        val to = minOf(n, (start + length).toInt())
        for (i in from until to) x[i] += amplitude * chirpAt((i - start) / rate, rate)
    }
    val random = Random(seed)
    return FloatArray(n) { (x[it] + if (noise > 0) noise * random.gaussian() else 0.0).toFloat() }
}

/** 按 [chunk] 个采样一帧喂给检测器，收齐所有事件。 */
internal fun detectAll(x: FloatArray, rate: Int, chunk: Int = 960): List<ChirpEvent> {
    val detector = ChirpDetector(rate)
    val events = mutableListOf<ChirpEvent>()
    var i = 0
    while (i < x.size) {
        events += detector.push(x.copyOfRange(i, minOf(x.size, i + chunk)))
        i += chunk
    }
    return events
}
