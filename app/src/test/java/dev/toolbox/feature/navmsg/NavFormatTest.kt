package dev.toolbox.feature.navmsg

import org.junit.Assert.assertEquals
import org.junit.Test

class NavFormatTest {

    @Test
    fun `hex groups four bytes`() {
        val data = ByteArray(9) { (it * 0x11 + 0x8B).toByte() }
        assertEquals("8B9CADBE CFE0F102 13", NavFormat.hex(data))
        assertEquals("", NavFormat.hex(ByteArray(0)))
    }

    @Test
    fun `orbit numbers`() {
        assertEquals("26,560", NavFormat.kilometers(26_559_592.0))
        assertEquals("0.0123", NavFormat.eccentricity(0.01234))
        assertEquals("55.1", NavFormat.degrees(55.1))
        assertEquals("4.7", NavFormat.meters(4.676))
        assertEquals("0.0", NavFormat.meters(-0.01))
        assertEquals("−1.5", NavFormat.degrees(-1.5))
    }

    @Test
    fun `dates and durations`() {
        assertEquals("1970-01-01", NavFormat.date(0))
        assertEquals("2024-02-10", NavFormat.date(19_763))
        assertEquals("12:34", NavFormat.elapsed(754))
        assertEquals("0:07", NavFormat.elapsed(7))
        assertEquals("1:02:03", NavFormat.elapsed(3_723))
        assertEquals("0:00", NavFormat.elapsed(-3))
    }
}
