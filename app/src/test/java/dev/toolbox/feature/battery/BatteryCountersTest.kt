package dev.toolbox.feature.battery

import android.os.BatteryManager
import dev.toolbox.core.source.battery.BatteryCounters
import dev.toolbox.core.source.battery.BatteryMath
import dev.toolbox.core.source.battery.BatteryPlugged
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.core.source.battery.CurrentNormalizer
import dev.toolbox.core.source.battery.batteryPolling
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 这个工具给电池数据源加的几项：充电器上限、剩余电荷、系统估的充满时间。 */
@OptIn(ExperimentalCoroutinesApi::class)
class BatteryCountersTest {

    @Test
    fun `charger extras are parsed when present and positive`() {
        val ints = mapOf(
            BatteryManager.EXTRA_LEVEL to 50,
            BatteryMath.EXTRA_MAX_CHARGING_CURRENT to 3_000_000,
            BatteryMath.EXTRA_MAX_CHARGING_VOLTAGE to 0,
        )
        val state = BatteryMath.parseState({ ints[it] }, { null }, 34)
        assertEquals(3_000_000, state.maxChargingMicroAmps)
        assertNull(state.maxChargingMicroVolts)
        assertNull(BatteryMath.parseState({ null }, { null }, 34).maxChargingMicroAmps)
    }

    @Test
    fun `counters drop unsupported values`() {
        assertEquals(BatteryCounters(3_000_000, 600_000L), BatteryMath.counters(3_000_000, 600_000L))
        assertEquals(BatteryCounters.NONE, BatteryMath.counters(Int.MIN_VALUE, -1L))
        assertEquals(BatteryCounters.NONE, BatteryMath.counters(0, 0L))
        assertEquals(BatteryCounters.NONE, BatteryMath.counters(null, null))
    }

    @Test
    fun `polling reads counters about once a second and attaches them to every reading`() = runTest {
        var reads = 0
        val out = mutableListOf<BatteryReading>()
        backgroundScope.launch {
            batteryPolling(
                intervalMillis = 250,
                readRawCurrent = { -400 },
                latestState = { BatteryState() },
                normalizer = CurrentNormalizer(),
                clockNanos = { 0L },
                readCounters = {
                    reads++
                    BatteryCounters(chargeCounterMicroAmpHours = 1000 * reads, chargeTimeRemainingMillis = null)
                },
            ).collect { out.add(it) }
        }
        runCurrent()
        advanceTimeBy(1_900)
        runCurrent()
        // 0、250、…、1750 ms 共 8 条；计数在 0 和 1000 ms 各读一次
        assertEquals(8, out.size)
        assertEquals(2, reads)
        assertEquals(List(4) { 1000 } + List(4) { 2000 }, out.map { it.chargeCounterMicroAmpHours })
    }

    @Test
    fun `counters are read for the state of the same moment`() = runTest {
        var state = BatteryState(plugged = BatteryPlugged.NONE)
        val asked = mutableListOf<BatteryState>()
        val out = mutableListOf<BatteryReading>()
        backgroundScope.launch {
            batteryPolling(
                intervalMillis = 250,
                readRawCurrent = { -400 },
                latestState = { state },
                normalizer = CurrentNormalizer(),
                clockNanos = { 0L },
                readCounters = {
                    asked += it
                    BatteryCounters.NONE
                },
            ).collect { out.add(it) }
        }
        runCurrent()
        state = BatteryState(plugged = BatteryPlugged.USB)
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(listOf(BatteryPlugged.NONE, BatteryPlugged.USB), asked.map { it.plugged })
        assertEquals(listOf(out[0].state, out[4].state), asked)
    }
}
