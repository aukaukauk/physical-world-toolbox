package dev.toolbox.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DragHeadingTest {
    // 4 dp 是 8 像素
    private val heading = DragHeading(Density(2f))

    private fun right() = heading.agrees(Offset(1000f, 0f))
    private fun left() = heading.agrees(Offset(-1000f, 0f))

    @Test
    fun `a sudden stop measured backwards is caught`() {
        heading.start(Offset(16f, 0f))
        repeat(20) { heading.move(Offset(5f, 0f)) }
        assertTrue(right())
        assertFalse(left())
    }

    @Test
    fun `trembling while the finger rests does not turn it`() {
        heading.start(Offset(16f, 0f))
        repeat(20) { heading.move(Offset(5f, 0f)) }
        repeat(50) { heading.move(Offset(if (it % 2 == 0) -0.6f else 0.6f, 0.3f - it % 3 * 0.3f)) }
        heading.move(Offset(-0.6f, 0f))
        assertFalse(left())
    }

    @Test
    fun `going back a little way turns it`() {
        heading.start(Offset(16f, 0f))
        repeat(20) { heading.move(Offset(5f, 0f)) }
        repeat(3) { heading.move(Offset(-4f, 0f)) }
        assertTrue(left())
        assertFalse(right())
    }

    @Test
    fun `any speed counts before a direction shows`() {
        heading.start()
        heading.move(Offset(3f, 0f))
        assertTrue(right())
        assertTrue(left())
    }

    @Test
    fun `sideways speed on a slanted path is fine`() {
        heading.start(Offset(12f, 12f))
        assertTrue(heading.agrees(Offset(900f, -100f)))
        assertFalse(heading.agrees(Offset(-900f, 100f)))
    }
}
