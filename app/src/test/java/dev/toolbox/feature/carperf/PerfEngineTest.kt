package dev.toolbox.feature.carperf

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerfEngineTest {

    private val engine = PerfEngine()
    private val sim = DriveSim(engine)

    private fun snapshot() = engine.snapshot(sim.nowNanos)

    /** 停着攒够支架姿态，然后布置加速模式。 */
    private fun armAccelAtRest(vibration: (Double) -> DoubleArray? = { null }) {
        engine.activate(sim.baseNanos)
        sim.run(4.0, vibration = vibration)
        engine.arm(sim.nowNanos)
    }

    @Test
    fun `a full 0 to 100 run is timed within a tenth of a second`() {
        armAccelAtRest()
        assertEquals(PerfPhase.ACCEL_READY, engine.phase)
        // 0.37 s 后以 5 m/s² 起步：0–60 真值 3.333 s，0–100 真值 5.556 s
        sim.run(0.37)
        sim.run(7.0, forward = { 5.0 })
        assertEquals(PerfPhase.RESULT, engine.phase)
        val r = snapshot().accel!!
        assertEquals(PerfMath.SPEED_60 / 5.0, r.t60!!, 0.1)
        assertEquals(PerfMath.SPEED_100 / 5.0, r.t100!!, 0.1)
        assertEquals(5.0 / PerfMath.STANDARD_G, r.peakG!!, 0.02)
        assertEquals(FixQuality.GOOD, r.quality)
        assertTrue("起步后知道了车头方向", snapshot().headingKnown)
        // 定位没有延迟：倒推的零速时刻就是起步时刻
        assertEquals(0.0, engine.takeLagProbe()!!, 0.1)
        assertNull("每次结果只给一次", engine.takeLagProbe())
    }

    @Test
    fun `timing shows elapsed seconds and the 60 split before 100`() {
        armAccelAtRest()
        sim.run(4.5, forward = { 5.0 })
        val s = snapshot()
        assertEquals(PerfPhase.ACCEL_TIMING, s.phase)
        assertEquals(4.5, s.elapsedSeconds!!, 0.1)
        val partial = s.accel!!
        assertEquals(PerfMath.SPEED_60 / 5.0, partial.t60!!, 0.1)
        assertNull(partial.t100)
    }

    @Test
    fun `idle vibration does not start the timer`() {
        // 30 Hz、0.3 m/s²，方向在竖直和前向之间
        val vibration = { t: Double ->
            val v = 0.3 * cos(2 * PI * 30 * t + PI / 4)
            doubleArrayOf(v / sqrt(2.0), 0.0, v / sqrt(2.0))
        }
        armAccelAtRest(vibration)
        assertEquals(PerfPhase.ACCEL_READY, engine.phase)
        sim.run(10.0, vibration = vibration)
        assertEquals(PerfPhase.ACCEL_READY, engine.phase)
    }

    @Test
    fun `a gentle start is reported as too gentle`() {
        armAccelAtRest()
        sim.run(6.0, forward = { 0.5 })
        assertEquals(PerfPhase.VOID, engine.phase)
        assertEquals(VoidReason.TOO_GENTLE, snapshot().voidReason)
    }

    @Test
    fun `a trigger without moving goes back to ready`() {
        armAccelAtRest()
        sim.reportedSpeed = 0.0
        sim.run(0.6, forward = { 2.0 })
        assertEquals(PerfPhase.ACCEL_TIMING, engine.phase)
        sim.run(3.0)
        assertEquals(PerfPhase.ACCEL_READY, engine.phase)
    }

    @Test
    fun `losing fixes for three seconds voids the run`() {
        armAccelAtRest()
        sim.run(1.5, forward = { 4.0 })
        assertEquals(PerfPhase.ACCEL_TIMING, engine.phase)
        sim.fixesOn = false
        sim.run(3.0, forward = { 4.0 })
        assertEquals(PerfPhase.VOID, engine.phase)
        assertEquals(VoidReason.FIX_LOST, snapshot().voidReason)
    }

    @Test
    fun `lifting before 60 voids, after 60 keeps the split`() {
        armAccelAtRest()
        sim.run(3.0, forward = { 4.0 })
        sim.run(3.0, forward = { -3.0 })
        assertEquals(VoidReason.LIFTED_EARLY, snapshot().voidReason)

        val other = PerfEngine()
        val s = DriveSim(other)
        other.activate(s.baseNanos)
        s.run(4.0)
        other.arm(s.nowNanos)
        s.run(5.0, forward = { 4.0 })
        s.run(3.0, forward = { -3.0 })
        assertEquals(PerfPhase.RESULT, other.phase)
        val r = other.snapshot(s.nowNanos).accel!!
        assertEquals(PerfMath.SPEED_60 / 4.0, r.t60!!, 0.1)
        assertNull(r.t100)
    }

    @Test
    fun `a minute without reaching 60 is a timeout`() {
        armAccelAtRest()
        sim.run(1.5, forward = { 3.0 })
        assertEquals(PerfPhase.ACCEL_TIMING, engine.phase)
        // 之后很缓地加速：一分钟只到 13.5 m/s
        sim.run(60.0, forward = { 0.15 })
        assertEquals(PerfPhase.VOID, engine.phase)
        assertEquals(VoidReason.TIMEOUT, snapshot().voidReason)
    }

    @Test
    fun `a timeout after 60 keeps the split and the launch peak`() {
        armAccelAtRest()
        sim.run(3.9, forward = { 5.0 })
        // 到 70 km/h 后匀速：一分钟超时时出结果。整段比样本缓冲长，起步的峰值也要还在
        sim.run(60.0)
        assertEquals(PerfPhase.RESULT, engine.phase)
        val r = snapshot().accel!!
        assertEquals(PerfMath.SPEED_60 / 5.0, r.t60!!, 0.1)
        assertNull(r.t100)
        assertEquals(5.0 / PerfMath.STANDARD_G, r.peakG!!, 0.02)
    }

    @Test
    fun `stopping while timing goes back to idle and keeps the last result`() {
        armAccelAtRest()
        sim.run(7.0, forward = { 5.0 })
        assertEquals(PerfPhase.RESULT, engine.phase)
        val last = snapshot().accel
        assertNotNull(last)
        // 减速停下，再来一次，计时中点停止
        sim.run(6.9, forward = { -5.0 })
        sim.speed = 0.0
        sim.run(3.0)
        engine.arm(sim.nowNanos)
        sim.run(1.0)
        assertEquals(PerfPhase.ACCEL_READY, engine.phase)
        sim.run(1.5, forward = { 4.0 })
        assertEquals(PerfPhase.ACCEL_TIMING, engine.phase)
        engine.stop()
        val s = snapshot()
        assertEquals(PerfPhase.IDLE, s.phase)
        assertNull(s.voidReason)
        assertEquals(last, s.accel)
    }

    @Test
    fun `cornering without fixes waits for a fix, not for the mount`() {
        engine.activate(sim.baseNanos)
        engine.selectMode(PerfMode.CORNER)
        sim.fixesOn = false
        engine.arm(sim.nowNanos)
        assertEquals(PerfPhase.WAIT_FIX, engine.phase)
        // 停得再稳也攒不出姿态：姿态只在两次定位之间攒
        sim.run(5.0)
        assertEquals(PerfPhase.WAIT_FIX, engine.phase)
        sim.fixesOn = true
        sim.run(1.0)
        assertEquals(PerfPhase.WAIT_REFERENCE, engine.phase)
        sim.run(3.0)
        assertEquals(PerfPhase.CORNERING, engine.phase)
    }

    @Test
    fun `waiting states come in order`() {
        engine.activate(sim.baseNanos)
        engine.arm(sim.nowNanos)
        assertEquals(PerfPhase.WAIT_FIX, engine.phase)
        sim.run(0.5)
        assertEquals("有定位了，还没有姿态", PerfPhase.WAIT_REFERENCE, engine.phase)
        sim.run(3.0)
        assertEquals(PerfPhase.ACCEL_READY, engine.phase)
        // 定位断了回到等定位
        sim.fixesOn = false
        sim.run(2.0)
        assertEquals(PerfPhase.WAIT_FIX, engine.phase)
    }

    @Test
    fun `fixes from before activation are dropped`() {
        engine.activate(sim.baseNanos)
        // 换页时 replay 的旧定位：早于订阅，但还在新鲜期里，不丢掉就会直接当成现在的车速
        engine.onFix(sim.baseNanos - 500_000_000L, 20.0, 0.3, 0.0)
        assertNull(engine.snapshot(sim.baseNanos).speedMps)
        engine.selectMode(PerfMode.BRAKE)
        engine.arm(sim.baseNanos)
        assertEquals(PerfPhase.WAIT_FIX, engine.phase)
    }

    @Test
    fun `a brake from cruise gives distance, decel and a heading`() {
        engine.activate(sim.baseNanos)
        engine.selectMode(PerfMode.BRAKE)
        sim.speed = 25.0
        sim.run(1.0)
        engine.arm(sim.nowNanos)
        assertEquals(PerfPhase.BRAKE_READY, engine.phase)
        sim.run(4.3)
        assertEquals(PerfPhase.BRAKE_READY, engine.phase)
        assertEquals(25.0, snapshot().speedMps!!, 1e-6)
        // 25 m/s 以 8 m/s² 刹停用 3.125 s；停下以后车不再有加速度
        sim.run(3.2, forward = { -8.0 })
        sim.run(2.0)
        assertEquals(PerfPhase.RESULT, engine.phase)
        val b = snapshot().brake!!
        assertEquals(25.0 * 25.0 / 16.0, b.distance, 0.5)
        assertNull(b.distanceFrom100)
        assertEquals(8.0 / PerfMath.STANDARD_G, b.peakDecelG!!, 0.03)
        assertTrue(snapshot().headingKnown)
    }

    @Test
    fun `a hard stop from 50 that ends between two fixes is not counted twice as long`() {
        engine.activate(sim.baseNanos)
        engine.selectMode(PerfMode.BRAKE)
        val v0 = 50.0 / 3.6
        sim.speed = v0
        sim.run(1.0)
        engine.arm(sim.nowNanos)
        // 定位在每秒的 0.25 s：4.25 s 那次定位时踩下，之后两次定位是 4.39、0（1.46 s 停下）
        sim.run(3.25)
        assertEquals(PerfPhase.BRAKE_READY, engine.phase)
        sim.run(1.5, forward = { -9.5 })
        sim.run(2.0)
        assertEquals(PerfPhase.RESULT, engine.phase)
        val b = snapshot().brake!!
        assertEquals(v0 * v0 / 19.0, b.distance, 0.5)
        assertEquals(9.5 / PerfMath.STANDARD_G, b.meanDecelG, 0.05)
    }

    @Test
    fun `a stop from 30 within one fix interval still gives a result`() {
        engine.activate(sim.baseNanos)
        engine.selectMode(PerfMode.BRAKE)
        val v0 = 31.0 / 3.6
        sim.speed = v0
        sim.run(1.0)
        engine.arm(sim.nowNanos)
        // 4.25 s 的定位刚过就踩：0.9 s 停下，5.25 s 的定位已经是 0，只看得到一次下降
        sim.run(3.3)
        sim.run(1.0, forward = { -9.5 })
        sim.run(1.5)
        assertEquals(PerfPhase.RESULT, engine.phase)
        assertEquals(v0 * v0 / 19.0, snapshot().brake!!.distance, 1.0)
    }

    @Test
    fun `releasing the brake before stopping is not a result`() {
        engine.activate(sim.baseNanos)
        engine.selectMode(PerfMode.BRAKE)
        sim.speed = 25.0
        sim.run(1.0)
        engine.arm(sim.nowNanos)
        sim.run(3.0)
        sim.run(2.0, forward = { -6.0 })
        assertEquals(PerfPhase.BRAKING, engine.phase)
        sim.run(2.0, forward = { 3.0 })
        assertEquals(PerfPhase.VOID, engine.phase)
        assertEquals(VoidReason.NOT_STOPPED, snapshot().voidReason)
    }

    /** 25 m/s 匀速时布置刹车，再以 6 m/s² 刹 2 秒：进了刹车中。 */
    private fun brakingFromCruise() {
        engine.activate(sim.baseNanos)
        engine.selectMode(PerfMode.BRAKE)
        sim.speed = 25.0
        sim.run(1.0)
        engine.arm(sim.nowNanos)
        sim.run(3.0)
        sim.run(2.0, forward = { -6.0 })
        assertEquals(PerfPhase.BRAKING, engine.phase)
    }

    @Test
    fun `braking that never stops times out`() {
        brakingFromCruise()
        // 松到一个车速后一直匀速：30 秒还没停
        sim.run(31.0)
        assertEquals(PerfPhase.VOID, engine.phase)
        assertEquals(VoidReason.NOT_STOPPED, snapshot().voidReason)
    }

    @Test
    fun `losing fixes while braking voids the run`() {
        brakingFromCruise()
        sim.fixesOn = false
        sim.run(3.0, forward = { -2.0 })
        assertEquals(PerfPhase.VOID, engine.phase)
        assertEquals(VoidReason.FIX_LOST, snapshot().voidReason)
    }

    @Test
    fun `a brake from above 100 also gives the 100 to 0 distance`() {
        engine.activate(sim.baseNanos)
        engine.selectMode(PerfMode.BRAKE)
        sim.speed = 30.0
        sim.run(1.0)
        engine.arm(sim.nowNanos)
        sim.run(4.3)
        assertEquals(PerfPhase.BRAKE_READY, engine.phase)
        // 30 m/s 以 8 m/s² 刹停用 3.75 s
        sim.run(4.0, forward = { -8.0 })
        sim.run(2.0)
        assertEquals(PerfPhase.RESULT, engine.phase)
        val b = snapshot().brake!!
        assertEquals(30.0 * 30.0 / 16.0, b.distance, 0.5)
        assertEquals(PerfMath.SPEED_100 * PerfMath.SPEED_100 / 16.0, b.distanceFrom100!!, 0.5)
    }

    @Test
    fun `cornering records the peak and splits left and right once the heading is known`() {
        // 先起步一次，知道车头方向
        armAccelAtRest()
        sim.run(7.0, forward = { 5.0 })
        assertEquals(PerfPhase.RESULT, engine.phase)
        sim.run(2.0)
        engine.selectMode(PerfMode.CORNER)
        engine.arm(sim.nowNanos)
        assertEquals(PerfPhase.CORNERING, engine.phase)
        // 右弯 3 m/s²（向左为正，所以是 −3），转向时方向角在变
        sim.run(3.0, left = { -3.0 }, turnRate = -20.0)
        sim.run(1.0, turnRate = 0.0)
        // 左弯 2 m/s²
        sim.run(3.0, left = { 2.0 }, turnRate = 15.0)
        engine.stop()
        assertEquals(PerfPhase.RESULT, engine.phase)
        val c = snapshot().corner!!
        assertEquals(3.0 / PerfMath.STANDARD_G, c.peakG, 0.01)
        assertEquals(3.0 / PerfMath.STANDARD_G, c.rightG!!, 0.01)
        assertEquals(2.0 / PerfMath.STANDARD_G, c.leftG!!, 0.01)
    }

    @Test
    fun `cornering without a heading only gives the peak`() {
        engine.activate(sim.baseNanos)
        engine.selectMode(PerfMode.CORNER)
        // 直线匀速也能攒姿态；转弯时方向角在变，不会把横向加速度并进姿态里
        sim.speed = 15.0
        sim.run(1.0)
        engine.arm(sim.nowNanos)
        assertEquals("有定位了，还没有姿态", PerfPhase.WAIT_REFERENCE, engine.phase)
        sim.run(3.0)
        assertEquals(PerfPhase.CORNERING, engine.phase)
        sim.run(2.0, left = { 4.0 }, turnRate = 20.0)
        assertEquals(4.0 / PerfMath.STANDARD_G, snapshot().liveG!!, 0.02)
        val c = snapshot().corner!!
        assertEquals(4.0 / PerfMath.STANDARD_G, c.peakG, 0.02)
        assertNull(c.leftG)
        assertNull(c.rightG)
    }

    @Test
    fun `cornering keeps the last result until recording actually starts`() {
        engine.activate(sim.baseNanos)
        engine.selectMode(PerfMode.CORNER)
        sim.speed = 15.0
        sim.run(1.0)
        engine.arm(sim.nowNanos)
        sim.run(3.0)
        sim.run(2.0, left = { 4.0 }, turnRate = 20.0)
        engine.stop()
        val last = snapshot().corner!!
        assertEquals(4.0 / PerfMath.STANDARD_G, last.peakG, 0.02)

        // 离开页面再回来，姿态没了；再布置时没有定位，停在等定位
        engine.deactivate()
        engine.activate(sim.nowNanos)
        sim.fixesOn = false
        engine.arm(sim.nowNanos)
        sim.run(1.0)
        assertEquals(PerfPhase.WAIT_FIX, engine.phase)
        assertEquals("还没开始记录，格子里是上一次的结果", last, snapshot().corner)
        engine.stop()
        assertEquals(PerfPhase.IDLE, engine.phase)
        assertEquals("没开始记录就停下，上一次的结果不丢", last, snapshot().corner)

        // 开始记录的那一刻才从零记起
        sim.fixesOn = true
        engine.arm(sim.nowNanos)
        sim.run(4.0)
        assertEquals(PerfPhase.CORNERING, engine.phase)
        assertEquals(0.0, snapshot().corner!!.peakG, 0.02)
    }

    @Test
    fun `leaving the page while armed interrupts and forgets the mount`() {
        armAccelAtRest()
        engine.deactivate()
        val s = snapshot()
        assertEquals(PerfPhase.IDLE, s.phase)
        assertTrue(s.interrupted)
        assertFalse(s.headingKnown)
        // 回来以后要重新攒姿态
        engine.activate(sim.nowNanos)
        engine.arm(sim.nowNanos)
        sim.run(1.5)
        assertEquals(PerfPhase.WAIT_REFERENCE, engine.phase)
    }

    @Test
    fun `mode can only change while not armed and reset clears results`() {
        armAccelAtRest()
        engine.selectMode(PerfMode.BRAKE)
        assertEquals(PerfMode.ACCEL, engine.mode)
        engine.stop()
        assertEquals(PerfPhase.IDLE, engine.phase)
        engine.selectMode(PerfMode.BRAKE)
        assertEquals(PerfMode.BRAKE, engine.mode)

        engine.selectMode(PerfMode.ACCEL)
        engine.arm(sim.nowNanos)
        sim.run(7.0, forward = { 5.0 })
        assertNotNull(snapshot().accel)
        engine.reset()
        assertNull(snapshot().accel)
        assertEquals(PerfPhase.IDLE, engine.phase)
        assertTrue("支架姿态和车头方向留着", snapshot().headingKnown)
    }

    @Test
    fun `poor speed accuracy is flagged on the result`() {
        sim.accuracy = 2.0
        armAccelAtRest()
        // 速度精度 2 m/s 时就绪要求车速低于 2：停着可以
        assertEquals(PerfPhase.ACCEL_READY, engine.phase)
        sim.run(7.0, forward = { 5.0 })
        assertEquals(FixQuality.POOR, snapshot().accel!!.quality)
        assertNotEquals(FixQuality.GOOD, snapshot().accel!!.quality)
    }
}
