package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class WheelMathTest {

    @Test
    fun `a length splits into hours, minutes and seconds and back`() {
        assertEquals(listOf(1, 30, 0), WheelMath.split(5_400, hours = true))
        assertEquals(listOf(1, 23), WheelMath.split(83, hours = false))
        for (seconds in listOf(0, 1, 59, 60, 3_599, 3_600, 45_296, WheelMath.MAX_HOURS * 3_600 + 3_599)) {
            assertEquals(seconds, WheelMath.seconds(WheelMath.split(seconds, hours = true)))
        }
    }

    @Test
    fun `without an hours wheel the longest interval still fits on the minutes`() {
        assertEquals(listOf(59, 59), WheelMath.split(3_599, hours = false))
        assertEquals(3_599, WheelMath.seconds(listOf(59, 59)))
    }

    @Test
    fun `a count splits into its digits and back`() {
        assertEquals(listOf(0, 7, 5), WheelMath.digits(75, 3))
        for (value in 0..999) assertEquals(value, WheelMath.number(WheelMath.digits(value, 3)))
    }
}
