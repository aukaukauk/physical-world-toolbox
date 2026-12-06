package dev.toolbox.feature.pdr

import dev.toolbox.feature.altitude.BaroMath
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdrModelTest {

    private val second = 1_000_000_000L

    /** 平放、顶边朝方位角 [azimuth] 的旋转向量读数。 */
    private fun flat(azimuth: Double): FloatArray {
        val half = Math.toRadians(-azimuth) / 2
        return floatArrayOf(0f, 0f, sin(half).toFloat(), cos(half).toFloat())
    }

    /** 标准大气下比 [p0] 高 [meters] 米处的气压（二分查找）。 */
    private fun pressureAbove(p0: Double, meters: Double): Double {
        val target = BaroMath.altitude(p0)!! + meters
        var lo = p0 - 5.0
        var hi = p0
        repeat(80) {
            val mid = (lo + hi) / 2
            if (BaroMath.altitude(mid)!! > target) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    /** 每 16 ms 一条方向读数，从 [from] 到 [to]。 */
    private fun PdrEngine.headings(mode: HeadingMode, from: Long, to: Long, azimuth: Double) {
        var t = from
        while (t <= to) {
            onHeading(mode, t, flat(azimuth))
            t += 16_000_000L
        }
    }

    // ── 界面状态 ──

    @Test
    fun `idle state has no readings`() {
        val ui = PdrModel.uiState(PdrSession(), floors = 0, nowNanos = 0, strideCm = 70)
        assertNull(ui.distanceMeters)
        assertNull(ui.fromStartMeters)
        assertNull(ui.floors)
        assertFalse(ui.hasTrack)
    }

    @Test
    fun `distance is steps times stride and from-start is the straight line`() {
        var s = PdrSession(mode = HeadingMode.COMPASS).start(0)
        for (i in 1..8) s = s.onStep(i * second / 2, if (i <= 4) 0f else 90f, 0.7, 0)
        val ui = PdrModel.uiState(s, floors = 0, nowNanos = 5 * second, strideCm = 70)
        assertEquals(8, ui.steps)
        assertEquals(8 * 0.7, ui.distanceMeters!!, 1e-9)
        assertEquals(hypot(2.8, 2.8), ui.fromStartMeters!!, 1e-9)
        assertEquals(5_000L, ui.elapsedMillis)
        assertTrue(ui.hasTrack)
    }

    @Test
    fun `without a barometer the floor reading is null`() {
        val s = PdrSession().start(0)
        assertNull(PdrModel.uiState(s, floors = 2, nowNanos = 0, strideCm = 70, hasBarometer = false).floors)
        assertEquals(2, PdrModel.uiState(s, floors = 2, nowNanos = 0, strideCm = 70).floors)
    }

    @Test
    fun `the other mode is locked once recording has started`() {
        val idle = PdrModel.uiState(PdrSession(), null, 0, 70)
        assertTrue(idle.disabledModes.isEmpty())
        val started = PdrModel.uiState(PdrSession().start(0), null, 0, 70)
        assertEquals(setOf(HeadingMode.COMPASS), started.disabledModes)
        val noGyro = PdrModel.uiState(PdrSession(mode = HeadingMode.COMPASS), null, 0, 70, hasGyro = false)
        assertEquals(setOf(HeadingMode.GYRO), noGyro.disabledModes)
    }

    @Test
    fun `clearing is available once started, even before the first step`() {
        assertFalse(PdrModel.uiState(PdrSession(), null, 0, 70).canClear)
        // 开始了还没迈步就停下：参照已经锁住，要换参照只能先清空，所以清空得能点
        val stopped = PdrModel.uiState(PdrSession().start(0).stop(second), null, second, 70)
        assertEquals(PdrState.STOPPED, stopped.recordState)
        assertFalse(stopped.hasTrack)
        assertEquals(setOf(HeadingMode.COMPASS), stopped.disabledModes)
        assertTrue(stopped.canClear)
        assertTrue(PdrModel.uiState(PdrSession().start(0), null, 0, 70).canClear)
    }

    @Test
    fun `primary button needs permission and hardware unless recording`() {
        val idle = PdrModel.uiState(PdrSession(), null, 0, 70)
        assertTrue(idle.canToggle(permissionReady = true))
        assertFalse(idle.canToggle(permissionReady = false))
        assertFalse(idle.copy(hasDetector = false).canToggle(permissionReady = true))
        assertFalse(idle.copy(failure = true).canToggle(permissionReady = true))
        val recording = PdrModel.uiState(PdrSession().start(0), null, 0, 70)
        assertTrue(recording.canToggle(permissionReady = false))
        assertFalse(recording.copy(recordState = PdrState.STOPPED, limitReached = true).canToggle(true))
    }

    @Test
    fun `unavailable without detector or without any heading source`() {
        assertTrue(PdrUiState().available)
        assertFalse(PdrUiState(hasDetector = false).available)
        assertFalse(PdrUiState(hasGyro = false, hasCompass = false).available)
        assertTrue(PdrUiState(hasGyro = false).available)
    }

    // ── 引擎接线 ──

    @Test
    fun `a late step uses the heading at its own timestamp`() {
        val e = PdrEngine(hasBarometer = false, initialMode = HeadingMode.COMPASS)
        e.start(0)
        e.headings(HeadingMode.COMPASS, 0, 2 * second, 0.0)
        e.headings(HeadingMode.COMPASS, 2 * second + 16_000_000L, 4 * second, 90.0)
        // 1.5 秒落地的一步到 4 秒才送到：照样往北
        assertTrue(e.onStep(3 * second / 2))
        assertEquals(0.0, e.session.points.last().east, 1e-6)
        assertEquals(0.7, e.session.points.last().north, 1e-6)
        // 3.8 秒的一步取 2.8–3.8 秒的平均：往东
        assertTrue(e.onStep(38 * second / 10))
        assertEquals(0.7, e.session.points.last().east, 1e-6)
        assertEquals(0.7, e.session.points.last().north, 1e-6)
    }

    @Test
    fun `headings from the other source are ignored and switching clears history`() {
        val e = PdrEngine(hasBarometer = false, initialMode = HeadingMode.GYRO)
        e.headings(HeadingMode.GYRO, 0, second, 90.0)
        e.setMode(HeadingMode.COMPASS)
        e.start(2 * second)
        // 换参照前存下的方向都丢了，换完还在路上的陀螺读数也不收：这一步没有方向，只计数
        e.headings(HeadingMode.GYRO, 2 * second, 3 * second, 0.0)
        assertTrue(e.onStep(3 * second))
        assertEquals(1, e.session.steps)
        assertEquals(1, e.session.points.size)
    }

    @Test
    fun `stride changes apply to the next step and stay in range`() {
        val e = PdrEngine(hasBarometer = false, initialMode = HeadingMode.COMPASS)
        e.strideCm = 500
        assertEquals(120, e.strideCm)
        e.strideCm = 80
        e.start(0)
        e.headings(HeadingMode.COMPASS, 0, second, 0.0)
        e.onStep(second)
        assertEquals(0.8, e.session.distanceMeters, 1e-9)
    }

    @Test
    fun `climbing three and a half metres puts the next point one floor up`() {
        val e = PdrEngine(hasBarometer = true, initialMode = HeadingMode.COMPASS)
        val p0 = 1000.0
        val p1 = pressureAbove(p0, 3.5)
        var t = 0L
        repeat(20) {
            e.onPressure(t, p0.toFloat())
            t += 100_000_000L
        }
        assertNull(e.floors)
        e.start(t)
        assertEquals(0, e.floors)
        var changed = false
        repeat(100) {
            changed = e.onPressure(t, p1.toFloat()) || changed
            t += 100_000_000L
        }
        assertTrue(changed)
        assertEquals(1, e.floors)
        e.headings(HeadingMode.COMPASS, t - second, t, 0.0)
        e.onStep(t)
        assertEquals(1, e.session.points.last().floor)
    }

    @Test
    fun `clearing resets floors and the session`() {
        val e = PdrEngine(hasBarometer = true, initialMode = HeadingMode.COMPASS)
        e.start(0)
        e.headings(HeadingMode.COMPASS, 0, second, 0.0)
        e.onStep(second)
        e.clear()
        assertEquals(PdrState.IDLE, e.session.state)
        assertNull(e.floors)
        assertEquals(0, e.session.steps)
    }

    @Test
    fun `panel shows the prompt only when there is no permission and no track`() {
        val idle = PdrUiState()
        assertEquals(PdrPanelKind.PROMPT, idle.panelKind(permissionReady = false))
        assertEquals(PdrPanelKind.TRACK, idle.panelKind(permissionReady = true))
        // 权限收回以后，已经走过的轨迹照样显示
        val walked = PdrUiState(recordState = PdrState.STOPPED, steps = 12)
        assertEquals(PdrPanelKind.TRACK, walked.panelKind(permissionReady = false))
    }

    @Test
    fun `failure replaces the panel only when not recording`() {
        val stopped = PdrUiState(failure = true, recordState = PdrState.STOPPED, steps = 3)
        assertEquals(PdrPanelKind.FAILURE, stopped.panelKind(permissionReady = true))
        assertEquals(PdrPanelKind.FAILURE, PdrUiState(failure = true).panelKind(permissionReady = true))
        val recording = PdrUiState(failure = true, recordState = PdrState.RECORDING, steps = 3)
        assertEquals(PdrPanelKind.TRACK, recording.panelKind(permissionReady = true))
        // 没权限又没轨迹时先要权限
        assertEquals(PdrPanelKind.PROMPT, PdrUiState(failure = true).panelKind(permissionReady = false))
    }

    @Test
    fun `status label follows the record state`() {
        assertEquals(PdrStatus.IDLE, PdrUiState().status)
        assertEquals(PdrStatus.WAITING, PdrUiState(recordState = PdrState.RECORDING, steps = 0).status)
        assertEquals(PdrStatus.RECORDING, PdrUiState(recordState = PdrState.RECORDING, steps = 4).status)
        assertEquals(PdrStatus.STOPPED, PdrUiState(recordState = PdrState.STOPPED, steps = 4).status)
        assertEquals(PdrStatus.AUTO_STOPPED, PdrUiState(recordState = PdrState.STOPPED, steps = 4, autoStopped = true).status)
        assertEquals(PdrStatus.LIMIT, PdrUiState(recordState = PdrState.STOPPED, steps = 5000, limitReached = true).status)
        // 到上限优先于退后台自动停
        val both = PdrUiState(recordState = PdrState.STOPPED, steps = 5000, limitReached = true, autoStopped = true)
        assertEquals(PdrStatus.LIMIT, both.status)
    }
}
