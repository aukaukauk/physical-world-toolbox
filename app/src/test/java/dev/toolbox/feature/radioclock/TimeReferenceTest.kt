package dev.toolbox.feature.radioclock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeReferenceTest {

    private val system = TimeReference(1_800_000_000_000.0, TimeKind.SYSTEM)
    private val network = TimeReference(1_800_000_000_400.0, TimeKind.NETWORK)
    private val satellite = TimeReference(1_800_000_000_350.0, TimeKind.SATELLITE)

    @Test
    fun `satellite beats network beats system`() {
        assertSame(satellite, TimeReference.pick(satellite, network, system))
        assertSame(network, TimeReference.pick(null, network, system))
        assertSame(system, TimeReference.pick(null, null, system))
    }

    @Test
    fun `utc follows the monotonic clock linearly`() {
        assertEquals(1_800_000_000_000.0, system.utcMillisAt(0L), 0.0)
        assertEquals(1_800_000_001_500.25, system.utcMillisAt(1_500_250_000L), 1e-3)
        assertEquals(1_800_003_600_000.0, system.utcMillisAt(3_600_000_000_000L), 1e-3)
    }

    @Test
    fun `base is utc minus the monotonic clock`() {
        assertEquals(1_799_999_990_000.0, TimeReference.base(1_800_000_000_000L, 10_000_000_000L), 1e-3)
        val ref = TimeReference(TimeReference.base(1_800_000_000_000L, 10_000_000_000L), TimeKind.SYSTEM)
        assertEquals(1_800_000_000_000.0, ref.utcMillisAt(10_000_000_000L), 1e-3)
    }

    @Test
    fun `frame zero is moved onto the monotonic clock by the nano time difference`() {
        // 第 0 帧比此刻早 30 ms 出来
        assertEquals(5_970_000_000L, frameZeroElapsedNanos(f0Nano = 1_000_000_000L, nowNano = 1_030_000_000L, nowElapsedNano = 6_000_000_000L))
        // 还没出来（在未来）
        assertEquals(6_020_000_000L, frameZeroElapsedNanos(f0Nano = 1_050_000_000L, nowNano = 1_030_000_000L, nowElapsedNano = 6_000_000_000L))
    }

    @Test
    fun `satellite base is the median of the samples`() {
        val samples = listOf(
            SatelliteSample(1_800_000_010_400L, 10_000_000_000L),
            SatelliteSample(1_800_000_011_300L, 11_000_000_000L),
            SatelliteSample(1_800_000_012_350L, 12_000_000_000L),
        )
        // 三个基准分别是 …000 400、…000 300、…000 350
        assertEquals(1_800_000_000_350.0, TimeReference.satelliteBase(samples)!!, 1e-3)
        assertEquals(1_800_000_000_350.0, TimeReference.satelliteBase(samples.take(2))!!, 1e-3)
        assertNull(TimeReference.satelliteBase(emptyList()))
    }

    @Test
    fun `satellite within two seconds of network time is accepted`() {
        val v = TimeReference.accept(network.baseMillis + 1_500.0, network.baseMillis, system.baseMillis)
        assertTrue(v.accepted)
        assertEquals(TimeKind.NETWORK, v.comparedTo)
        assertEquals(1_500.0, v.differenceMillis, 1e-6)
    }

    @Test
    fun `satellite more than two seconds off network time is rejected`() {
        val v = TimeReference.accept(network.baseMillis - 2_500.0, network.baseMillis, system.baseMillis)
        assertFalse(v.accepted)
        assertEquals(TimeKind.NETWORK, v.comparedTo)
        assertEquals(-2_500.0, v.differenceMillis, 1e-6)
    }

    @Test
    fun `without network time a satellite eighteen seconds off the system clock is accepted`() {
        val v = TimeReference.accept(system.baseMillis + 18_000.0, null, system.baseMillis)
        assertTrue(v.accepted)
        assertEquals(TimeKind.SYSTEM, v.comparedTo)
        assertEquals(18_000.0, v.differenceMillis, 1e-6)
    }

    @Test
    fun `without network time a satellite eleven minutes off is rejected`() {
        val v = TimeReference.accept(system.baseMillis - 11 * 60_000.0, null, system.baseMillis)
        assertFalse(v.accepted)
        assertEquals(TimeKind.SYSTEM, v.comparedTo)
    }

    @Test
    fun `anchor is written when unknown or off by more than two milliseconds`() {
        assertTrue(AnchorPolicy.shouldWrite(Double.NaN, 1_000.0))
        assertFalse(AnchorPolicy.shouldWrite(1_000.0, 1_001.5))
        assertFalse(AnchorPolicy.shouldWrite(1_000.0, 998.0))
        assertTrue(AnchorPolicy.shouldWrite(1_000.0, 1_002.5))
        assertTrue(AnchorPolicy.shouldWrite(1_000.0, 960.0))
        assertFalse(AnchorPolicy.shouldWrite(1_000.0, Double.NaN))
    }

    @Test
    fun `checks fast until two seconds after aligning then once a second`() {
        assertEquals(50L, AnchorPolicy.intervalMillis(null, 5_000_000_000L))
        assertEquals(50L, AnchorPolicy.intervalMillis(5_000_000_000L, 5_000_000_000L))
        assertEquals(50L, AnchorPolicy.intervalMillis(5_000_000_000L, 6_999_000_000L))
        assertEquals(1_000L, AnchorPolicy.intervalMillis(5_000_000_000L, 7_000_000_000L))
    }
}
