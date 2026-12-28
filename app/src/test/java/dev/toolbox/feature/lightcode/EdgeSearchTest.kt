package dev.toolbox.feature.lightcode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt
import kotlin.random.Random

class EdgeSearchTest {
    /** 找边框时用的几种大小：从多远开始找、纯底色要连着几个。 */
    private val sizes = listOf(132 to 17, 105 to 13, 84 to 11, 67 to 8, 54 to 7, 43 to 5, 34 to 5, 20 to 6, 0 to 5)

    /** 每种大小都从头扫一遍的找法，[EdgeSearch] 找到的要和它一模一样。 */
    private fun scanFromStart(p: FloatArray, from: Int, run: Int): Float {
        for (at in maxOf(from, 6)..p.size - run) {
            var low = p[at]
            var high = p[at]
            var i = 1
            while (i < run) {
                low = minOf(low, p[at + i])
                high = maxOf(high, p[at + i])
                if (high - low > 3f + high * 0.06f) break
                i++
            }
            if (i < run || high < 50f) continue
            val bright = (low + high) / 2
            var dark = p[at - 1]
            for (back in 2..5) dark = minOf(dark, p[at - back])
            if (dark > bright * 0.75f) continue
            val half = (bright + dark) / 2
            var k = at
            while (k > at - 5 && p[k - 1] > half) k--
            val span = p[k] - p[k - 1]
            return if (span > 0.5f) k - (p[k] - half) / span else k.toFloat()
        }
        return -1f
    }

    /** 一条射线：一段一段不同的亮度，带着噪声和渐变；和相机取出来的一样是 0.25 的倍数。 */
    private fun ray(random: Random): FloatArray {
        val levels = listOf(10, 30, 44, 47, 50, 52, 60, 90, 150, 200, 250)
        val values = ArrayList<Float>()
        val size = random.nextInt(4, 330)
        while (values.size < size) {
            val level = levels[random.nextInt(levels.size)] + random.nextFloat() * 6 - 3
            val noise = listOf(0f, 0.25f, 1f, 2f, 4f, 8f)[random.nextInt(6)]
            val slope = listOf(0f, 0f, 0f, 0.2f, -0.2f, 1f, -1f)[random.nextInt(7)]
            repeat(random.nextInt(1, 40)) { i ->
                val v = level + slope * i + (random.nextFloat() * 2 - 1) * noise
                values += (v * 4).roundToInt().coerceIn(0, 1020) / 4f
            }
        }
        return values.take(size).toFloatArray()
    }

    @Test
    fun `finds the same edges as scanning every ray from the start for each size`() {
        val random = Random(11)
        val search = EdgeSearch(8)
        var found = 0
        repeat(300) {
            val rays = List(8) { ray(random) }
            val starts = IntArray(rays.size + 1)
            rays.forEachIndexed { i, r -> starts[i + 1] = starts[i] + r.size }
            search.scan(rays.flatMap { it.toList() }.toFloatArray(), starts)
            for ((from, run) in sizes) for (i in rays.indices) {
                val expected = scanFromStart(rays[i], from, run)
                assertEquals("ray $i from $from run $run", expected, search.find(i, from, run), 0f)
                if (expected > 0) found++
            }
        }
        assertTrue(found > 1000)
    }

    @Test
    fun `an edge sits where the light crosses half way between dark and ground`() {
        val search = EdgeSearch(1)
        search.scan(FloatArray(40) { if (it < 20) 20f else if (it == 20) 90f else 100f }, intArrayOf(0, 40))
        // 深 20、亮 100，一半是 60，落在第 19 个（20）和第 20 个（90）之间
        assertEquals(20 - 30f / 70, search.find(0, 6, 5), 1e-4f)
    }

    @Test
    fun `a dark picture and an even one have no edges`() {
        val search = EdgeSearch(2)
        search.scan(FloatArray(400) { if (it < 200) 12f + it % 3 else 180f }, intArrayOf(0, 200, 400))
        for ((from, run) in sizes) for (ray in 0..1) assertEquals(-1f, search.find(ray, from, run), 0f)
    }
}
