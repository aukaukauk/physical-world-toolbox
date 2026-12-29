package dev.toolbox.feature.colortemp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CctTrackerTest {

    private val frameNanos = 33_000_000L

    /** 分析线程上一帧的流程：开头看代数，估计进窗口。 */
    private fun CctTracker.frame(kelvin: Double, n: Long): Pair<Double, Double>? {
        beginFrame()
        return add(kelvin, 0.0, n * frameNanos)
    }

    @Test
    fun `reopening the camera clears the window`() {
        val t = CctTracker()
        t.cameraOpened("0", hasCalibration = true, daylightSupported = true)
        for (i in 0 until 30L) t.frame(2700.0, i)
        assertEquals(30, t.windowSize)

        // 退后台：相机离开 Open；回来：办法没变，也要换代
        val before = t.generation
        assertTrue(t.cameraLeft())
        assertFalse("没打开时再离开不重复换代", t.cameraLeft())
        assertEquals(CctMethod.AWB_NEUTRAL, t.cameraOpened("0", hasCalibration = true, daylightSupported = true))
        assertEquals(before + 2, t.generation)

        // 新场景第一帧：窗口先清空，前几帧不够数不发布，发布的只有新场景
        assertNull(t.frame(6500.0, 100))
        assertEquals(1, t.windowSize)
        var published: Pair<Double, Double>? = null
        for (i in 101 until 110L) published = t.frame(6500.0, i) ?: published
        assertEquals(6500.0, published!!.first, 1e-6)
    }

    @Test
    fun `a camera without awb results is remembered`() {
        val t = CctTracker()
        assertEquals(CctMethod.AWB_NEUTRAL, t.cameraOpened("0", hasCalibration = true, daylightSupported = true))
        var switched: CctMethod? = null
        repeat(CctTracker.NO_NEUTRAL_FRAMES) {
            val g = t.beginFrame()
            switched = t.neutralMissing(g) ?: switched
        }
        assertEquals(CctMethod.DAYLIGHT_PRESET, switched)
        assertEquals(CctMethod.DAYLIGHT_PRESET, t.method.value)

        // 退后台再回来：直接用日光预设，不再先试自动白平衡
        t.cameraLeft()
        assertEquals(CctMethod.DAYLIGHT_PRESET, t.cameraOpened("0", hasCalibration = true, daylightSupported = true))
        // 别的相机不受影响
        t.cameraLeft()
        assertEquals(CctMethod.AWB_NEUTRAL, t.cameraOpened("1", hasCalibration = true, daylightSupported = true))
    }

    @Test
    fun `missing results from before a reopen do not switch the method`() {
        val t = CctTracker(noNeutralFrames = 3)
        t.cameraOpened("0", hasCalibration = true, daylightSupported = true)
        val g = t.beginFrame()
        assertNull(t.neutralMissing(g))
        assertNull(t.neutralMissing(g))
        // 相机这时关掉又打开了，第三帧还是旧代的
        t.cameraLeft()
        t.cameraOpened("0", hasCalibration = true, daylightSupported = true)
        assertNull(t.neutralMissing(g))
        assertEquals(CctMethod.AWB_NEUTRAL, t.method.value)
        assertNotEquals(g, t.generation)
    }

    @Test
    fun `results seen reset the missing count`() {
        val t = CctTracker(noNeutralFrames = 3)
        t.cameraOpened("0", hasCalibration = true, daylightSupported = false)
        val g = t.beginFrame()
        t.neutralMissing(g)
        t.neutralMissing(g)
        t.neutralSeen()
        assertNull(t.neutralMissing(g))
        assertNull(t.neutralMissing(g))
        assertNotNull(t.neutralMissing(g))
        assertEquals("不支持日光预设时退到不支持", CctMethod.UNSUPPORTED, t.method.value)
    }

    @Test
    fun `publishes the median at most every interval`() {
        val t = CctTracker(window = 5, minFrames = 3, publishIntervalNanos = 100)
        t.cameraOpened("0", hasCalibration = false, daylightSupported = true)
        t.beginFrame()
        assertNull(t.add(2000.0, 0.0, 0))
        assertNull(t.add(4000.0, 0.0, 10))
        // 三帧：mired 500、250、200 → 中位数 250 → 4000 K
        assertEquals(4000.0, t.add(5000.0, 0.0, 20)!!.first, 1e-9)
        assertNull(t.add(5000.0, 0.0, 60))
        assertNotNull(t.add(5000.0, 0.0, 120))
    }

    @Test
    fun `the window covers one second whatever the frame rate`() {
        for (fps in listOf(30, 60)) {
            val t = CctTracker()
            t.beginFrame()
            for (i in 0 until fps * 2L) t.add(4000.0, 0.0, i * 1_000_000_000L / fps)
            assertEquals(fps.toDouble(), t.windowSize.toDouble(), 1.0)
        }
        // 很暗、帧很少时仍留够中位数要的几帧
        val slow = CctTracker()
        slow.beginFrame()
        for (i in 0 until 20L) slow.add(4000.0, 0.0, i * 500_000_000L)
        assertEquals(CctTracker.MIN_FRAMES, slow.windowSize)
    }
}
