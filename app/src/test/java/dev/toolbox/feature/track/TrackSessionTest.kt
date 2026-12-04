package dev.toolbox.feature.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 记录状态：抖动过滤、撤销、用时、闭合判断。 */
class TrackSessionTest {

    /** 北纬 40° 附近，东、北方向的米数换成经纬度（每度 85 394 m / 111 035 m，测试里的门槛都留了余量）。 */
    private fun at(east: Double, north: Double, accuracy: Float? = 4f, seconds: Int) =
        TrackPoint(GeoPoint(40.0 + north / 111_035.0, 116.0 + east / 85_394.0), accuracy, seconds * 1000L)

    private fun recording() = TrackSession().start(now = 0)

    @Test
    fun ignoresFixesWhenNotRecording() {
        val idle = TrackSession().onFix(at(0.0, 0.0, seconds = 1))
        assertEquals(0, idle.points.size)
        val stopped = recording().onFix(at(0.0, 0.0, seconds = 1)).stop(now = 2_000).onFix(at(20.0, 0.0, seconds = 3))
        assertEquals(1, stopped.points.size)
    }

    @Test
    fun rejectsPoorAccuracy() {
        var s = recording().onFix(at(0.0, 0.0, accuracy = 35f, seconds = 1))
        assertEquals(FixDecision.POOR_ACCURACY, s.lastDecision)
        assertEquals(0, s.points.size)
        // 没有精度信息的结果照样记
        s = s.onFix(at(0.0, 0.0, accuracy = null, seconds = 2))
        assertEquals(FixDecision.ACCEPTED, s.lastDecision)
        assertEquals(1, s.points.size)
    }

    @Test
    fun minimumSpacingFollowsAccuracy() {
        var s = recording().onFix(at(0.0, 0.0, seconds = 1))
        s = s.onFix(at(2.0, 0.0, accuracy = 4f, seconds = 2))
        assertEquals(FixDecision.TOO_CLOSE, s.lastDecision)
        s = s.onFix(at(6.0, 0.0, accuracy = 8f, seconds = 3))
        assertEquals("精度 8 m 时要隔 8 m", FixDecision.TOO_CLOSE, s.lastDecision)
        s = s.onFix(at(6.0, 0.0, accuracy = 4f, seconds = 4))
        assertEquals(FixDecision.ACCEPTED, s.lastDecision)
        assertEquals(2, s.points.size)
        assertEquals(6.0, s.distanceMeters, 0.05)
    }

    @Test
    fun rejectsStaleFixes() {
        var s = recording().onFix(at(0.0, 0.0, seconds = 5))
        s = s.onFix(at(20.0, 0.0, seconds = 5))
        assertEquals(FixDecision.STALE, s.lastDecision)
        assertEquals(1, s.points.size)
    }

    @Test
    fun dropsASingleJumpAndKeepsWalking() {
        var s = recording()
            .onFix(at(0.0, 0.0, seconds = 1))
            .onFix(at(5.0, 0.0, seconds = 3))
        // 1 秒后跳到 400 m 外：400 m/s，不记
        s = s.onFix(at(405.0, 0.0, seconds = 4))
        assertEquals(FixDecision.JUMP, s.lastDecision)
        assertEquals(2, s.points.size)
        // 下一次回到正常位置，接着记
        s = s.onFix(at(10.0, 0.0, seconds = 5))
        assertEquals(FixDecision.ACCEPTED, s.lastDecision)
        assertEquals(3, s.points.size)
        assertEquals(10.0, s.distanceMeters, 0.05)
    }

    @Test
    fun acceptsAConsistentNewPositionAfterRepeatedJumps() {
        var s = recording().onFix(at(0.0, 0.0, seconds = 1))
        s = s.onFix(at(800.0, 0.0, seconds = 2))
        s = s.onFix(at(805.0, 0.0, seconds = 3))
        assertEquals(FixDecision.JUMP, s.lastDecision)
        // 第三次仍在那附近：确实在那里。孤立的第一个点是坏点，换成新位置，跳过去的 800 m 不算距离
        s = s.onFix(at(810.0, 0.0, seconds = 4))
        assertEquals(FixDecision.ACCEPTED, s.lastDecision)
        assertEquals(1, s.points.size)
        assertEquals(at(810.0, 0.0, seconds = 4), s.points.single())
        assertEquals(0.0, s.distanceMeters, 0.0)
        // 接着正常走
        s = s.onFix(at(820.0, 0.0, seconds = 8))
        assertEquals(FixDecision.ACCEPTED, s.lastDecision)
        assertEquals(10.0, s.distanceMeters, 0.05)
    }

