package dev.toolbox.feature.uwb

import android.Manifest
import androidx.core.uwb.RangingMeasurement
import androidx.core.uwb.RangingParameters
import androidx.core.uwb.RangingPosition
import androidx.core.uwb.RangingResult
import androidx.core.uwb.UwbAddress
import androidx.core.uwb.UwbComplexChannel
import androidx.core.uwb.UwbDevice
import androidx.core.uwb.exceptions.UwbHardwareNotAvailableException
import androidx.core.uwb.exceptions.UwbServiceNotAvailableException
import androidx.core.uwb.exceptions.UwbSystemCallbackException
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionLogic
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.RequestRecord
import dev.toolbox.core.permission.uwbRangingPermissions
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UwbResultsTest {

    private val peer = UwbDevice(UwbAddress(byteArrayOf(0x0A, 0x0B)))

    private fun position(distance: Float?, azimuth: Float?, elevation: Float?) = RangingResult.RangingResultPosition(
        peer,
        RangingPosition(distance?.let(::RangingMeasurement), azimuth?.let(::RangingMeasurement), elevation?.let(::RangingMeasurement), 123L),
    )

    @Test
    fun `position maps to a reading`() {
        val event = UwbResults.event(position(1.86f, 12f, -4f), receivedNanos = 99L)
        assertEquals(UwbEvent.Position(UwbReading(1.86f, 12f, -4f, 99L)), event)
    }

    @Test
    fun `missing and non-finite values become null`() {
        val event = UwbResults.event(position(Float.NaN, null, Float.POSITIVE_INFINITY), receivedNanos = 1L)
        assertEquals(UwbEvent.Position(UwbReading(null, null, null, 1L)), event)
    }

    @Test
    fun `peer disconnected and failures`() {
        assertEquals(UwbEvent.PeerLost(3), UwbResults.event(RangingResult.RangingResultPeerDisconnected(peer, 3), 0L))
        assertEquals(
            UwbEvent.Failed(UwbFailure.MAX_RETRY),
            UwbResults.event(RangingResult.RangingResultFailure(peer, RangingResult.RANGING_FAILURE_REASON_MAX_RR_RETRY_REACHED), 0L),
        )
        assertEquals(UwbEvent.Started, UwbResults.event(RangingResult.RangingResultInitialized(peer), 0L))
    }

    @Test
    fun `failure reasons`() {
        assertEquals(UwbFailure.UNKNOWN, UwbFailure.fromReason(RangingResult.RANGING_FAILURE_REASON_UNKNOWN))
        assertEquals(UwbFailure.BAD_PARAMETERS, UwbFailure.fromReason(RangingResult.RANGING_FAILURE_REASON_BAD_PARAMETERS))
        assertEquals(UwbFailure.FAILED_TO_START, UwbFailure.fromReason(RangingResult.RANGING_FAILURE_REASON_FAILED_TO_START))
        assertEquals(UwbFailure.STOPPED_BY_PEER, UwbFailure.fromReason(RangingResult.RANGING_FAILURE_REASON_STOPPED_BY_PEER))
        assertEquals(UwbFailure.STOPPED_BY_LOCAL, UwbFailure.fromReason(RangingResult.RANGING_FAILURE_REASON_STOPPED_BY_LOCAL))
        assertEquals(UwbFailure.SYSTEM_POLICY, UwbFailure.fromReason(RangingResult.RANGING_FAILURE_REASON_SYSTEM_POLICY))
        assertEquals(UwbFailure.UNKNOWN, UwbFailure.fromReason(42))
    }

    @Test
    fun `exceptions map to problems`() {
        assertEquals(UwbProblem.NO_HARDWARE, UwbProblem.of(UwbHardwareNotAvailableException("UWB Hardware is not available on this device.")))
        assertEquals(UwbProblem.SERVICE_UNAVAILABLE, UwbProblem.of(UwbServiceNotAvailableException("x")))
        assertEquals(UwbProblem.UWB_OFF, UwbProblem.of(IllegalStateException("Cannot start a ranging session when UWB is unavailable")))
        assertEquals(
            UwbProblem.ALREADY_RUNNING,
            UwbProblem.of(IllegalStateException("Ranging has already started. To initiate a new ranging session, create a new client session scope.")),
        )
        assertEquals(UwbProblem.BAD_PARAMETERS, UwbProblem.of(IllegalArgumentException("The selected UWB Config Id is not a valid id.")))
        assertEquals(UwbProblem.PERMISSION, UwbProblem.of(SecurityException("no UWB_RANGING")))
        assertEquals(UwbProblem.UNKNOWN, UwbProblem.of(UwbSystemCallbackException("x")))
        assertEquals(UwbProblem.UNKNOWN, UwbProblem.of(IllegalStateException(null as String?)))
    }

    @Test
    fun `both sides derive the same session`() {
        val controllerAddress = byteArrayOf(0xA1.toByte(), 0xB2.toByte())
        val controleeAddress = byteArrayOf(0xC3.toByte(), 0xD4.toByte())
        val controller = UwbSessionConfig.controller(UwbComplexChannel(9, 10), 4821, controleeAddress)
        val code = (UwbPairing.parsePairingCode("A1B2 0910 4821") as UwbPairing.Parsed.Ok).value
        val controlee = UwbSessionConfig.controlee(code)

        assertEquals(RangingParameters.CONFIG_UNICAST_DS_TWR, controller.uwbConfigType)
        assertEquals(controller.uwbConfigType, controlee.uwbConfigType)
        assertEquals(controller.sessionId, controlee.sessionId)
        assertArrayEquals(controller.sessionKeyInfo, controlee.sessionKeyInfo)
        assertEquals(8, controller.sessionKeyInfo!!.size)
        assertEquals(9, controlee.complexChannel!!.channel)
        assertEquals(10, controlee.complexChannel!!.preambleIndex)
        assertEquals(RangingParameters.RANGING_UPDATE_RATE_AUTOMATIC, controller.updateRateType)
        // 对端互为对方
        assertArrayEquals(controleeAddress, controller.peerDevices.single().address.address)
        assertArrayEquals(controllerAddress, controlee.peerDevices.single().address.address)
    }

    @Test
    fun `rate meter`() {
        val meter = RateMeter(windowNanos = 2_000_000_000L)
        assertNull(meter.hz(0L))
        for (i in 0..10) meter.add(i * 100_000_000L) // 10 Hz，1 秒
        assertEquals(10.0, meter.hz(1_000_000_000L)!!, 1e-9)
        // 断了 3 秒：窗口里没有读数了
        assertNull(meter.hz(4_000_000_000L))
        meter.add(5_000_000_000L)
        assertNull(meter.hz(5_000_000_000L))
        meter.reset()
        assertNull(meter.hz(5_000_000_000L))
    }

    @Test
    fun `number formats`() {
        assertEquals("1.86", UwbFormat.distance(1.856f))
        assertEquals("−0.03", UwbFormat.distance(-0.03f))
        assertEquals("0.00", UwbFormat.distance(-0.001f))
        assertNull(UwbFormat.distance(null))
        assertNull(UwbFormat.distance(Float.NaN))

        assertEquals("12°", UwbFormat.azimuth(12.4f))
        assertEquals("−8°", UwbFormat.azimuth(-7.6f))
        assertNull(UwbFormat.azimuth(Float.NaN))

        assertEquals("+4°", UwbFormat.elevation(4.2f))
        assertEquals("−3°", UwbFormat.elevation(-3f))
        assertEquals("0°", UwbFormat.elevation(-0.2f))
        assertNull(UwbFormat.elevation(null))

        assertEquals("9.6", UwbFormat.rate(9.58))
        assertEquals("10", UwbFormat.rate(10.2))
        assertNull(UwbFormat.rate(0.0))
        assertNull(UwbFormat.rate(null))

        assertEquals("0.3", UwbFormat.age(250_000_000L))
        assertEquals("12", UwbFormat.age(12_400_000_000L))
        assertNull(UwbFormat.age(4_000_000_000_000L))
        assertNull(UwbFormat.age(null))
    }

    @Test
    fun `uwb permission only exists from Android 12`() {
        assertEquals(emptyList<String>(), uwbRangingPermissions(30))
        assertEquals(listOf(Manifest.permission.UWB_RANGING), uwbRangingPermissions(31))
        assertTrue(AppPermission.UWB_RANGING.supportedInThisVersion)
        assertTrue(!AppPermission.UWB_RANGING.requiresLocationOn)
        // 没有可申请的权限（Android 11 及以下；单元测试里 SDK_INT 是 0）时不会被当成已授权
        assertEquals(
            PermissionStatus.NotRequested,
            PermissionLogic.resolve(AppPermission.UWB_RANGING, emptyMap(), false, RequestRecord()),
        )
    }
}
