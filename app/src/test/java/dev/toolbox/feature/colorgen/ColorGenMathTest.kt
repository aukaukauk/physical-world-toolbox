package dev.toolbox.feature.colorgen

import dev.toolbox.core.camera.Rgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorGenMathTest {

    @Test
    fun presetsMatchDesignOrder() {
        assertEquals(12, ColorGenMath.PRESETS.size)
        assertEquals("#FFFFFF", ColorGenMath.PRESETS.first().hex)
        assertEquals("#A2845E", ColorGenMath.PRESETS.last().hex)
        assertEquals(3, ColorGenMath.presetIndex(Rgb(0x0A, 0x84, 0xFF)))
        assertEquals(-1, ColorGenMath.presetIndex(Rgb(1, 2, 3)))
    }

    @Test
    fun channelEditsAreClamped() {
        val c = Rgb(10, 20, 30)
        assertEquals(Rgb(255, 20, 30), ColorGenMath.withChannel(c, Channel.R, 300))
        assertEquals(Rgb(10, 0, 30), ColorGenMath.withChannel(c, Channel.G, -5))
        assertEquals(30, ColorGenMath.channel(c, Channel.B))
    }

    @Test
    fun textColorFollowsContrast() {
        assertTrue(ColorGenMath.textOnInk(Rgb(255, 255, 255)))
        assertTrue(ColorGenMath.textOnInk(Rgb(255, 214, 10)))
        assertFalse(ColorGenMath.textOnInk(Rgb(0x1C, 0x1C, 0x1E)))
        assertFalse(ColorGenMath.textOnInk(Rgb(0x0A, 0x40, 0xA0)))
        // 中等亮度的红色：白字对比度不够，用深色字
        assertTrue(ColorGenMath.textOnInk(Rgb(0xFF, 0x3B, 0x30)))
    }

    @Test
    fun hexInputIsSanitized() {
        assertEquals("#FF00AA", ColorGenMath.sanitizeHexInput("ff00aa"))
        assertEquals("#FF00AA", ColorGenMath.sanitizeHexInput(" #ff 00 aa "))
        assertEquals("#ABC", ColorGenMath.sanitizeHexInput("#abcxyz"))
        assertEquals("#123456", ColorGenMath.sanitizeHexInput("#1234567"))
        assertEquals("#", ColorGenMath.sanitizeHexInput("#"))
    }

    @Test
    fun hexInputAppliesOnlyWhenComplete() {
        assertEquals(Rgb(255, 0, 170), ColorGenMath.parseInput("#FF00AA", final = false))
        assertNull(ColorGenMath.parseInput("#F0A", final = false))
        assertEquals(Rgb(255, 0, 170), ColorGenMath.parseInput("#F0A", final = true))
        assertNull(ColorGenMath.parseInput("#F0", final = true))
    }

    @Test
    fun brightnessSteps() {
        assertEquals(50, ColorGenMath.seedBrightness(null))
        assertEquals(70, ColorGenMath.seedBrightness(0.68f))
        assertEquals(10, ColorGenMath.seedBrightness(0.01f))
        assertEquals(100, ColorGenMath.seedBrightness(1f))
        // 第一次调整：从系统亮度接管，画面不跳
        assertEquals(60, ColorGenMath.stepBrightness(null, 60, up = true))
        assertEquals(60, ColorGenMath.stepBrightness(null, 60, up = false))
        assertEquals(70, ColorGenMath.stepBrightness(60, 60, up = true))
        assertEquals(100, ColorGenMath.stepBrightness(100, 60, up = true))
        assertEquals(10, ColorGenMath.stepBrightness(10, 60, up = false))
    }

    @Test
    fun uiStateDerivations() {
        val s = ColorGenUiState(color = Rgb(1, 2, 3), channel = Channel.G)
        assertEquals(2, s.channelValue)
        assertEquals(-1, s.presetIndex)
        assertEquals(0, ColorGenUiState().presetIndex)
    }
}
