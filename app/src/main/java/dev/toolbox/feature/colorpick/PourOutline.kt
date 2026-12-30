package dev.toolbox.feature.colorpick

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 两层波纹只有半径不同。方向只算一次，同一帧的两层共用起伏，不改变坐标的运算顺序。 */
internal class PourOutline {
    private val wave = FloatArray(POINTS)
    private var last = Float.NaN

    fun update(progress: Float) {
        if (last == progress) return
        for (i in wave.indices) {
            wave[i] = 1 + 0.035f * sin(five[i] + 3 * progress) + 0.02f * sin(nine[i] - 4 * progress)
        }
        last = progress
    }

    inline fun trace(cx: Float, cy: Float, radius: Float, point: (Int, Float, Float) -> Unit) {
        for (i in wave.indices) {
            val scale = radius * wave[i]
            point(i, cx + scale * dx[i], cy + scale * dy[i])
        }
    }
}

private const val POINTS = 180
private fun angle(i: Int) = 2 * PI.toFloat() * i / POINTS
private val dx = FloatArray(POINTS) { cos(angle(it)) }
private val dy = FloatArray(POINTS) { sin(angle(it)) }
private val five = FloatArray(POINTS) { 5 * angle(it) }
private val nine = FloatArray(POINTS) { 9 * angle(it) }