    /** 开始时第一个点偏了 300 m，之后一直在真实位置走一圈：距离和面积都不带上那 300 m。 */
    @Test
    fun aBadFirstPointDoesNotCountTowardsDistanceOrArea() {
        var s = recording().onFix(at(-300.0, 0.0, seconds = 1))
        s = s.onFix(at(0.0, 0.0, seconds = 2))
        s = s.onFix(at(0.0, 1.0, seconds = 3))
        assertEquals(FixDecision.JUMP, s.lastDecision)
        s = s.onFix(at(1.0, 0.0, seconds = 4))
        assertEquals(FixDecision.ACCEPTED, s.lastDecision)
        listOf(50.0 to 0.0, 50.0 to 50.0, 0.0 to 50.0, 1.0 to 2.0).forEachIndexed { i, (e, n) ->
            s = s.onFix(at(e, n, seconds = 40 * (i + 1)))
            assertEquals(FixDecision.ACCEPTED, s.lastDecision)
        }
        assertEquals(5, s.points.size)
        val walked = 49.0 + 50.0 + 50.0 + Math.hypot(1.0, 48.0)
        assertEquals(walked, s.distanceMeters, 0.5)
        val shape = TrackShape.of(s.points, s.closedManually)
        assertTrue(shape.autoClosed)
        val expected = TrackMath.shoelaceArea(
            listOf(LocalPoint(0.0, 0.0), LocalPoint(49.0, 0.0), LocalPoint(49.0, 50.0), LocalPoint(-1.0, 50.0), LocalPoint(0.0, 2.0)),
        )
        assertEquals(expected, shape.areaSquareMeters!!, expected * 0.005)
    }

    /** 已经走了一段，然后真的快速移动（坐车）到了远处：一致的新位置接在后面，这段距离照常算。 */
    @Test
    fun fastTravelOnAnEstablishedTrackIsAcceptedAndCounted() {
        var s = recording()
            .onFix(at(0.0, 0.0, seconds = 1))
            .onFix(at(10.0, 0.0, seconds = 5))
            .onFix(at(20.0, 0.0, seconds = 9))
        assertEquals(20.0, s.distanceMeters, 0.05)
        s = s.onFix(at(520.0, 0.0, seconds = 10))
        s = s.onFix(at(525.0, 0.0, seconds = 11))
        assertEquals(FixDecision.JUMP, s.lastDecision)
        assertEquals(3, s.points.size)
        s = s.onFix(at(530.0, 0.0, seconds = 12))
        assertEquals(FixDecision.ACCEPTED, s.lastDecision)
        assertEquals(4, s.points.size)
        assertEquals(at(20.0, 0.0, seconds = 9), s.points[2])
        assertEquals(530.0, s.distanceMeters, 0.5)
    }

    /** 中途收下了一个尖刺（隔得久，速度上没被拦住），之后的点回到原来那条线附近：尖刺换掉，距离按换后的算。 */
    @Test
    fun aSpikeIsReplacedWhenTheTrackComesBack() {
        var s = recording()
            .onFix(at(0.0, 0.0, seconds = 1))
            .onFix(at(10.0, 0.0, seconds = 10))
            .onFix(at(300.0, 0.0, seconds = 20))
        assertEquals(3, s.points.size)
        s = s.onFix(at(20.0, 0.0, seconds = 21))
        s = s.onFix(at(22.0, 0.0, seconds = 22))
        assertEquals(FixDecision.JUMP, s.lastDecision)
        s = s.onFix(at(24.0, 0.0, seconds = 23))
        assertEquals(FixDecision.ACCEPTED, s.lastDecision)
        assertEquals(3, s.points.size)
        assertEquals(at(24.0, 0.0, seconds = 23), s.points.last())
        assertEquals(24.0, s.distanceMeters, 0.05)
    }

    @Test
    fun scatteredJumpsAreNeverAccepted() {
        var s = recording().onFix(at(0.0, 0.0, seconds = 1))
        // 每次都跳到不同方向的远处，彼此也不一致
        s = s.onFix(at(800.0, 0.0, seconds = 2))
        s = s.onFix(at(-800.0, 0.0, seconds = 3))
        s = s.onFix(at(0.0, 900.0, seconds = 4))
        s = s.onFix(at(0.0, -900.0, seconds = 5))
        assertEquals(FixDecision.JUMP, s.lastDecision)
        assertEquals(1, s.points.size)
    }

