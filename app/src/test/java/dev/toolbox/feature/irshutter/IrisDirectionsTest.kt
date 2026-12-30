package dev.toolbox.feature.irshutter

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Test

class IrisDirectionsTest {
    @Test
    fun `preserve the rounding of every blade including its last endpoint`() {
        for (i in 0..6) {
            val a = PI / 3 * i - PI / 2
            assertEquals(cos(a).toFloat().toRawBits(), IrisDirections.x(i).toRawBits())
            assertEquals(sin(a).toFloat().toRawBits(), IrisDirections.y(i).toRawBits())
        }
    }
}
