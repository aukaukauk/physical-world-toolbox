package dev.toolbox.feature.dualfreq

import org.junit.Assert.assertEquals
import org.junit.Test

class DualFreqFormatTest {

    @Test
    fun `delta TEC has a sign and a real minus`() {
        assertEquals("+0.42", DualFreqFormat.deltaTecu(0.4249))
        assertEquals("−0.42", DualFreqFormat.deltaTecu(-0.42))
        assertEquals("0.00", DualFreqFormat.deltaTecu(-0.001))
        assertEquals("0.00", DualFreqFormat.deltaTecu(0.0))
    }

    @Test
    fun `noise keeps one decimal below ten`() {
        assertEquals("7.8", DualFreqFormat.noiseTecu(7.76))
        assertEquals("12", DualFreqFormat.noiseTecu(11.6))
    }

    @Test
    fun `centimeters and millimeters`() {
        assertEquals("+9.6", DualFreqFormat.signedCentimeters(0.096))
        assertEquals("−0.3", DualFreqFormat.signedCentimeters(-0.003))
        assertEquals("0.0", DualFreqFormat.signedCentimeters(-0.0004))
        assertEquals("9.6", DualFreqFormat.centimeters(0.0961))
        assertEquals("4", DualFreqFormat.millimeters(0.0041))
    }

    @Test
    fun `meters degrees and durations`() {
        assertEquals("4.1", DualFreqFormat.meters(4.06))
        assertEquals("−1.5", DualFreqFormat.meters(-1.5))
        assertEquals("63", DualFreqFormat.degrees(62.6))
        assertEquals(4L to 10L, DualFreqFormat.minutesAndSeconds(250))
        assertEquals(0L to 0L, DualFreqFormat.minutesAndSeconds(-5))
    }
}
