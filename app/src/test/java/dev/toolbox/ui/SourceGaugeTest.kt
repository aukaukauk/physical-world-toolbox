package dev.toolbox.ui

import androidx.compose.runtime.snapshots.Snapshot
import dev.toolbox.core.catalog.DataSourceId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class SourceGaugeTest {

    @Test
    fun `every source has a gauge and uncalibrated types share the calibrated one`() {
        DataSourceId.entries.forEach { SourceGauge.of(it) }
        assertEquals(SourceGauge.of(1), SourceGauge.of(35))
        assertEquals(SourceGauge.of(4), SourceGauge.of(16))
        assertEquals(SourceGauge.of(2), SourceGauge.of(14))
        assertEquals(SourceGauge.EVENT, SourceGauge.of(17))
    }

    @Test
    fun `gravity pulls down when upright and to the lower side when tilted`() {
        val upright = GaugeMath.fall(0f, 9.81f, 10f)
        assertEquals(0f, upright.x, 1e-4f)
        assertEquals(10f, upright.y, 1e-4f)
        // 左边抬高时读数 x 为负，重力往右
        assertTrue(GaugeMath.fall(-5f, 8f, 10f).x > 0f)
        // 平放在桌上时在中间；甩动时不会跑出去
        assertEquals(0f, GaugeMath.fall(0f, 0f, 10f).getDistance(), 1e-4f)
        assertEquals(10f, GaugeMath.fall(40f, 40f, 10f).getDistance(), 1e-3f)
    }

    @Test
    fun `faster turns draw longer arcs in the turning direction`() {
        val slow = GaugeMath.spin(floatArrayOf(0f, 0f, -0.5f))
        val fast = GaugeMath.spin(floatArrayOf(0f, 0f, -4f))
        assertTrue(slow in 8f..fast)
        assertEquals(-fast, GaugeMath.spin(floatArrayOf(0f, 0f, 4f)), 1e-3f)
        assertTrue(GaugeMath.spin(floatArrayOf(0f, 0f, -90f)) <= 330f)
    }

    @Test
    fun `rays light up with brightness`() {
        assertEquals(0f, GaugeMath.lightRays(0f), 0f)
        assertEquals(8f, GaugeMath.lightRays(50_000f), 0f)
        assertTrue(GaugeMath.lightRays(300f) in 4.5f..5.5f)
        assertEquals(0f, GaugeMath.lightRays(-3f), 0f)
    }

    @Test
    fun `yaw comes from the quaternion, with or without w`() {
        val half = Math.toRadians(15.0)
        val z = sin(half).toFloat()
        val w = cos(half).toFloat()
        assertEquals(-30f, GaugeMath.yaw(floatArrayOf(0f, 0f, z, w)), 1e-2f)
        assertEquals(-30f, GaugeMath.yaw(floatArrayOf(0f, 0f, z)), 1e-2f)
    }

    @Test
    fun `gauges glide to the reading and then rest`() {
        val glide = GaugeGlide<String>()
        assertNull(glide.at("a"))
        assertTrue(glide.step(mapOf("a" to floatArrayOf(0f)), 0.016f))
        assertArrayEquals(floatArrayOf(0f), glide.at("a"), 0f)
        assertTrue(glide.step(mapOf("a" to floatArrayOf(10f)), 0.016f))
        assertTrue(glide.at("a")!![0] in 0.1f..9.9f)
        var frames = 0
        while (glide.step(mapOf("a" to floatArrayOf(10f)), 0.016f)) assertTrue(++frames < 300)
        assertEquals(10f, glide.at("a")!![0], 0.05f)
        assertFalse(glide.step(mapOf("a" to floatArrayOf(10f)), 0.016f))
        // 读数没了就去掉；数组长度变了直接换
        assertTrue(glide.step(emptyMap(), 0.016f))
        assertNull(glide.at("a"))
        glide.step(mapOf("b" to floatArrayOf(1f)), 0.016f)
        glide.step(mapOf("b" to floatArrayOf(5f, 6f)), 0.016f)
        assertArrayEquals(floatArrayOf(5f, 6f), glide.at("b"), 0f)
    }

    @Test
    fun `a flipped quaternion does not take the long way round`() {
        val glide = GaugeGlide<String>()
        glide.step(mapOf("q" to floatArrayOf(0f, 0f, 0.6f, 0.8f)), 0.016f)
        glide.step(mapOf("q" to floatArrayOf(0f, 0f, -0.6f, -0.8f)), 0.016f)
        assertArrayEquals(floatArrayOf(0f, 0f, -0.6f, -0.8f), glide.at("q"), 1e-5f)
    }

    @Test
    fun `a gauge ignores noise the picture cannot show`() {
        val still = SourceGauge.entries - changes.keys
        assertEquals(setOf(SourceGauge.BLUETOOTH, SourceGauge.VENDOR, SourceGauge.EVENT, SourceGauge.VALUE), still.toSet())
        still.forEach { assertEquals(0f, GaugeMath.motion(it, null, floatArrayOf(3f)), 0f) }
        for ((gauge, readings) in changes) for (dp in listOf(42f, 76f)) {
            val (from, noisy, changed) = readings
            assertTrue("$gauge", GaugeMath.looksSame(gauge, from, noisy, dp))
            assertFalse("$gauge", GaugeMath.looksSame(gauge, from, changed, dp))
            // 读数来了、没了都要重画；含非有限值的当没有读数
            assertFalse("$gauge", GaugeMath.looksSame(gauge, null, from, dp))
            assertFalse("$gauge", GaugeMath.looksSame(gauge, from, null, dp))
            assertTrue("$gauge", GaugeMath.looksSame(gauge, null, floatArrayOf(Float.NaN), dp))
        }
    }

    @Test
    fun `directions are compared the short way round`() {
        // 磁力计的指针从 179° 到 −179° 只差 2°；四元数取反还是同一个朝向
        val a = Math.toRadians(179.0)
        val b = Math.toRadians(-179.0)
        val needle = GaugeMath.motion(
            SourceGauge.MAGNETIC,
            floatArrayOf(sin(a).toFloat(), cos(a).toFloat(), 0f), floatArrayOf(sin(b).toFloat(), cos(b).toFloat(), 0f),
        )
        assertEquals(16f * Math.toRadians(2.0).toFloat(), needle, 1e-3f)
        val q = floatArrayOf(0.1f, 0.05f, 0.38f, 0.91f, 0f)
        assertEquals(0f, GaugeMath.motion(SourceGauge.ORIENTATION, q, FloatArray(5) { -q[it] }), 1e-3f)
    }

    @Test
    fun `a gauge stays put while the noise does not show and follows once it does`() {
        val glide = GaugeGlide(mapOf("a" to SourceGauge.ACCELERATION))
        val first = floatArrayOf(0.02f, 0.05f, 9.80f)
        assertTrue(glide.step(mapOf("a" to first), 0f))
        // 末几位在晃：不用要下一帧，画着的还是原来的样子
        assertFalse(glide.step(mapOf("a" to floatArrayOf(0.03f, 0.04f, 9.81f)), 0f))
        assertArrayEquals(first, glide.at("a"), 0f)
        // 每次只挪一点点，一直往一边：比的是画着的样子，攒够了就画
        var x = first[0]
        val drawn = (0 until 40).count {
            x += 0.005f
            glide.step(mapOf("a" to floatArrayOf(x, 0.05f, 9.80f)), 0.016f)
        }
        assertTrue(drawn > 0)
        // 真的动了：一帧一帧走过去，走到看不出差别就歇
        val target = floatArrayOf(4f, 3f, 8f)
        var frames = 0
        while (glide.step(mapOf("a" to target), 0.016f)) assertTrue(++frames < 100)
        assertTrue(frames > 5)
        assertTrue(GaugeMath.looksSame(SourceGauge.ACCELERATION, glide.at("a"), target, 42f))
    }

    @Test
    fun `only the gauge that moved is drawn again`() {
        val glide = GaugeGlide(mapOf("a" to SourceGauge.LIGHT, "b" to SourceGauge.PRESSURE))
        glide.step(mapOf("a" to floatArrayOf(300f), "b" to floatArrayOf(1013.2f)), 0f)
        Snapshot.sendApplyNotifications()
        fun watched(key: String) = HashSet<Any>().also { seen -> Snapshot.observe(readObserver = { seen.add(it) }) { glide.at(key) } }
        val a = watched("a")
        val b = watched("b")
        val changed = HashSet<Any>()
        val handle = Snapshot.registerApplyObserver { states, _ -> changed.addAll(states) }
        try {
            assertTrue(glide.step(mapOf("a" to floatArrayOf(3_000f), "b" to floatArrayOf(1013.21f)), 0.016f))
            Snapshot.sendApplyNotifications()
            assertTrue(changed.any { it in a })
            assertTrue(changed.none { it in b })
            // 又来了一个数据源：还没有读数的格子也要知道
            val c = watched("c")
            changed.clear()
            glide.step(mapOf("a" to floatArrayOf(3_000f), "b" to floatArrayOf(1013.21f), "c" to floatArrayOf(1f)), 0f)
            Snapshot.sendApplyNotifications()
            assertTrue(changed.any { it in c })
        } finally {
            handle.dispose()
        }
    }

    /** 每种会动的仪表三份读数：原来的、末几位晃了一下的、真变了的。 */
    private val changes: Map<SourceGauge, List<FloatArray>> = mapOf(
        SourceGauge.ACCELERATION to listOf(floatArrayOf(0.02f, 0.05f, 9.80f), floatArrayOf(0.03f, 0.04f, 9.81f), floatArrayOf(3f, 4f, 8f)),
        SourceGauge.ROTATION to listOf(floatArrayOf(0f, 0f, -2f), floatArrayOf(0f, 0f, -2.0005f), floatArrayOf(0f, 0f, -3f)),
        SourceGauge.MAGNETIC to listOf(floatArrayOf(20f, -30f, -35f), floatArrayOf(20.02f, -30.01f, -35f), floatArrayOf(-20f, 30f, -35f)),
        SourceGauge.LIGHT to listOf(floatArrayOf(300f), floatArrayOf(301f), floatArrayOf(2_000f)),
        SourceGauge.COLOR_TEMPERATURE to listOf(floatArrayOf(318f, 4_870f), floatArrayOf(318f, 4_872f), floatArrayOf(318f, 3_000f)),
        SourceGauge.PRESSURE to listOf(floatArrayOf(1013.25f), floatArrayOf(1013.26f), floatArrayOf(1030f)),
        SourceGauge.SOUND to listOf(floatArrayOf(-45f), floatArrayOf(-44.98f), floatArrayOf(-30f)),
        SourceGauge.SATELLITES to listOf(floatArrayOf(9f), floatArrayOf(12f), floatArrayOf(3f)),
        SourceGauge.CELLULAR to listOf(floatArrayOf(-97f), floatArrayOf(-97.01f), floatArrayOf(-96f)),
        SourceGauge.WIFI to listOf(floatArrayOf(-58f), floatArrayOf(-58.01f), floatArrayOf(-57f)),
        SourceGauge.LINEAR to listOf(floatArrayOf(2f, 1f, 0f), floatArrayOf(2.003f, 1.001f, 0f), floatArrayOf(-2f, 1f, 0f)),
        SourceGauge.GRAVITY to listOf(floatArrayOf(3f, 8f, 4f), floatArrayOf(3.005f, 7.998f, 4f), floatArrayOf(8f, 3f, 4f)),
        SourceGauge.ORIENTATION to listOf(
            floatArrayOf(0f, 0f, 0.38f, 0.92f, 0f), floatArrayOf(0f, 0f, 0.3801f, 0.92f, 0f), floatArrayOf(0f, 0f, 0.707f, 0.707f, 0f),
        ),
        SourceGauge.PROXIMITY to listOf(floatArrayOf(2f), floatArrayOf(2.01f), floatArrayOf(5f)),
        SourceGauge.LASER to listOf(floatArrayOf(843f), floatArrayOf(844f), floatArrayOf(2_000f)),
        SourceGauge.STEPS to listOf(floatArrayOf(1_000f), floatArrayOf(1_000.001f), floatArrayOf(1_002f)),
        SourceGauge.BATTERY to listOf(floatArrayOf(57f), floatArrayOf(57.1f), floatArrayOf(58f)),
    )

    @Test
    fun `the colour temperature column spreads out the warm end`() {
        assertEquals(0f, GaugeMath.kelvinLevel(1_800f), 0f)
        assertEquals(1f, GaugeMath.kelvinLevel(10_000f), 1e-5f)
        val warm = GaugeMath.kelvinLevel(4_000f) - GaugeMath.kelvinLevel(2_700f)
        val cool = GaugeMath.kelvinLevel(7_800f) - GaugeMath.kelvinLevel(6_500f)
        assertTrue(warm > 3 * cool)
    }
}
