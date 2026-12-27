package dev.toolbox.core.bleperipheral

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleManufacturerData
import dev.toolbox.core.source.bluetooth.BleServiceData
import dev.toolbox.core.source.bluetooth.EDDYSTONE_UUID
import dev.toolbox.core.source.bluetooth.bleUuid16
import dev.toolbox.core.source.bluetooth.parseBleAdvertising
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvertiseModelTest {

    private fun bytes(vararg values: Int) = BleBytes(ByteArray(values.size) { values[it].toByte() })

    private val iBeacon = BleAdData(manufacturerData = listOf(BleManufacturerData(0x004C, BleBytes(ByteArray(23)))))
    private val eddystone = BleAdData(
        serviceUuids = listOf(EDDYSTONE_UUID),
        serviceData = listOf(BleServiceData(EDDYSTONE_UUID, BleBytes(ByteArray(20)))),
    )

    private fun custom(n: Int) = BleAdData(manufacturerData = listOf(BleManufacturerData(0xFFFF, BleBytes(ByteArray(n)))))

    @Test
    fun `legacy size of the beacon formats matches the system count`() {
        assertEquals(27, legacyAdvertisingSize(iBeacon, connectable = false))
        assertEquals(28, legacyAdvertisingSize(eddystone, connectable = false))
        assertEquals(30, legacyAdvertisingSize(iBeacon, connectable = true))
        assertEquals(31, legacyAdvertisingSize(eddystone, connectable = true))
    }

    @Test
    fun `custom manufacturer data fits up to 27 bytes`() {
        assertEquals(31, legacyAdvertisingSize(custom(27), connectable = false))
        assertEquals(32, legacyAdvertisingSize(custom(28), connectable = false))
    }

    @Test
    fun `uuids of the same width share one list and 128-bit ones take 16 bytes each`() {
        val long1 = "6f1c2a4e-90b3-4d57-a2e8-5b27b7d9f065"
        val long2 = "0c7d19e2-b4f3-4a11-8e2f-5a3e91c7d20b"
        val ad = BleAdData(serviceUuids = listOf(bleUuid16(0x181A), bleUuid16(0xFEAA), long1, long2, bleUuid16(0x12345678)))
        // 16 位：2 + 2×2；32 位：2 + 4；128 位：2 + 2×16
        assertEquals(6 + 6 + 34, legacyAdvertisingSize(ad, connectable = false))
        assertEquals(2, advertisedUuidWidth(bleUuid16(0x181A)))
        assertEquals(4, advertisedUuidWidth(bleUuid16(0x12345678)))
        assertEquals(16, advertisedUuidWidth(long1))
    }

    @Test
    fun `encoding starts with the manufacturer segment for an iBeacon`() {
        val out = encodeBleAdvertising(iBeacon)
        assertEquals(27, out.size)
        assertArrayEquals(byteArrayOf(0x1A, 0xFF.toByte(), 0x4C, 0x00), out.copyOfRange(0, 4))
    }

    @Test
    fun `encoding starts with the 16-bit uuid list for Eddystone`() {
        val out = encodeBleAdvertising(eddystone)
        assertEquals(28, out.size)
        assertArrayEquals(byteArrayOf(0x03, 0x03, 0xAA.toByte(), 0xFE.toByte()), out.copyOfRange(0, 4))
        // 后面是服务数据：长度 0x17、类型 0x16、UUID 小端
        assertArrayEquals(byteArrayOf(0x17, 0x16, 0xAA.toByte(), 0xFE.toByte()), out.copyOfRange(4, 8))
    }

    @Test
    fun `encoding and the existing parser are inverses`() {
        val long = "6f1c2a4e-90b3-4d57-a2e8-5b27b7d9f065"
        val samples = listOf(
            BleAdData(manufacturerData = listOf(BleManufacturerData(0x004C, bytes(0x02, 0x15, 1, 2, 3)))),
            eddystone.copy(serviceData = listOf(BleServiceData(EDDYSTONE_UUID, bytes(0x00, 0xEE, 1, 2, 3)))),
            BleAdData(manufacturerData = listOf(BleManufacturerData(0xFFFF, bytes(0x3A, 0x9F, 0x11, 0xC0)))),
            BleAdData(
                serviceUuids = listOf(bleUuid16(0x181A), long),
                serviceData = listOf(BleServiceData(bleUuid16(0xFCD2), bytes(0x40, 0x00, 0x01)), BleServiceData(long, bytes(9))),
                manufacturerData = listOf(BleManufacturerData(0x0059, bytes(1, 2))),
            ),
        )
        for (ad in samples) {
            val parsed = parseBleAdvertising(encodeBleAdvertising(ad))!!
            assertEquals(ad.serviceUuids, parsed.serviceUuids)
            assertEquals(ad.serviceData, parsed.serviceData)
            assertEquals(ad.manufacturerData, parsed.manufacturerData)
        }
    }

    @Test
    fun `128-bit uuids go on air in little-endian order`() {
        val ad = BleAdData(serviceUuids = listOf("00112233-4455-6677-8899-aabbccddeeff"))
        val out = encodeBleAdvertising(ad)
        assertEquals(18, out.size)
        assertEquals(0x07, out[1].toInt())
        assertEquals(0xFF.toByte(), out[2])
        assertEquals(0x00.toByte(), out[17])
    }

    @Test
    fun `failure codes map to reasons`() {
        assertEquals(AdvertiseFailure.TOO_LARGE, advertiseFailureOf(1))
        assertEquals(AdvertiseFailure.TOO_MANY, advertiseFailureOf(2))
        assertEquals(AdvertiseFailure.INTERNAL, advertiseFailureOf(3))
        assertEquals(AdvertiseFailure.INTERNAL, advertiseFailureOf(4))
        assertEquals(AdvertiseFailure.UNSUPPORTED, advertiseFailureOf(5))
        assertEquals(AdvertiseFailure.INTERNAL, advertiseFailureOf(42))
    }

    @Test
    fun `interval and power steps carry the system values`() {
        assertEquals(listOf(1600, 400, 160), AdvertiseInterval.entries.map { it.units })
        assertEquals(listOf(1000, 250, 100), AdvertiseInterval.entries.map { it.millis })
        assertEquals(listOf(-21, -15, -7, 1), AdvertiseTxPower.entries.map { it.dbm })
    }

    @Test
    fun `only starting and advertising count as active`() {
        assertTrue(AdvertiserState.Starting.isActive)
        assertTrue(AdvertiserState.Advertising(0, -7).isActive)
        assertFalse(AdvertiserState.Idle.isActive)
        assertFalse(AdvertiserState.Paused.isActive)
        assertFalse(AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2).isActive)
    }

    // ── 回调 → 状态 ──

    private val started = AdvertiseTrack().begin()

    @Test
    fun `begin hands out a new generation and starts`() {
        val first = AdvertiseTrack().begin()
        assertEquals(AdvertiserState.Starting, first.state)
        assertNotEquals(first.generation, first.end(AdvertiserState.Idle).begin().generation)
    }

    @Test
    fun `successful start advertises with the chip power`() {
        val next = started.on(AdvertiseEvent.Started(started.generation, ADVERTISE_STATUS_SUCCESS, -9), nowMillis = 1234)
        assertEquals(AdvertiserState.Advertising(1234, -9), next.state)
        assertEquals(-9, next.txPowerDbm)
        assertEquals(started.generation, next.generation)
    }

    @Test
    fun `failed start reports the reason and code, then drops later callbacks`() {
        val expected = mapOf(
            1 to AdvertiseFailure.TOO_LARGE,
            2 to AdvertiseFailure.TOO_MANY,
            3 to AdvertiseFailure.INTERNAL,
            4 to AdvertiseFailure.INTERNAL,
            5 to AdvertiseFailure.UNSUPPORTED,
        )
        for ((code, reason) in expected) {
            val failed = started.on(AdvertiseEvent.Started(started.generation, code, 0), nowMillis = 0)
            assertEquals(AdvertiserState.Failed(reason, code), failed.state)
            // 失败以后这一组作废，迟到的回调不再改状态
            assertSame(failed, failed.on(AdvertiseEvent.Enabled(started.generation, enable = true, ADVERTISE_STATUS_SUCCESS), 9))
        }
    }

    @Test
    fun `system disabling or stopping the set pauses it`() {
        val advertising = started.on(AdvertiseEvent.Started(started.generation, ADVERTISE_STATUS_SUCCESS, -7), 0)
        val disabled = advertising.on(AdvertiseEvent.Enabled(advertising.generation, enable = false, ADVERTISE_STATUS_SUCCESS), 5)
        assertEquals(AdvertiserState.Paused, disabled.state)
        val stopped = advertising.on(AdvertiseEvent.Stopped(advertising.generation), 5)
        assertEquals(AdvertiserState.Paused, stopped.state)
        // 收回以后的回调属于作废的一组
        assertSame(stopped, stopped.on(AdvertiseEvent.Enabled(advertising.generation, enable = true, ADVERTISE_STATUS_SUCCESS), 9))
    }

    @Test
    fun `re-enabling after a pause advertises again with the remembered power`() {
        val advertising = started.on(AdvertiseEvent.Started(started.generation, ADVERTISE_STATUS_SUCCESS, -15), 0)
        val paused = advertising.on(AdvertiseEvent.Enabled(advertising.generation, enable = false, ADVERTISE_STATUS_SUCCESS), 5)
        val resumed = paused.on(AdvertiseEvent.Enabled(paused.generation, enable = true, ADVERTISE_STATUS_SUCCESS), 8)
        assertEquals(AdvertiserState.Advertising(8, -15), resumed.state)
    }

    @Test
    fun `enabled while already advertising keeps the start time`() {
        val advertising = started.on(AdvertiseEvent.Started(started.generation, ADVERTISE_STATUS_SUCCESS, -7), 100)
        val again = advertising.on(AdvertiseEvent.Enabled(advertising.generation, enable = true, ADVERTISE_STATUS_SUCCESS), 900)
        assertEquals(AdvertiserState.Advertising(100, -7), again.state)
    }

    @Test
    fun `failed enable callbacks change nothing`() {
        val advertising = started.on(AdvertiseEvent.Started(started.generation, ADVERTISE_STATUS_SUCCESS, -7), 0)
        assertSame(advertising, advertising.on(AdvertiseEvent.Enabled(advertising.generation, enable = false, 4), 5))
    }

    @Test
    fun `callbacks from an older generation are ignored`() {
        val old = started
        val restarted = old.end(AdvertiserState.Idle).begin()
        assertFalse(restarted.isCurrent(AdvertiseEvent.Started(old.generation, ADVERTISE_STATUS_SUCCESS, 1)))
        assertSame(restarted, restarted.on(AdvertiseEvent.Started(old.generation, ADVERTISE_STATUS_SUCCESS, 1), 5))
        assertSame(restarted, restarted.on(AdvertiseEvent.Stopped(old.generation), 5))
        // 本应用停掉以后，系统补来的「已收回」不会把「未开始」改成「系统停了」
        val stopped = old.end(AdvertiserState.Idle)
        assertEquals(AdvertiserState.Idle, stopped.on(AdvertiseEvent.Stopped(old.generation), 5).state)
    }

    @Test
    fun `byte copy keeps every byte`() {
        assertArrayEquals(byteArrayOf(0x00, 0x7F, 0x80.toByte(), 0xFF.toByte()), bytes(0x00, 0x7F, 0x80, 0xFF).toByteArray())
    }

    @Test
    fun `content that does not fit moves to the scan response, then gets dropped`() {
        val one = packAdvertising(iBeacon, connectable = true)
        assertEquals(iBeacon, one.data)
        assertTrue(one.response.isEmpty)
        val both = packAdvertising(BleAdData(serviceUuids = eddystone.serviceUuids, manufacturerData = iBeacon.manufacturerData, serviceData = eddystone.serviceData), connectable = true)
        assertEquals(iBeacon.manufacturerData, both.data.manufacturerData)
        assertEquals(eddystone.serviceData, both.response.serviceData)
        assertEquals(0, both.dropped)
        assertTrue(legacyAdvertisingSize(both.data, connectable = true) <= LEGACY_ADVERTISING_MAX_BYTES)
        assertTrue(legacyAdvertisingSize(both.response, connectable = false) <= LEGACY_ADVERTISING_MAX_BYTES)
        // 第二包留给手机名称时放不下的就丢掉
        val named = packAdvertising(BleAdData(manufacturerData = iBeacon.manufacturerData, serviceData = eddystone.serviceData), connectable = true, includeName = true)
        assertTrue(named.response.isEmpty)
        assertEquals(1, named.dropped)
    }
}
