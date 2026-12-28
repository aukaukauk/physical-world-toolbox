package dev.toolbox.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolOptionsTest {
    private enum class Unit { MM, CM }

    private val options = MemoryToolOptions()

    @Test
    fun `values come back as they were put`() {
        options.put("unit", Unit.CM)
        options.put("count", 3)
        options.put("hz", 432.5)
        options.put("on", true)
        assertEquals(Unit.CM, options.choice("unit", Unit.MM))
        assertEquals(3, options.int("count", 1, 1..6))
        assertEquals(432.5, options.doubleOrNull("hz")!!, 0.0)
        assertEquals(true, options.flag("on", false))
    }

    @Test
    fun `nothing stored gives the default`() {
        assertEquals(Unit.MM, options.choice("unit", Unit.MM))
        assertEquals(1, options.int("count", 1, 1..6))
        assertNull(options.doubleOrNull("hz"))
        assertEquals(false, options.flag("on", false))
    }

    @Test
    fun `values that no longer make sense give the default`() {
        options.write("unit", "FURLONG")
        options.write("count", "9")
        options.write("hz", "NaN")
        options.write("on", "maybe")
        assertEquals(Unit.MM, options.choice("unit", Unit.MM))
        assertEquals(1, options.int("count", 1, 1..6))
        assertNull(options.doubleOrNull("hz"))
        assertEquals(false, options.flag("on", false))
    }

    @Test
    fun `the empty store keeps nothing`() {
        ToolOptions.None.put("count", 3)
        assertNull(ToolOptions.None.read("count"))
    }
}
