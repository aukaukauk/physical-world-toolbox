package dev.toolbox.feature.armeasure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArGuidesTest {

    private val hit = CrosshairHit(Vec3(0f, -1f, -1f), HitSurface.HORIZONTAL, 1.4f)

    private fun snapshot(
        tracking: ArTracking = ArTracking.TRACKING,
        failure: ArFailure = ArFailure.NONE,
        planes: Boolean = true,
        points: Int = 0,
        hit: CrosshairHit? = this.hit,
    ) = ArFrameSnapshot(
        timestampNanos = 1L,
        tracking = tracking,
        failure = failure,
        planesDetected = planes,
        viewProj = FloatArray(16),
        width = 1000,
        height = 1000,
        points = List(points) { Vec3(it.toFloat(), 0f, 0f) },
        hit = hit,
    )

    @Test
    fun `no frame yet is starting`() {
        assertEquals(ArGuide.STARTING, ArGuides.select(null))
        assertFalse(ArGuides.canAddPoint(null))
    }

    @Test
    fun `tracking failures map to their own hints`() {
        assertEquals(ArGuide.LOW_LIGHT, ArGuides.select(snapshot(ArTracking.PAUSED, ArFailure.INSUFFICIENT_LIGHT)))
        assertEquals(ArGuide.TOO_FAST, ArGuides.select(snapshot(ArTracking.PAUSED, ArFailure.EXCESSIVE_MOTION)))
        assertEquals(ArGuide.FEW_FEATURES, ArGuides.select(snapshot(ArTracking.PAUSED, ArFailure.INSUFFICIENT_FEATURES)))
        assertEquals(ArGuide.CAMERA_UNAVAILABLE, ArGuides.select(snapshot(ArTracking.PAUSED, ArFailure.CAMERA_UNAVAILABLE)))
        assertEquals(ArGuide.LOST, ArGuides.select(snapshot(ArTracking.PAUSED, ArFailure.BAD_STATE)))
        assertEquals(ArGuide.LOST, ArGuides.select(snapshot(ArTracking.STOPPED)))
    }

    @Test
    fun `paused without a reason at start asks to move the phone`() {
        assertEquals(ArGuide.SEARCHING_PLANES, ArGuides.select(snapshot(ArTracking.PAUSED, planes = false, hit = null)))
        // 已经量过东西以后再暂停，就是跟丢了
        assertEquals(ArGuide.LOST, ArGuides.select(snapshot(ArTracking.PAUSED, planes = false, points = 2, hit = null)))
        assertEquals(ArGuide.LOST, ArGuides.select(snapshot(ArTracking.PAUSED, planes = true, hit = null)))
    }

    @Test
    fun `tracking hints follow planes, hit and point count`() {
        assertEquals(ArGuide.SEARCHING_PLANES, ArGuides.select(snapshot(planes = false, hit = null)))
        assertEquals(ArGuide.NO_HIT, ArGuides.select(snapshot(planes = true, hit = null)))
        assertEquals(ArGuide.AIM_FIRST, ArGuides.select(snapshot()))
        assertEquals(ArGuide.AIM_NEXT, ArGuides.select(snapshot(points = 1)))
        // 只有深度点、还没识别出平面，也能放点
        assertEquals(ArGuide.AIM_FIRST, ArGuides.select(snapshot(planes = false, hit = hit.copy(surface = HitSurface.DEPTH))))
        assertEquals(ArGuide.MAX_POINTS, ArGuides.select(snapshot(points = ArGuides.MAX_POINTS)))
    }

    @Test
    fun `adding a point needs tracking, a hit and room`() {
        assertTrue(ArGuides.canAddPoint(snapshot()))
        assertFalse(ArGuides.canAddPoint(snapshot(hit = null)))
        assertFalse(ArGuides.canAddPoint(snapshot(ArTracking.PAUSED, ArFailure.EXCESSIVE_MOTION)))
        assertFalse(ArGuides.canAddPoint(snapshot(points = ArGuides.MAX_POINTS)))
        assertTrue(ArGuides.canAddPoint(snapshot(points = ArGuides.MAX_POINTS - 1)))
    }

    @Test
    fun `ui state only measures while the session runs`() {
        val snap = snapshot(points = 2)
        val running = ArMeasureUiState.from(ArAvailability.Ready, ArSessionStatus.Running, MeasureMode.DISTANCE, snap, streaming = true)
        assertEquals(ArGuide.AIM_NEXT, running.guide)
        assertTrue(running.canAdd)
        assertTrue(running.tracking)
        assertEquals(HitSurface.HORIZONTAL, running.surface)
        assertEquals(MeasureText("1.00", MeasureUnit.M), running.summary)

        val paused = ArMeasureUiState.from(ArAvailability.Ready, ArSessionStatus.Idle, MeasureMode.DISTANCE, snap, streaming = true)
        assertEquals(ArGuide.STARTING, paused.guide)
        assertFalse(paused.canAdd)
        assertNull(paused.surface)
        // 已经放下的点和量出的数保留
        assertEquals(2, paused.pointCount)
        assertEquals(MeasureText("1.00", MeasureUnit.M), paused.headline)
        // 会话停着时撤销、清空不能点（命令会攒到恢复后一起执行）
        assertTrue(running.canEditPoints)
        assertFalse(paused.canEditPoints)
    }

    @Test
    fun `points cannot be edited until the resumed session shows a new frame`() {
        // 刚恢复：状态已经是 Running，但还没有新画面，手里只有暂停前的旧快照
        val stale = snapshot(points = 2)
        val s = ArMeasureUiState.from(ArAvailability.Ready, ArSessionStatus.Running, MeasureMode.DISTANCE, stale, streaming = false)
        assertFalse(s.canEditPoints)
        assertFalse("旧快照里的准星不能拿来加点", s.canAdd)
        assertEquals(ArGuide.STARTING, s.guide)
        assertEquals(2, s.pointCount)
        assertEquals(MeasureText("1.00", MeasureUnit.M), s.headline)

        val starting = ArMeasureUiState.from(ArAvailability.Ready, ArSessionStatus.Starting, MeasureMode.DISTANCE, stale, streaming = false)
        assertFalse(starting.canEditPoints)
        assertFalse(starting.canAdd)
    }

    @Test
    fun `ui state ignores the crosshair while tracking is paused`() {
        val snap = snapshot(ArTracking.PAUSED, ArFailure.EXCESSIVE_MOTION, points = 1)
        val s = ArMeasureUiState.from(ArAvailability.Ready, ArSessionStatus.Running, MeasureMode.DISTANCE, snap, streaming = true)
        assertEquals(ArGuide.TOO_FAST, s.guide)
        assertNull(s.headline)
        assertNull(s.surface)
        assertFalse(s.canAdd)
    }
}
