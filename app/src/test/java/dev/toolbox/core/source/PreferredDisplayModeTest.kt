package dev.toolbox.core.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreferredDisplayModeTest {

    private fun mode(id: Int, hz: Float, width: Int = 1200, height: Int = 2608) = DisplayModeInfo(id, width, height, hz)

    /** 实测的 Redmi：1200×2608 下 60 / 90 / 120 / 144 / 165 / 185 Hz。 */
    private val redmi = listOf(
        mode(1, 60f), mode(2, 90f), mode(3, 120f), mode(4, 144f), mode(5, 165f), mode(6, 185f),
    )

    @Test
    fun `picks the highest mode not above 120 Hz at the current resolution`() {
        assertEquals(3, choosePreferredDisplayMode(redmi, current = mode(1, 60f))?.id)
        assertEquals(3, choosePreferredDisplayMode(redmi, current = mode(2, 90f))?.id)
    }

    @Test
    fun `asks for nothing when the screen already runs at 120 Hz or faster`() {
        assertNull(choosePreferredDisplayMode(redmi, current = mode(3, 120f)))
        assertNull(choosePreferredDisplayMode(redmi, current = mode(3, 119.98f)))
        assertNull(choosePreferredDisplayMode(redmi, current = mode(6, 185f)))
    }

    @Test
    fun `never switches resolution to get a higher refresh rate`() {
        val modes = listOf(mode(1, 60f, 1080, 2400), mode(2, 120f, 1440, 3200), mode(3, 60f, 1440, 3200))
        assertNull(choosePreferredDisplayMode(modes, current = mode(1, 60f, 1080, 2400)))
        assertEquals(2, choosePreferredDisplayMode(modes, current = mode(3, 60f, 1440, 3200))?.id)
    }

    @Test
    fun `a 90 Hz panel gets its 90 Hz mode, a 60 Hz panel gets nothing`() {
        val pixel90 = listOf(mode(1, 60f), mode(2, 90f))
        assertEquals(2, choosePreferredDisplayMode(pixel90, current = mode(1, 60f))?.id)
        assertNull(choosePreferredDisplayMode(listOf(mode(1, 60f)), current = mode(1, 60f)))
    }

    @Test
    fun `animations ask for the highest rate not above 120 Hz`() {
        assertEquals(120f, boostRefreshRate(listOf(120f, 90f, 60f, 30f)))
        assertEquals(120.00001f, boostRefreshRate(listOf(60f, 120.00001f, 185f)))
        assertEquals(90f, boostRefreshRate(listOf(60f, 90f)))
        // 只有一档就没得选
        assertNull(boostRefreshRate(listOf(60f)))
        assertNull(boostRefreshRate(listOf(60f, 60.000004f)))
        assertNull(boostRefreshRate(emptyList()))
    }
}
