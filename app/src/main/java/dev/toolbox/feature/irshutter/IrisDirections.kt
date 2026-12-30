package dev.toolbox.feature.irshutter

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 开合时只有半径改变。最后一条线仍然取第六次转角，保留原来的浮点舍入。 */
internal object IrisDirections {
    private fun angle(i: Int) = PI / 3 * i - PI / 2
    private val dx = FloatArray(7) { cos(angle(it)).toFloat() }
    private val dy = FloatArray(7) { sin(angle(it)).toFloat() }
    fun x(i: Int): Float = dx[i]
    fun y(i: Int): Float = dy[i]
}
