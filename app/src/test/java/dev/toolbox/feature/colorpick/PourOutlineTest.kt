package dev.toolbox.feature.colorpick

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class PourOutlineTest {
    @Test
    fun `every point of both rims preserves the original float bits including reverse motion`() {
        val outline = PourOutline()
        val random = Random(6321)
        val samples = listOf(0f, 0.125f, 0.125f, 1f, 0.5f, 0f) + List(270) { random.nextFloat() }
        for (progress in samples) {
            outline.update(progress)
            val cx = random.nextFloat() * 1600
            val cy = random.nextFloat() * 2300
            val radius = random.nextFloat() * 3000
            for (r in listOf(radius + 18f, radius)) {
                var count = 0
                outline.trace(cx, cy, r) { i, x, y ->
                    assertEquals(count++, i)
                    val a = 2 * PI.toFloat() * i / 180
                    val wave = 1 + 0.035f * sin(5 * a + 3 * progress) + 0.02f * sin(9 * a - 4 * progress)
                    assertEquals((cx + r * wave * cos(a)).toRawBits(), x.toRawBits())
                    assertEquals((cy + r * wave * sin(a)).toRawBits(), y.toRawBits())
                }
                assertEquals(180, count)
            }
        }
    }
}
