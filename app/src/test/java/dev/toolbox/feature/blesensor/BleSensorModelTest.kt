package dev.toolbox.feature.blesensor

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.LEGACY_ADVERTISING_MAX_BYTES
import dev.toolbox.core.bleperipheral.encodeBleAdvertising
import dev.toolbox.core.bleperipheral.legacyAdvertisingSize
import dev.toolbox.core.bleperipheral.toByteArray
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.bleUuid16
import dev.toolbox.core.source.bluetooth.parseBleAdvertising
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleSensorModelTest {

    private val fullPayload = encodeBtHome(BtHomeReadings(255, 100, 1100.0, 120_000.0))

    private fun state(
        bluetoothLe: Boolean = true,
        hasPressure: Boolean = true,
        hasLight: Boolean = true,
        bluetoothOn: Boolean = true,
        running: Boolean = false,
        advertiser: AdvertiserState = AdvertiserState.Idle,
        server: ServerState = ServerState.Closed,
    ) = BleSensorUiState(bluetoothLe, hasPressure, hasLight, bluetoothOn, running, advertiser, server)

    @Test
    fun `connectable advertisement carries the service uuid and fits in 24 bytes`() {
        val spec = sensorAdvertisement(fullPayload, connectable = true)
        assertTrue(spec.connectable)
        assertEquals(listOf(bleUuid16(0x181AL)), spec.data.serviceUuids)
        assertEquals(bleUuid16(0xFCD2L), spec.data.serviceData.single().uuid)
        assertEquals(24, legacyAdvertisingSize(spec.data, connectable = true))
        assertTrue(legacyAdvertisingSize(spec.data, true) <= LEGACY_ADVERTISING_MAX_BYTES)
        // 空中的字节交给现有的解析器能认回来
        val parsed = parseBleAdvertising(encodeBleAdvertising(spec.data))!!
        assertEquals(spec.data.serviceUuids, parsed.serviceUuids)
        assertEquals(BleBytes(fullPayload), parsed.serviceData.single().data)
        assertEquals(decodeBtHome(fullPayload), decodeBtHome(parsed.serviceData.single().data.toByteArray()))
    }

    @Test
    fun `fallback advertisement is not connectable and only has BTHome`() {
        val spec = sensorAdvertisement(fullPayload, connectable = false)
        assertFalse(spec.connectable)
        assertTrue(spec.data.serviceUuids.isEmpty())
        assertEquals(17, legacyAdvertisingSize(spec.data, connectable = false))
    }

    @Test
    fun `panel goes through the reasons in order`() {
        assertEquals(BleSensorPanel.ABSENT, bleSensorPanel(state(bluetoothLe = false), true))
        assertEquals(BleSensorPanel.ABSENT, bleSensorPanel(state(hasPressure = false, hasLight = false), true))
        assertEquals(BleSensorPanel.PROMPT, bleSensorPanel(state(), false))
        assertEquals(BleSensorPanel.BLUETOOTH_OFF, bleSensorPanel(state(bluetoothOn = false), true))
        assertEquals(
            BleSensorPanel.NO_ADVERTISER,
            bleSensorPanel(state(advertiser = AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED, 5)), true),
        )
        assertEquals(BleSensorPanel.MAIN, bleSensorPanel(state(hasPressure = false), true))
    }

    @Test
    fun `chip follows the session`() {
        assertEquals(BleSensorChip.IDLE, bleSensorChip(state()))
        assertEquals(BleSensorChip.STARTING, bleSensorChip(state(running = true, server = ServerState.Opening)))
        assertEquals(BleSensorChip.STARTING, bleSensorChip(state(running = true, advertiser = AdvertiserState.Starting)))
        assertEquals(BleSensorChip.ADVERTISING, bleSensorChip(state(running = true, advertiser = AdvertiserState.Advertising(0, -7))))
        assertEquals(BleSensorChip.PAUSED, bleSensorChip(state(running = true, advertiser = AdvertiserState.Paused)))
        assertEquals(BleSensorChip.FAILED, bleSensorChip(state(advertiser = AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2))))
    }

    @Test
    fun `status line is read out on changes but only the reader count while the update count ticks`() {
        assertEquals(BleSensorStatusLive.READERS, bleSensorStatusLive(BleSensorChip.ADVERTISING))
        assertEquals(BleSensorStatusLive.WHOLE, bleSensorStatusLive(BleSensorChip.IDLE))
        assertEquals(BleSensorStatusLive.WHOLE, bleSensorStatusLive(BleSensorChip.STARTING))
        assertEquals(BleSensorStatusLive.WHOLE, bleSensorStatusLive(BleSensorChip.PAUSED))
        assertEquals(BleSensorStatusLive.WHOLE, bleSensorStatusLive(BleSensorChip.FAILED))
    }

    @Test
    fun `toggle is enabled to stop or when everything is ready`() {
        assertTrue(bleSensorToggleEnabled(state(), true))
        assertFalse(bleSensorToggleEnabled(state(), false))
        assertFalse(bleSensorToggleEnabled(state(bluetoothOn = false), true))
        assertFalse(bleSensorToggleEnabled(state(advertiser = AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED, 5)), true))
        assertTrue(bleSensorToggleEnabled(state(running = true), false))
    }

    @Test
    fun `hero reading is lux without a barometer`() {
        assertTrue(state().heroIsPressure)
        assertFalse(state(hasPressure = false).heroIsPressure)
    }

    @Test
    fun `payload previews the current readings until something is sent`() {
        val idle = state().copy(pressureHpa = 1013.25, lux = 320.0, batteryPercent = 86)
        assertEquals("40 00 00 01 56 04 CD 8B 01 05 00 7D 00", idle.payload.hex())
        val sent = BleBytes(fullPayload)
        assertEquals(sent, idle.copy(sentPayload = sent).payload)
    }

    @Test
    fun `readers only come from an open server`() {
        assertEquals(listOf("A"), state(server = ServerState.Open(listOf("A"))).readers)
        assertTrue(state(server = ServerState.Failed).readers.isEmpty())
        assertTrue(state(server = ServerState.Failed).serverFailed)
    }

    @Test
    fun `formatting`() {
        assertEquals("1013.3", formatPressure(1013.25))
        assertEquals("1008.8", formatPressure(1008.83))
        assertNull(formatPressure(null))
        assertNull(formatPressure(Double.NaN))
        assertEquals("320", formatLux(320.4))
        assertEquals("0", formatLux(0.2))
        assertNull(formatLux(null))
        assertEquals(
            "…3A:9F、…11:C0",
            formatReaders(listOf("4c:11:ae:02:3a:9f", "D8:3B:BF:6E:11:C0"), "、") { "…$it" },
        )
    }
}
