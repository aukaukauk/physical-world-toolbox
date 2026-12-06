package dev.toolbox.feature.actimer

import org.junit.Assert.assertEquals
import org.junit.Test

/** 声音事件类页面共用的读数格式化。 */
class SoundEventFormatTest {

    @Test
    fun `signed values use a real minus sign and no sign for zero`() {
        assertEquals("+4.2", formatSigned(4.2, 1))
        assertEquals("−3.0", formatSigned(-2.96, 1))
        assertEquals("0.0", formatSigned(-0.04, 1))
        assertEquals("0.0", formatSigned(0.0, 1))
        assertEquals("+600", formatSigned(600.2, 0))
        assertEquals("1.284", formatFixed(1.2844, 3))
        assertEquals("−0.50", formatFixed(-0.5, 2))
    }
}
