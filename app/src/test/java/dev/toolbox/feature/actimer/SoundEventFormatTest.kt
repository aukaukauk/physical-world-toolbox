package dev.toolbox.feature.actimer

import org.junit.Assert.assertEquals
import org.junit.Test

/** 声音事件类页面共用的读数格式化。 */
class SoundEventFormatTest {

    @Test
    fun `negative values use a real minus sign`() {
        assertEquals("1.284", formatFixed(1.2844, 3))
        assertEquals("−0.50", formatFixed(-0.5, 2))
    }
}
