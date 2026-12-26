package dev.toolbox.feature.satpass

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** 主读数区里过境那道弧的几何：横向从升起（0）到落下（1），高度按弧顶为 1 算。纯函数，单元测试覆盖。 */
internal object PassArc {
    /** 弧顶的横向位置：还没升起时空间站停在这里。 */
    const val TOP = 0.5f

    /** 贴着地平线过去的那种，弧也有经过头顶时的一半高，画得下空间站。 */
    private const val MIN_APEX = 0.5f

    /** 弧顶多高：最高仰角 90° 为 1，越低越矮，不低于 [MIN_APEX]。 */
    fun apex(peakElevationDeg: Double): Float =
        MIN_APEX + (1 - MIN_APEX) * (peakElevationDeg / 90).coerceIn(0.0, 1.0).toFloat()

    /** 正在过境时走到哪里（0–1）；还没升起、已经落下时为 null。 */
    fun progress(riseMillis: Long, setMillis: Long, nowMillis: Long): Float? =
        if (setMillis <= riseMillis || nowMillis !in riseMillis..setMillis) {
            null
        } else {
            ((nowMillis - riseMillis).toDouble() / (setMillis - riseMillis)).toFloat()
        }

    /** 横向 [f] 处的高度，两端为 0、弧顶为 1。 */
    fun height(f: Float): Float = sin(PI * f.coerceIn(0f, 1f)).toFloat()

    /** 弧在 [f] 处的坡度换成顺时针转过的角度：上升时为负、弧顶为 0、下降时为正。[width]、[rise] 是弧的宽和高。 */
    fun tilt(f: Float, width: Float, rise: Float): Float =
        Math.toDegrees(atan2(-rise * PI * cos(PI * f.coerceIn(0f, 1f)), width.toDouble())).toFloat()
}
