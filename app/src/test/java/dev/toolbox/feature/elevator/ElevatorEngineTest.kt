package dev.toolbox.feature.elevator

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ElevatorEngineTest {

    private val base = 2_000_000_000_000L
    private val g = 9.81f

    private fun nanos(seconds: Double): Long = base + (seconds * 1e9).toLong()

    /** 海拔 [h] 米处的气压（标准大气），给气压计用。 */
    private fun pressureAt(h: Double): Float = (1013.25 * (1 - h / 44330.77).pow(1 / 0.190263)).toFloat()

    /**
     * 把一段合成电梯曲线喂给引擎：加速度计 60 Hz（平放，竖直分量 = g + a），重力传感器同频，气压计 25 Hz。
     * [stopAt] 之后不再喂。返回最后一条的时刻（秒）。
     */
    private fun feed(
        engine: ElevatorEngine,
        ride: SyntheticRide,
        noise: Double = 0.03,
        withPressure: Boolean = true,
        startAt: Double = 0.0,
        stopAt: Double = Double.MAX_VALUE,
        heightOffset: Double = 100.0,
    ): Double {
        val random = Random(7)
        val rate = 60.0
        var i = 0
        var last = 0.0
        while (true) {
            val t = startAt + i / rate
            if (t > ride.totalSeconds || t > stopAt) break
            val n = nanos(t)
            engine.onGravity(n, 0f, 0f, g)
            if (withPressure && i % 2 == 0) {
                engine.onPressure(n, pressureAt(heightOffset + ride.heightAt(t)))
            }
            val a = ride.a(t) + noise * random.nextGaussian()
            engine.onAccel(n, 0.1f, -0.05f, (g + a).toFloat())
            last = t
            i++
        }
        return last
    }

    private fun startedEngine(hasGravity: Boolean = true): ElevatorEngine =
        ElevatorEngine(hasGravity).also { it.start(nanos(0.0)) }

    @Test
    fun `a full ride up with a barometer is fused`() {
        val engine = startedEngine()
        val ride = SyntheticRide(pre = 4.0, post = 3.0)
        feed(engine, ride)
        val snap = engine.snapshot()
        assertEquals(ElevatorPhase.RESULT, snap.phase)
        val r = snap.result!!
        assertEquals(RideDirection.UP, r.direction)
        assertEquals(RideQuality.FUSED, r.quality)
        assertEquals(RideEnding.NORMAL, r.ending)
        assertEquals(30.0, r.height, 0.3)
        assertEquals(1.75, r.maxSpeed, 0.05)
        assertEquals(0.8, r.startAccel, 0.1)
        assertEquals(10, snap.floors)
        assertFalse(engine.isRunning)
        val trace = engine.takeTrace()!!
        assertTrue(trace.size in 3..ElevatorEngine.TRACE_POINTS + 1)
    }

    @Test
    fun `without a barometer or gravity sensor the ride still works`() {
        val engine = startedEngine(hasGravity = false)
        val ride = SyntheticRide(pre = 4.0, post = 3.0, sign = -1)
        feed(engine, ride, withPressure = false)
        val r = engine.snapshot().result!!
        assertEquals(RideDirection.DOWN, r.direction)
        assertEquals(RideQuality.ACCEL_ONLY, r.quality)
        assertEquals(-30.0, r.height, 1.5)
    }

    @Test
    fun `changing the floor height recomputes floors`() {
        val engine = startedEngine()
        feed(engine, SyntheticRide(pre = 4.0, post = 3.0))
        assertEquals(10, engine.snapshot().floors)
        repeat(5) { engine.stepFloor(1) }
        assertEquals(35, engine.snapshot().floorTenths)
        assertEquals(9, engine.snapshot().floors)
        repeat(40) { engine.stepFloor(-1) }
        assertEquals(ElevatorMath.FLOOR_MIN_TENTHS, engine.snapshot().floorTenths)
    }

    @Test
    fun `calibration waits while the phone shakes`() {
        val engine = startedEngine()
        val random = Random(3)
        var t = 0.0
        while (t < 7.0) {
            engine.onAccel(nanos(t), 0f, 0f, (g + 0.5 * random.nextGaussian()).toFloat())
            t += 1 / 60.0
        }
        val snap = engine.snapshot()
        assertEquals(ElevatorPhase.CALIBRATING, snap.phase)
        assertTrue(snap.unsteady)
        // 放稳以后通过
        while (t < 10.0) {
            engine.onAccel(nanos(t), 0f, 0f, g)
            t += 1 / 60.0
        }
        assertEquals(ElevatorPhase.ARMED, engine.snapshot().phase)
        assertFalse(engine.snapshot().unsteady)
        assertEquals(0.0, engine.snapshot().liveSpeed!!, 0.0)
    }

    @Test
    fun `a gap of more than half a second interrupts`() {
        val engine = startedEngine()
        var t = 0.0
        while (t < 3.0) {
            engine.onAccel(nanos(t), 0f, 0f, g)
            t += 1 / 60.0
        }
        assertEquals(ElevatorPhase.ARMED, engine.snapshot().phase)
        engine.onAccel(nanos(t + 0.6), 0f, 0f, g)
        val snap = engine.snapshot()
        assertEquals(ElevatorPhase.IDLE, snap.phase)
        assertTrue(snap.interrupted)
        // 页面一直开着：原因是读数断了，不是离开过
        assertEquals(ElevatorInterruption.READINGS_GAP, snap.interruption)
        assertFalse(engine.isRunning)
    }

    @Test
    fun `readings older than the start are ignored`() {
        val engine = startedEngine()
        engine.onAccel(nanos(-5.0), 0f, 0f, g)
        engine.onAccel(nanos(0.01), 0f, 0f, g)
        engine.onAccel(nanos(0.03), 0f, 0f, g)
        assertEquals(ElevatorPhase.CALIBRATING, engine.snapshot().phase)
        assertFalse(engine.snapshot().interrupted)
    }

    @Test
    fun `barometer windows with too few points give no height`() {
        val engine = startedEngine()
        engine.onPressure(nanos(0.1), pressureAt(100.0))
        engine.onPressure(nanos(0.5), pressureAt(100.0))
        engine.onPressure(nanos(5.1), pressureAt(110.0))
        engine.onPressure(nanos(5.5), pressureAt(110.0))
        engine.onPressure(nanos(5.9), pressureAt(110.0))
        assertNull(engine.baroHeight(nanos(1.0), nanos(6.0)))
        engine.onPressure(nanos(0.9), pressureAt(100.0))
        // 时间倒退：旧的丢掉重来
        assertNull(engine.baroHeight(nanos(1.0), nanos(6.0)))
    }

    @Test
    fun `barometer height is the difference of the two window means`() {
        val engine = startedEngine()
        var t = 0.0
        while (t < 6.0) {
            engine.onPressure(nanos(t), pressureAt(if (t < 3.0) 100.0 else 112.0))
            t += 0.2
        }
        assertEquals(12.0, engine.baroHeight(nanos(2.0), nanos(5.9))!!, 0.01)
    }

    @Test
    fun `pressure closer than 100 ms apart is thinned`() {
        val engine = startedEngine()
        // 1 秒窗口里 20 条、每 50 ms 一条：只留每 100 ms 一条
        val step = 50_000_000L
        for (i in 0 until 20) engine.onPressure(base + i * step, pressureAt(100.0 + i))
        for (i in 0 until 20) engine.onPressure(nanos(2.0) + i * step, pressureAt(100.0))
        val h = engine.baroHeight(nanos(1.0), nanos(3.0))!!
        // 留下的是 0、2、4…18 米，平均 9 米
        assertEquals(-9.0, h, 0.05)
    }

    @Test
    fun `start then cancel goes back to idle`() {
        val engine = ElevatorEngine(hasGravity = true)
        engine.primary(nanos(0.0))
        assertEquals(ElevatorPhase.CALIBRATING, engine.snapshot().phase)
        assertTrue(engine.isRunning)
        engine.primary(nanos(0.5))
        val snap = engine.snapshot()
        assertEquals(ElevatorPhase.IDLE, snap.phase)
        assertFalse(snap.interrupted)
        assertFalse(engine.isRunning)
        assertEquals(0, engine.takeTrace()!!.size)
    }

    @Test
    fun `leaving the page interrupts a measurement but keeps a result`() {
        val engine = startedEngine()
        engine.hide()
        assertEquals(ElevatorPhase.IDLE, engine.snapshot().phase)
        assertTrue(engine.snapshot().interrupted)
        assertEquals(ElevatorInterruption.PAGE_HIDDEN, engine.snapshot().interruption)

        val done = startedEngine()
        feed(done, SyntheticRide(pre = 4.0, post = 3.0))
        done.hide()
        assertEquals(ElevatorPhase.RESULT, done.snapshot().phase)
        assertFalse(done.snapshot().interrupted)
    }

    @Test
    fun `no readings after the start is a failure and retry starts again`() {
        val engine = startedEngine()
        engine.tick(nanos(2.0))
        assertEquals(ElevatorPhase.CALIBRATING, engine.snapshot().phase)
        engine.tick(nanos(3.5))
        val snap = engine.snapshot()
        assertTrue(snap.failed)
        assertEquals(ElevatorPhase.IDLE, snap.phase)
        assertFalse(engine.isRunning)
        engine.retry(nanos(4.0))
        assertFalse(engine.snapshot().failed)
        assertEquals(ElevatorPhase.CALIBRATING, engine.snapshot().phase)
    }

    @Test
    fun `system reporting the sensor unavailable fails only while running`() {
        val idle = ElevatorEngine(hasGravity = true)
        idle.fail()
        assertFalse(idle.snapshot().failed)
        val engine = startedEngine()
        engine.fail()
        assertTrue(engine.snapshot().failed)
    }

    @Test
    fun `finishing by hand mid ride gives a manual result`() {
        val engine = startedEngine()
        val ride = SyntheticRide(pre = 4.0, post = 3.0)
        feed(engine, ride, stopAt = ride.startSeconds + 8.0)
        val moving = engine.snapshot()
        assertEquals(ElevatorPhase.MOVING, moving.phase)
        assertEquals(RideDirection.UP, moving.direction)
        assertEquals(1.75, moving.liveSpeed!!, 0.1)
        assertTrue(moving.liveHeight!! > 5.0)
        engine.primary(nanos(ride.startSeconds + 8.0))
        val snap = engine.snapshot()
        assertEquals(ElevatorPhase.RESULT, snap.phase)
        assertEquals(RideEnding.MANUAL, snap.result!!.ending)
        assertNotNull(engine.takeTrace())
    }

    @Test
    fun `lifting the phone is vetoed and goes back to waiting`() {
        val engine = startedEngine()
        var t = 0.0
        val rate = 60.0
        var sawMoving = false
        while (t < 9.0) {
            val a = when {
                t < 4.0 -> 0.0
                t < 4.5 -> 0.8
                t < 5.0 -> -0.8
                else -> 0.0
            }
            engine.onAccel(nanos(t), 0f, 0f, (g + a).toFloat())
            if (engine.snapshot().phase == ElevatorPhase.MOVING) sawMoving = true
            t += 1 / rate
        }
        assertTrue(sawMoving)
        val snap = engine.snapshot()
        assertEquals(ElevatorPhase.ARMED, snap.phase)
        assertTrue(snap.vetoed)
        assertNull(snap.result)
    }

    @Test
    fun `a vetoed lift in a shaky hand leaves the baseline alone and a real ride still works`() {
        // 回到等启动后的第一条读数落在手抖的不同相位上：每个都试一遍
        for (k in 0 until 12) {
            val engine = startedEngine()
            val random = Random(11L + k)
            val liftAt = 4.0 + k / 60.0
            val vetoBy = liftAt + 4.0
            val rideAt = liftAt + 14.0
            val ride = SyntheticRide(pre = 1.0, post = 3.0)
            val rate = 60.0
            var sawMoving = false
            var i = 0
            while (true) {
                val t = i / rate
                if (t > rideAt + ride.totalSeconds) break
                val lift = when {
                    t < liftAt -> 0.0
                    t < liftAt + 0.5 -> 0.8
                    t < liftAt + 1.0 -> -0.8
                    else -> 0.0
                }
                val a = 0.2 * sin(2 * PI * 9.0 * t) + 0.05 * random.nextGaussian() + lift + ride.a(t - rideAt)
                val n = nanos(t)
                engine.onGravity(n, 0f, 0f, g)
                engine.onAccel(n, 0.1f, -0.05f, (g + a).toFloat())
                val phase = engine.snapshot().phase
                if (t < vetoBy && phase == ElevatorPhase.MOVING) sawMoving = true
                if (t >= vetoBy && t < rideAt) {
                    // 否决以后静止的十秒：不该再「启动」，基线也不该被手抖拉偏
                    assertEquals("k=$k t=$t", ElevatorPhase.ARMED, phase)
                }
                if (abs(t - (rideAt - 0.5)) < 0.5 / rate) {
                    assertTrue("k=$k 否决了", engine.snapshot().vetoed)
                    val offset = engine.baselineValue - g
                    assertTrue("k=$k 基线偏了 $offset", abs(offset) < 0.05)
                }
                i++
            }
            assertTrue("k=$k", sawMoving)
            val snap = engine.snapshot()
            assertEquals("k=$k", ElevatorPhase.RESULT, snap.phase)
            val r = snap.result!!
            assertEquals(RideDirection.UP, r.direction)
            assertEquals(RideEnding.NORMAL, r.ending)
            assertEquals("k=$k", 30.0, r.height, 1.5)
        }
    }

    @Test
    fun `a tap meant for the label on screen is ignored once the engine moved on`() {
        val engine = startedEngine()
        feed(engine, SyntheticRide(pre = 4.0, post = 3.0))
        val result = engine.snapshot().result
        assertNotNull(result)
        // 页面还显示「手动结束」时点的：结果刚出来，不能当成「再测一次」丢掉
        engine.primary(nanos(40.0), shown = ElevatorPhase.MOVING)
        assertEquals(ElevatorPhase.RESULT, engine.snapshot().phase)
        assertSame(result, engine.snapshot().result)
        engine.primary(nanos(40.0), shown = ElevatorPhase.RESULT)
        assertEquals(ElevatorPhase.CALIBRATING, engine.snapshot().phase)

        // 校准和等启动是同一个「取消」：标签没变，照常取消
        val armed = startedEngine()
        var t = 0.0
        while (t < 3.0) {
            armed.onAccel(nanos(t), 0f, 0f, g)
            t += 1 / 60.0
        }
        assertEquals(ElevatorPhase.ARMED, armed.snapshot().phase)
        armed.primary(nanos(t), shown = ElevatorPhase.CALIBRATING)
        assertEquals(ElevatorPhase.IDLE, armed.snapshot().phase)
    }

    @Test
    fun `trace comes about once a second while waiting`() {
        val engine = startedEngine()
        var t = 0.0
        var traces = 0
        while (t < 8.0) {
            engine.onAccel(nanos(t), 0f, 0f, g)
            if (engine.takeTrace() != null) traces++
            t += 1 / 60.0
        }
        // 开始时一份、进入等启动时一份，之后约每秒一份
        assertTrue("traces $traces", traces in 6..9)
    }

    @Test
    fun `trace is decimated to the point limit`() {
        val n = 5_000
        val trace = ElevatorEngine.decimate(LongArray(n) { it.toLong() }, DoubleArray(n), DoubleArray(n) { it.toDouble() })
        assertTrue(trace.size <= ElevatorEngine.TRACE_POINTS + 1)
        assertEquals((n - 1).toLong(), trace.timesMillis.last())
        assertEquals(0L, trace.timesMillis.first())
    }
}
