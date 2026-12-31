package dev.toolbox.core.source.battery

import android.os.BatteryManager
import dev.toolbox.core.source.battery.BatteryCurrent.normalize
import dev.toolbox.core.source.battery.CurrentDirection.CHARGING
import dev.toolbox.core.source.battery.CurrentDirection.DISCHARGING
import dev.toolbox.core.source.battery.CurrentDirection.UNKNOWN
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BatteryMathTest {

    /** 按顺序喂一串 (原始值, 方向)，返回每一条的毫安数和最后的约定。 */
    private fun run(vararg samples: Pair<Int, CurrentDirection>, start: CurrentConvention = CurrentConvention()):
        Pair<List<Float?>, CurrentConvention> {
        var c = start
        val out = samples.map { (raw, dir) ->
            val r = normalize(raw, dir, c)
            c = r.convention
            r.milliAmps
        }
        return out to c
    }

    private fun assertMilliAmps(expected: Float, actual: Float?) {
        assertEquals(expected, actual!!, 1e-3f)
    }

    // ── 电流：单位 ──

    @Test
    fun `microamp phone discharging follows the documented sign`() {
        val (out, c) = run(-412_000 to DISCHARGING)
        assertMilliAmps(-412f, out.single())
        assertEquals(CurrentUnit.MICRO, c.unit)
        assertEquals(false, c.inverted)
    }

    @Test
    fun `microamp phone with the sign inverted still reads negative when discharging`() {
        val (out, c) = run(412_000 to DISCHARGING, -1_500_000 to CHARGING)
        assertMilliAmps(-412f, out[0])
        assertEquals(true, c.inverted)
        assertMilliAmps(1500f, out[1])
    }

    @Test
    fun `charging always reads positive, whatever the raw sign and the convention`() {
        val (out, c) = run(1_830_000 to CHARGING, -1_830_000 to CHARGING)
        assertMilliAmps(1830f, out[0])
        assertMilliAmps(1830f, out[1])
        assertNull(c.inverted)
        // 模拟器：不管充放电都报 +900000。放电时认成「反号」，充电时也不会因此写成负数
        val (emu, ce) = run(900_000 to DISCHARGING, 900_000 to CHARGING, 900_000 to DISCHARGING)
        assertEquals(listOf(-900f, 900f, -900f), emu)
        assertEquals(true, ce.inverted)
        val normal = CurrentConvention(unit = CurrentUnit.MICRO, inverted = false)
        assertMilliAmps(300f, normalize(-300_000, CHARGING, normal).milliAmps)
    }

    @Test
    fun `milliamp phone is read as milliamps at once and latched after three discharging samples`() {
        val (out, c) = run(-412 to DISCHARGING, -398 to DISCHARGING)
        assertEquals(listOf(-412f, -398f), out)
        // 两条还不认定
        assertNull(c.unit)
        assertEquals(2, c.milliStreak)
        val (out3, c3) = run(-405 to DISCHARGING, start = c)
        assertEquals(listOf(-405f), out3)
        assertEquals(CurrentUnit.MILLI, c3.unit)
        // 认定以后，方向不明时的小数值也按毫安算
        val (full, _) = run(3 to UNKNOWN, start = c3)
        assertMilliAmps(3f, full.single())
    }

    @Test
    fun `milliamp phone reporting positive discharge is flipped`() {
        val (out, c) = run(412 to DISCHARGING, 405 to DISCHARGING, 399 to DISCHARGING)
        assertEquals(listOf(-412f, -405f, -399f), out)
        assertEquals(CurrentUnit.MILLI, c.unit)
        assertEquals(true, c.inverted)
    }

    @Test
    fun `small charging values count as milliamps but never latch the unit`() {
        val (out, c) = run(1500 to CHARGING, 1480 to CHARGING, 1490 to CHARGING, 1470 to CHARGING)
        assertEquals(listOf(1500f, 1480f, 1490f, 1470f), out)
        assertNull(c.unit)
        assertEquals(0, c.milliStreak)
    }

    @Test
    fun `near zero with an unknown direction is read as documented microamps`() {
        // 充满了、接着电源：电流本来就接近 0，按微安算是 0.05 mA，不会变成 50 mA
        val (out, c) = run(50 to UNKNOWN)
        assertMilliAmps(0.05f, out.single())
        assertNull(c.unit)
    }

    @Test
    fun `once microamps are certain small values stay microamps`() {
        val (out, c) = run(-300_000 to DISCHARGING, -15_000 to DISCHARGING, -15_000 to DISCHARGING, -15_000 to DISCHARGING)
        assertEquals(CurrentUnit.MICRO, c.unit)
        out.drop(1).forEach { assertMilliAmps(-15f, it) }
    }

    @Test
    fun `a big value overrides a milliamp latch`() {
        val latched = CurrentConvention(unit = CurrentUnit.MILLI, milliStreak = 3, inverted = false)
        val (out, c) = run(-500_000 to DISCHARGING, start = latched)
        assertMilliAmps(-500f, out.single())
        assertEquals(CurrentUnit.MICRO, c.unit)
    }

    @Test
    fun `the streak only counts consecutive discharging samples`() {
        // 拔掉充电器那一下：放电、放电、又认成充电 → 重新数
        val (_, c) = run(-12 to DISCHARGING, -15 to DISCHARGING, 8 to CHARGING, -400 to DISCHARGING, -410 to DISCHARGING)
        assertNull(c.unit)
        assertEquals(2, c.milliStreak)
        // 0 也不算数
        val (_, c0) = run(-12 to DISCHARGING, 0 to DISCHARGING, -15 to DISCHARGING)
        assertEquals(1, c0.milliStreak)
    }

    @Test
    fun `unsupported current gives null and keeps the convention`() {
        val before = CurrentConvention(unit = CurrentUnit.MICRO, inverted = true)
        val r = normalize(BatteryCurrent.UNSUPPORTED, DISCHARGING, before)
        assertNull(r.milliAmps)
        assertEquals(before, r.convention)
        assertEquals(Int.MIN_VALUE, BatteryCurrent.UNSUPPORTED)
    }

    @Test
    fun `extreme values do not overflow`() {
        val (out, c) = run(Int.MAX_VALUE to DISCHARGING, Int.MIN_VALUE + 1 to CHARGING)
        assertEquals(CurrentUnit.MICRO, c.unit)
        assertTrue(out.all { it != null && it.isFinite() })
        assertTrue(out[0]!! < 0f)
    }

    @Test
    fun `an unknown direction follows the learnt convention, else the raw sign`() {
        val inverted = CurrentConvention(unit = CurrentUnit.MICRO, inverted = true)
        assertMilliAmps(-2f, normalize(2_000, UNKNOWN, inverted).milliAmps)
        val normal = CurrentConvention(unit = CurrentUnit.MICRO, inverted = false)
        assertMilliAmps(2f, normalize(2_000, UNKNOWN, normal).milliAmps)
        assertMilliAmps(-0.04f, normalize(-40, UNKNOWN, CurrentConvention()).milliAmps)
    }

    @Test
    fun `zero is zero without a minus sign`() {
        val r = normalize(0, DISCHARGING, CurrentConvention())
        assertEquals(0f.toBits(), r.milliAmps!!.toBits())
        assertEquals(CurrentConvention(), r.convention)
    }

    @Test
    fun `tiny discharge readings do not decide the sign`() {
        val (_, c) = run(5_000 to DISCHARGING, start = CurrentConvention(unit = CurrentUnit.MICRO))
        assertNull(c.inverted)
    }

    @Test
    fun `direction comes from the plug first, then the status`() {
        assertEquals(DISCHARGING, BatteryCurrent.direction(BatteryStatus.CHARGING, BatteryPlugged.NONE))
        assertEquals(DISCHARGING, BatteryCurrent.direction(BatteryStatus.FULL, BatteryPlugged.NONE))
        assertEquals(CHARGING, BatteryCurrent.direction(BatteryStatus.CHARGING, BatteryPlugged.AC))
        assertEquals(DISCHARGING, BatteryCurrent.direction(BatteryStatus.DISCHARGING, BatteryPlugged.USB))
        assertEquals(UNKNOWN, BatteryCurrent.direction(BatteryStatus.FULL, BatteryPlugged.AC))
        assertEquals(UNKNOWN, BatteryCurrent.direction(BatteryStatus.NOT_CHARGING, BatteryPlugged.USB))
        assertEquals(UNKNOWN, BatteryCurrent.direction(null, null))
        assertEquals(CHARGING, BatteryCurrent.direction(BatteryStatus.CHARGING, null))
    }

    @Test
    fun `normalizer remembers the convention and reports changes`() {
        val changes = mutableListOf<CurrentConvention>()
        val n = CurrentNormalizer { changes += it }
        val unplugged = BatteryState(status = BatteryStatus.DISCHARGING, plugged = BatteryPlugged.NONE)
        assertMilliAmps(-412f, n.next(412_000, unplugged))
        assertMilliAmps(-410f, n.next(410_000, unplugged))
        // 认定了一次（单位、正负号同时），之后不变就不再回调
        assertEquals(1, changes.size)
        assertEquals(CurrentUnit.MICRO, n.convention.unit)
        assertEquals(true, n.convention.inverted)
        val charging = BatteryState(status = BatteryStatus.CHARGING, plugged = BatteryPlugged.AC)
        assertMilliAmps(1200f, n.next(-1_200_000, charging))
        assertNull(n.next(BatteryCurrent.UNSUPPORTED, charging))
    }

    // ── 广播里的各项 ──

    @Test
    fun `voltage is millivolts with volts and microvolts recognised by size`() {
        assertEquals(4.12f, BatteryMath.voltageVolts(4120)!!, 1e-5f)
        assertEquals(4.12f, BatteryMath.voltageVolts(4_120_000)!!, 1e-5f)
        assertEquals(4f, BatteryMath.voltageVolts(4)!!, 0f)
        assertNull(BatteryMath.voltageVolts(0))
        assertNull(BatteryMath.voltageVolts(-1))
    }

    @Test
    fun `temperature is in tenths of a degree and implausible values are dropped`() {
        assertEquals(31.4f, BatteryMath.temperatureCelsius(314)!!, 1e-5f)
        assertEquals(-5f, BatteryMath.temperatureCelsius(-50)!!, 1e-5f)
        assertEquals(0f, BatteryMath.temperatureCelsius(0)!!, 0f)
        assertNull(BatteryMath.temperatureCelsius(2_000))
        assertNull(BatteryMath.temperatureCelsius(-500))
    }

    @Test
    fun `level is a percentage of the scale`() {
        assertEquals(76, BatteryMath.levelPercent(76, 100))
        assertEquals(76, BatteryMath.levelPercent(38, 50))
        assertEquals(76, BatteryMath.levelPercent(76, 0))
        assertEquals(100, BatteryMath.levelPercent(150, 100))
        assertNull(BatteryMath.levelPercent(-1, 100))
    }

    @Test
    fun `power is volts times amps, always positive`() {
        assertEquals(1.697f, BatteryMath.powerWatts(4.12f, -412f)!!, 1e-3f)
        assertEquals(7.54f, BatteryMath.powerWatts(4.12f, 1830f)!!, 1e-2f)
        assertEquals(0f, BatteryMath.powerWatts(4.12f, 0f)!!, 0f)
        assertNull(BatteryMath.powerWatts(null, -412f))
        assertNull(BatteryMath.powerWatts(4.12f, null))
        val reading = BatteryReading(-412f, BatteryState(voltageVolts = 4.12f), 0L)
        assertEquals(1.697f, reading.powerWatts!!, 1e-3f)
        assertNull(BatteryReading(null, BatteryState(voltageVolts = 4.12f), 0L).powerWatts)
    }

    private val extras = mapOf(
        BatteryManager.EXTRA_LEVEL to 76,
        BatteryManager.EXTRA_SCALE to 100,
        BatteryManager.EXTRA_STATUS to BatteryManager.BATTERY_STATUS_DISCHARGING,
        BatteryManager.EXTRA_PLUGGED to 0,
        BatteryManager.EXTRA_HEALTH to BatteryManager.BATTERY_HEALTH_GOOD,
        BatteryManager.EXTRA_VOLTAGE to 4120,
        BatteryManager.EXTRA_TEMPERATURE to 314,
        BatteryMath.EXTRA_CYCLE_COUNT to 214,
    )

    private fun parse(ints: Map<String, Int>, technology: String? = "Li-poly", sdk: Int = 34) =
        BatteryMath.parseState({ ints[it] }, { if (it == BatteryManager.EXTRA_TECHNOLOGY) technology else null }, sdk)

    @Test
    fun `battery broadcast extras are parsed`() {
        assertEquals(
            BatteryState(
                levelPercent = 76,
                status = BatteryStatus.DISCHARGING,
                plugged = BatteryPlugged.NONE,
                health = BatteryHealth.GOOD,
                voltageVolts = 4.12f,
                temperatureCelsius = 31.4f,
                technology = "Li-poly",
                cycleCount = 214,
            ),
            parse(extras),
        )
    }

    @Test
    fun `cycle count only from Android 14 and only when reported`() {
        assertNull(parse(extras, sdk = 33).cycleCount)
        assertNull(parse(extras + (BatteryMath.EXTRA_CYCLE_COUNT to -1)).cycleCount)
        assertEquals(0, parse(extras + (BatteryMath.EXTRA_CYCLE_COUNT to 0)).cycleCount)
        assertEquals("android.os.extra.CYCLE_COUNT", BatteryMath.EXTRA_CYCLE_COUNT)
    }

    @Test
    fun `missing extras stay unknown`() {
        assertEquals(BatteryState.UNKNOWN, parse(emptyMap(), technology = null))
        assertNull(parse(extras, technology = "  ").technology)
        // 没给 scale 按 100 算
        assertEquals(76, parse(extras - BatteryManager.EXTRA_SCALE).levelPercent)
    }

    @Test
    fun `status, plug and health map to labels`() {
        assertEquals(BatteryStatus.CHARGING, BatteryStatus.fromAndroid(BatteryManager.BATTERY_STATUS_CHARGING))
        assertEquals(BatteryStatus.DISCHARGING, BatteryStatus.fromAndroid(BatteryManager.BATTERY_STATUS_DISCHARGING))
        assertEquals(BatteryStatus.NOT_CHARGING, BatteryStatus.fromAndroid(BatteryManager.BATTERY_STATUS_NOT_CHARGING))
        assertEquals(BatteryStatus.FULL, BatteryStatus.fromAndroid(BatteryManager.BATTERY_STATUS_FULL))
        assertEquals(BatteryStatus.UNKNOWN, BatteryStatus.fromAndroid(BatteryManager.BATTERY_STATUS_UNKNOWN))
        assertEquals(BatteryStatus.UNKNOWN, BatteryStatus.fromAndroid(99))

        assertEquals(BatteryPlugged.NONE, BatteryPlugged.fromAndroid(0))
        assertEquals(BatteryPlugged.AC, BatteryPlugged.fromAndroid(BatteryManager.BATTERY_PLUGGED_AC))
        assertEquals(BatteryPlugged.USB, BatteryPlugged.fromAndroid(BatteryManager.BATTERY_PLUGGED_USB))
        assertEquals(BatteryPlugged.WIRELESS, BatteryPlugged.fromAndroid(BatteryManager.BATTERY_PLUGGED_WIRELESS))
        assertEquals(BatteryPlugged.DOCK, BatteryPlugged.fromAndroid(8))
        assertEquals(BatteryPlugged.OTHER, BatteryPlugged.fromAndroid(16))
        // 几位同时有时取交流
        assertEquals(BatteryPlugged.AC, BatteryPlugged.fromAndroid(3))

        assertEquals(BatteryHealth.GOOD, BatteryHealth.fromAndroid(BatteryManager.BATTERY_HEALTH_GOOD))
        assertEquals(BatteryHealth.OVERHEAT, BatteryHealth.fromAndroid(BatteryManager.BATTERY_HEALTH_OVERHEAT))
        assertEquals(BatteryHealth.DEAD, BatteryHealth.fromAndroid(BatteryManager.BATTERY_HEALTH_DEAD))
        assertEquals(BatteryHealth.OVER_VOLTAGE, BatteryHealth.fromAndroid(BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE))
        assertEquals(BatteryHealth.FAILURE, BatteryHealth.fromAndroid(BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE))
        assertEquals(BatteryHealth.COLD, BatteryHealth.fromAndroid(BatteryManager.BATTERY_HEALTH_COLD))
        assertEquals(BatteryHealth.UNKNOWN, BatteryHealth.fromAndroid(BatteryManager.BATTERY_HEALTH_UNKNOWN))

        // 每个枚举里的标签互不相同
        assertEquals(BatteryStatus.entries.size, BatteryStatus.entries.map { it.label }.toSet().size)
        assertEquals(BatteryPlugged.entries.size, BatteryPlugged.entries.map { it.label }.toSet().size)
        assertEquals(BatteryHealth.entries.size, BatteryHealth.entries.map { it.label }.toSet().size)
    }

    // ── 轮询 ──

    @Test
    fun `polling reads at once, then every interval, until cancelled`() = runTest {
        val raws = ArrayDeque(listOf(-412_000, -405_000, -398_000, -401_000, -399_000, -400_000, -400_000))
        var reads = 0
        val state = BatteryState(status = BatteryStatus.DISCHARGING, plugged = BatteryPlugged.NONE, voltageVolts = 4.1f)
        val out = mutableListOf<BatteryReading>()
        val job = backgroundScope.launch {
            batteryPolling(
                intervalMillis = 250,
                readRawCurrent = { reads++; raws.removeFirst() },
                latestState = { state },
                normalizer = CurrentNormalizer(),
                clockNanos = { testScheduler.currentTime * 1_000_000L },
            ).collect { out += it }
        }
        runCurrent()
        assertEquals(1, out.size)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf(0L, 250L, 500L, 750L, 1_000L), out.map { it.timestampNanos / 1_000_000L })
        assertEquals(listOf(-412f, -405f, -398f, -401f, -399f), out.map { it.currentMilliAmps })
        assertTrue(out.all { it.state == state })
        job.cancel()
        advanceTimeBy(1_000)
        runCurrent()
        // 取消以后不再读
        assertEquals(5, reads)
    }

    @Test
    fun `polling keeps the broadcast state when the current is not reported`() = runTest {
        val states = ArrayDeque(listOf(BatteryState(levelPercent = 40), BatteryState(levelPercent = 41)))
        var latest = states.removeFirst()
        val out = mutableListOf<BatteryReading>()
        backgroundScope.launch {
            batteryPolling(
                intervalMillis = 250,
                readRawCurrent = { BatteryCurrent.UNSUPPORTED },
                latestState = { latest },
                normalizer = CurrentNormalizer(),
                clockNanos = { testScheduler.currentTime * 1_000_000L },
            ).collect { out += it }
        }
        runCurrent()
        latest = states.removeFirst()
        advanceTimeBy(250)
        runCurrent()
        assertEquals(listOf(40, 41), out.map { it.state.levelPercent })
        assertTrue(out.all { it.currentMilliAmps == null })
    }

    // ── 正负号可信以后 ──

    private fun steady(raw: Int, direction: CurrentDirection, start: CurrentConvention = CurrentConvention(), times: Int = BatteryCurrent.SIGN_STREAK) =
        run(*Array(times) { raw to direction }, start = start).second

    @Test
    fun `耗电比充电器给的多时，充电中也写负数`() {
        val trusted = steady(1_500_000, CHARGING, steady(-400_000, DISCHARGING))
        assertMilliAmps(-300f, normalize(-300_000, CHARGING, trusted).milliAmps)
        assertMilliAmps(300f, normalize(300_000, CHARGING, trusted).milliAmps)
        // 正负号反着报的机器
        val inverted = steady(-1_500_000, CHARGING, steady(400_000, DISCHARGING))
        assertMilliAmps(-300f, normalize(300_000, CHARGING, inverted).milliAmps)
    }

    @Test
    fun `不管充放电都报正数的机器，充电一直是正数`() {
        val c = steady(900_000, CHARGING, steady(900_000, DISCHARGING), times = 200)
        assertMilliAmps(900f, normalize(900_000, CHARGING, c).milliAmps)
        assertMilliAmps(-900f, normalize(900_000, DISCHARGING, c).milliAmps)
    }

    @Test
    fun `拔插充电器时没跟上的几条读数不会认错正负号`() {
        // 刚拔掉时还报着充电的电流，马上又插上时还报着放电的电流
        val slow = run(
            1_500_000 to DISCHARGING, 1_500_000 to DISCHARGING, -400_000 to CHARGING, -400_000 to CHARGING,
            *Array(100) { 1_500_000 to CHARGING },
        ).second
        assertMilliAmps(1500f, normalize(1_500_000, CHARGING, slow).milliAmps)
        // 可信以后，拔掉的那一下也不会改约定
        val trusted = steady(1_500_000, CHARGING, steady(-400_000, DISCHARGING))
        val after = steady(1_500_000, DISCHARGING, trusted, times = 8)
        assertMilliAmps(1500f, normalize(1_500_000, CHARGING, after).milliAmps)
    }
}