    @Test
    fun undoRemovesTheLastPointAndItsDistance() {
        var s = recording()
            .onFix(at(0.0, 0.0, seconds = 1))
            .onFix(at(30.0, 0.0, seconds = 10))
            .onFix(at(30.0, 40.0, seconds = 20))
        assertEquals(70.0, s.distanceMeters, 0.1)
        s = s.toggleClosed()
        assertTrue(s.closedManually)
        s = s.undo()
        assertEquals(2, s.points.size)
        assertEquals(30.0, s.distanceMeters, 0.05)
        assertFalse("不到 3 个点不再算闭合", s.closedManually)
        s = s.undo().undo().undo()
        assertEquals(0, s.points.size)
        assertEquals(0.0, s.distanceMeters, 0.0)
    }

    @Test
    fun elapsedTimeExcludesPauses() {
        var s = TrackSession().start(now = 0)
        assertEquals(4_000, s.elapsedMillis(now = 4_000))
        s = s.stop(now = 10_000, auto = true)
        assertTrue(s.autoStopped)
        assertEquals(RecordState.STOPPED, s.state)
        assertEquals(10_000, s.elapsedMillis(now = 50_000))
        s = s.start(now = 60_000)
        assertFalse(s.autoStopped)
        assertEquals(15_000, s.elapsedMillis(now = 65_000))
        // 重复开始、停止不改变什么
        assertEquals(s, s.start(now = 70_000))
        assertEquals(TrackSession(), TrackSession().stop(now = 1))
    }

    /** 50 m × 50 m 走一圈回到起点附近：自动闭合，面积约 2500 m²。 */
    @Test
    fun walkingBackToTheStartClosesTheLoop() {
        val corners = listOf(0.0 to 0.0, 50.0 to 0.0, 50.0 to 50.0, 0.0 to 50.0, 2.0 to 3.0)
        val points = corners.mapIndexed { i, (e, n) -> at(e, n, seconds = 30 * (i + 1)) }
        val shape = TrackShape.of(points, closedManually = false)
        assertTrue(shape.closed)
        assertTrue(shape.autoClosed)
        // 最后一点不在起点上，多边形比正方形少一个小三角（约 50 m²），面积按实际走的形状算
        val expected = TrackMath.shoelaceArea(
            listOf(LocalPoint(0.0, 0.0), LocalPoint(50.0, 0.0), LocalPoint(50.0, 50.0), LocalPoint(0.0, 50.0), LocalPoint(2.0, 3.0)),
        )
        assertEquals(expected, shape.areaSquareMeters!!, expected * 0.002)
        assertEquals(3.6, shape.gapToStartMeters!!, 0.05)
    }

    @Test
    fun openTrackHasNoAreaUntilClosedByHand() {
        val points = listOf(0.0 to 0.0, 50.0 to 0.0, 50.0 to 50.0).mapIndexed { i, (e, n) -> at(e, n, seconds = 30 * (i + 1)) }
        val open = TrackShape.of(points, closedManually = false)
        assertFalse(open.closed)
        assertNull(open.areaSquareMeters)
        assertEquals(70.7, open.gapToStartMeters!!, 0.2)
        val closed = TrackShape.of(points, closedManually = true)
        assertTrue(closed.closed)
        assertFalse(closed.autoClosed)
        assertEquals(1250.0, closed.areaSquareMeters!!, 3.0)
    }

    @Test
    fun loiteringNearTheStartIsNotALoop() {
        // 在起点附近 10 m 内转悠：没有走出去过，不算闭合
        val points = listOf(0.0 to 0.0, 6.0 to 0.0, 6.0 to 6.0, 1.0 to 2.0).mapIndexed { i, (e, n) -> at(e, n, seconds = 10 * (i + 1)) }
        val shape = TrackShape.of(points, closedManually = false)
        assertFalse(shape.autoClosed)
        assertNull(shape.areaSquareMeters)
    }

    @Test
    fun uiStateReportsStaleFixesAndMissingValues() {
        val fix = at(0.0, 0.0, accuracy = 6f, seconds = 10)
        val fresh = TrackModel.uiState(TrackSession(), fix, locating = true, now = 12_000)
        assertTrue(fresh.hasFix)
        assertEquals(6f, fresh.fixAccuracyMeters!!, 0f)
        assertNull("还没有点时距离为空", fresh.distanceMeters)
        val stale = TrackModel.uiState(TrackSession(), fix, locating = true, now = 10_000 + TrackModel.FIX_STALE_MILLIS + 1)
        assertFalse(stale.hasFix)
        assertNull(stale.fixAccuracyMeters)

        val s = recording().onFix(fix)
        val state = TrackModel.uiState(s, fix, locating = true, now = 15_000)
        assertEquals(0.0, state.distanceMeters!!, 0.0)
        assertEquals(1, state.pointCount)
        assertEquals(15_000, state.elapsedMillis)
    }
}
