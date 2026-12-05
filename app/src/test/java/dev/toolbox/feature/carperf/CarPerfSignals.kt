package dev.toolbox.feature.carperf

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** 测试用的合成数据：手机任意姿态装在车上，车按给定的加速度走。 */
internal object CarPerfSignals {
    const val G = 9.81

    /** 机身 → 世界的旋转矩阵 `R = Rz(a)·Ry(b)·Rx(c)`（弧度）。世界坐标 x 朝前、y 朝左、z 朝上。 */
    fun rotation(a: Double, b: Double, c: Double): Array<DoubleArray> {
        val rz = arrayOf(doubleArrayOf(cos(a), -sin(a), 0.0), doubleArrayOf(sin(a), cos(a), 0.0), doubleArrayOf(0.0, 0.0, 1.0))
        val ry = arrayOf(doubleArrayOf(cos(b), 0.0, sin(b)), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(-sin(b), 0.0, cos(b)))
        val rx = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, cos(c), -sin(c)), doubleArrayOf(0.0, sin(c), cos(c)))
        return multiply(multiply(rz, ry), rx)
    }

    fun multiply(m: Array<DoubleArray>, n: Array<DoubleArray>): Array<DoubleArray> =
        Array(3) { i -> DoubleArray(3) { j -> (0..2).sumOf { k -> m[i][k] * n[k][j] } } }

    /** 世界坐标的向量换到机身坐标：`Rᵀ·v`。 */
    fun toBody(r: Array<DoubleArray>, v: DoubleArray): DoubleArray =
        DoubleArray(3) { i -> (0..2).sumOf { k -> r[k][i] * v[k] } }
}

/**
 * 一辆合成的车：每 1/60 s 给引擎一条加速度计读数，每到整秒（加 [fixPhaseSeconds]）给一次定位。
 *
 * @param rotation 手机机身 → 车（世界）的旋转。
 */
internal class DriveSim(
    private val engine: PerfEngine,
    private val rotation: Array<DoubleArray> = CarPerfSignals.rotation(0.7, -1.1, 0.4),
    private val fixPhaseSeconds: Double = 0.25,
    val baseNanos: Long = 5_000_000_000_000L,
    private val rateHz: Int = 60,
) {
    /** 从开始到现在的秒数。 */
    var seconds = 0.0
        private set

    /** 真实车速（m/s）。 */
    var speed = 0.0

    /** 行驶方向（度），给定位的方向角用。 */
    var bearing = 0.0

    /** 定位报的速度精度（m/s）；null 表示系统没给。 */
    var accuracy: Double? = 0.3

    /** false 时不发定位（定位断了）。 */
    var fixesOn = true

    /** 不为 null 时定位报这个速度，不报真实车速。 */
    var reportedSpeed: Double? = null

    private var nextFix = fixPhaseSeconds

    val nowNanos: Long get() = baseNanos + (seconds * 1e9).toLong()

    /**
     * 走 [duration] 秒。[forward]、[left] 是车的纵向、横向（向左为正）加速度，[vibration] 是叠加在世界坐标里的振动，
     * 参数都是这一段里的秒数。[turnRate] 是方向角每秒变几度。
     */
    fun run(
        duration: Double,
        forward: (Double) -> Double = { 0.0 },
        left: (Double) -> Double = { 0.0 },
        vibration: (Double) -> DoubleArray? = { null },
        turnRate: Double = 0.0,
    ) {
        val dt = 1.0 / rateHz
        val steps = (duration * rateHz).toInt()
        for (i in 1..steps) {
            val local = i * dt
            seconds += dt
            val a = forward(local)
            speed = max(0.0, speed + a * dt)
            bearing += turnRate * dt
            val world = doubleArrayOf(a, left(local), CarPerfSignals.G)
            vibration(local)?.let { v -> for (k in 0..2) world[k] += v[k] }
            val body = CarPerfSignals.toBody(rotation, world)
            engine.onAccel(nowNanos, body[0].toFloat(), body[1].toFloat(), body[2].toFloat())
            if (seconds >= nextFix - 1e-9) {
                val fixNanos = baseNanos + (nextFix * 1e9).toLong()
                if (fixesOn) engine.onFix(fixNanos, reportedSpeed ?: speed, accuracy, bearing)
                nextFix += 1.0
            }
        }
    }
}
