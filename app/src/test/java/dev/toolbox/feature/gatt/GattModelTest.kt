package dev.toolbox.feature.gatt

import dev.toolbox.core.gatt.GattCharacteristicInfo
import dev.toolbox.core.gatt.GattConnectionState
import dev.toolbox.core.gatt.GattServiceInfo
import dev.toolbox.core.gatt.GattStatusException
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.permission.nearbyConnectPermissions
import dev.toolbox.core.permission.nearbyDevicesPermissions
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.feature.blescan.stableSignalOrder
import dev.toolbox.ui.haptics.HapticKind
import java.io.IOException
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GattModelTest {
    private val custom = UUID.fromString("ebe0ccb0-7a0a-4b0c-8a1a-6ff2997da3a6")

    @Test fun namesShortIdsAndVendorUuids() {
        val battery = attrName(uuid16(0x180F), AttrKind.SERVICE)
        assertEquals("0x180F", battery.id)
        assertFalse(battery.custom)
        assertTrue(battery.title != null)
        val vendor = attrName(custom, AttrKind.SERVICE)
        assertTrue(vendor.custom)
        assertNull(vendor.title)
        assertEquals("EBE0CCB0-7A0A-4B0C-8A1A-6FF2997DA3A6", vendor.id)
        // SIG 基础 UUID 上、表里没有的短号：不算厂商自定义
        val unknown = attrName(uuid16(0xFFF0), AttrKind.CHARACTERISTIC)
        assertFalse(unknown.custom)
        assertEquals("0xFFF0", unknown.id)
    }

    @Test fun propertiesInDisplayOrder() {
        val info = GattCharacteristicInfo(custom, 0x02 or 0x04 or 0x08 or 0x10 or 0x20, emptyList())
        assertEquals(CharProp.entries.toList(), charProps(info))
        assertEquals(emptyList<CharProp>(), charProps(GattCharacteristicInfo(custom, 0x01, emptyList())))
        assertEquals(listOf(true, false), writeTypes(info))
        assertEquals(listOf(false), writeTypes(GattCharacteristicInfo(custom, 0x04, emptyList())))
    }

    private fun service(uuid: Int, chars: Int) =
        GattServiceInfo(uuid16(uuid), true, List(chars) { GattCharacteristicInfo(uuid16(0x2A00 + it), 0x02, emptyList()) })

    @Test fun treeFlattensOnlyExpandedServices() {
        val services = listOf(service(0x1800, 2), service(0x180F, 1))
        val rows = treeRows(services, setOf(1))
        assertEquals(listOf("s0", "s1", "c1.0"), rows.map { it.key })
        val all = treeRows(services, setOf(0, 1))
        assertEquals(5, all.size)
        assertEquals(CharKey(0, 1), (all[2] as TreeRow.Characteristic).charKey)
        assertEquals(all.size, all.map { it.key }.toSet().size)
        assertEquals(setOf(0, 1), defaultExpanded(services))
        assertEquals(emptySet<Int>(), defaultExpanded(List(5) { service(0x1800 + it, 6) }))
    }

    @Test fun valueViewsParseKnownAndFallBackToHex() {
        val battery = valueView(uuid16(0x2A19), byteArrayOf(87))
        assertEquals("87", battery.primary)
        assertEquals("%", battery.unit)
        assertEquals("87 %", shortValue(battery, byteArrayOf(87)))
        // 温度 −5.25 °C：负号写成「−」
        val raw = (-525).let { byteArrayOf((it and 0xff).toByte(), (it shr 8).toByte()) }
        val temp = valueView(uuid16(0x2A6E), raw)
        assertEquals("−5.25", temp.primary)
        assertTrue(temp.raw.any { it.label == "sint16" && it.value == "−525" })
        val unknown = valueView(custom, byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10))
        assertNull(unknown.parsed)
        assertEquals("01 02 03 04 05 06 07 08 …", unknown.primary)
        assertEquals("01 02 03 04 …", shortValue(unknown, byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)))
        assertEquals("", valueView(custom, byteArrayOf()).primary)
        // 文字里的短横不是负号
        assertEquals("TH-03", displayNumber("TH-03"))
        assertEquals("-x", displayNumber("-x"))
        assertEquals("−0.5", displayNumber("-0.5"))
    }

    @Test fun hexInputAcceptsSeparatorsAndPrefixes() {
        val ok = parseHex("01 a0:FF,0x10-0X2b") as WriteCheck.Ok
        assertArrayEquals(byteArrayOf(0x01, 0xA0.toByte(), 0xFF.toByte(), 0x10, 0x2B), ok.bytes)
        assertEquals(WriteCheck.BadChar("G"), parseHex("0G"))
        assertEquals(WriteCheck.BadChar("温"), parseHex("01 温"))
        assertEquals(WriteCheck.OddDigits, parseHex("ABC"))
        assertEquals(WriteCheck.Empty, parseHex("  , "))
    }

    @Test fun writeLengthDependsOnMtuAndType() {
        val twentyOne = List(21) { "AA" }.joinToString(" ")
        // 默认 MTU 23：无应答写一次最多 20 字节
        assertEquals(WriteCheck.TooLong(21, 20, mtuLimited = true), checkWrite(twentyOne, WriteFormat.HEX, 23, withResponse = false))
        val split = checkWrite(twentyOne, WriteFormat.HEX, 23, withResponse = true) as WriteCheck.Ok
        assertTrue(split.split)
        val fits = checkWrite(twentyOne, WriteFormat.HEX, 247, withResponse = false) as WriteCheck.Ok
        assertFalse(fits.split)
        val big = "A".repeat(513)
        assertEquals(WriteCheck.TooLong(513, 512, mtuLimited = false), checkWrite(big, WriteFormat.TEXT, 517, withResponse = true))
        assertEquals(512, singlePacketBytes(517))
        val text = checkWrite("温度", WriteFormat.TEXT, 23, withResponse = true) as WriteCheck.Ok
        assertEquals(6, text.bytes.size)
        assertEquals(WriteCheck.Empty, checkWrite("", WriteFormat.TEXT, 23, true))
    }

    @Test fun operationFailuresAreClassified() {
        assertEquals(OpFailure.NEEDS_PAIRING, opError(GattStatusException(5), true).kind)
        assertEquals(OpFailure.NEEDS_PAIRING, opError(GattStatusException(15), true).kind)
        assertEquals(OpError(OpFailure.NOT_AUTHORIZED, 8), opError(GattStatusException(8), true))
        assertEquals(OpFailure.READ_NOT_PERMITTED, opError(GattStatusException(2), true).kind)
        assertEquals(OpError(OpFailure.STATUS, 133), opError(GattStatusException(133), true))
        assertEquals(OpFailure.NO_PERMISSION, opError(SecurityException(), true).kind)
        assertEquals(OpFailure.DISCONNECTED, opError(IOException("蓝牙连接不可用"), false).kind)
        assertEquals(OpError(OpFailure.OTHER, detail = "找不到唯一匹配的特征"), opError(IOException("找不到唯一匹配的特征"), true))
        assertEquals(OpFailure.TIMEOUT, opError(timeout(), false).kind)
    }

    private fun timeout(): TimeoutCancellationException = runBlocking {
        try {
            withTimeout(1) { delay(1000) }
            error("没有超时")
        } catch (e: TimeoutCancellationException) {
            e
        }
    }

    @Test fun linkDropsMapHciReasons() {
        assertEquals(DropKind.REMOTE, linkLost(GattConnectionState.Disconnected(19, "x")).kind)
        assertEquals(DropKind.REMOTE, linkLost(GattConnectionState.Disconnected(0, "x")).kind)
        assertEquals(LinkDrop(DropKind.OUT_OF_RANGE, 8), linkLost(GattConnectionState.Disconnected(8, "x")))
        assertEquals(LinkDrop(DropKind.SYSTEM, 133), dropForStatus(133))
        assertEquals(DropKind.NOT_ESTABLISHED, dropForStatus(0x3e).kind)
        assertEquals(LinkDrop(DropKind.OTHER, detail = "外设服务已变更，请重新连接"), linkLost(GattConnectionState.Disconnected(null, "外设服务已变更，请重新连接")))
        assertEquals(LinkDrop(DropKind.TIMEOUT), connectFailure(timeout(), GattConnectionState.Disconnected(null, "请求超时")))
        assertEquals(LinkDrop(DropKind.SYSTEM, 133), connectFailure(IOException("x"), GattConnectionState.Disconnected(133, "x")))
        assertEquals(LinkDrop(DropKind.OTHER, detail = "设备不支持蓝牙"), connectFailure(IOException("设备不支持蓝牙"), GattConnectionState.Disconnected(null, null)))
    }

    @Test fun logKeepsNewestFirstAndEstimatesInterval() {
        var log = emptyList<LogEntry>()
        for (i in 0 until 40) log = appendLog(log, LogEntry(i.toLong(), 1000L * i * 2, byteArrayOf(i.toByte())))
        assertEquals(LOG_KEEP, log.size)
        assertEquals(39L, log.first().id)
        assertEquals(2000L, notifyIntervalMillis(log))
        assertNull(notifyIntervalMillis(log.take(2)))
        assertEquals("2.0", secondsText(2000))
        assertEquals("0.05", secondsText(50))
    }

    @Test fun clockAndSigned() {
        assertEquals("14:03:07", clockText(14 * 3_600_000L + 3 * 60_000L + 7_000L, zone = ZoneOffset.UTC))
        assertEquals("00:00:01.250", clockText(1250, millis = true, zone = ZoneOffset.UTC))
        assertEquals("−61", signed(-61))
        assertEquals("5", signed(5))
    }

    @Test fun pickListOnlyConnectableStrongestFirst() {
        fun d(addr: String, rssi: Float, connectable: Boolean) = BleDevice(addr, null, rssi, connectable, 0L)
        val devices = listOf(d("00:00:00:00:00:01", -80f, true), d("00:00:00:00:00:02", -50f, false), d("00:00:00:00:00:03", -60.4f, true))
        val (rows, capped) = pickRows(devices)
        assertEquals(listOf("00:03", "00:01"), rows.map { it.tail })
        assertEquals(-60, rows.first().rssiDbm)
        assertFalse(capped)
        assertTrue(pickRows(devices, limit = 1).second)
    }

    @Test fun pickListKeepsItsOrderThroughSmallWobbles() {
        fun d(addr: String, rssi: Float) = BleDevice(addr, null, rssi, true, 0L)
        var order = stableSignalOrder(emptyList(), listOf(d("A", -60f), d("B", -62f)))
        assertEquals(listOf("A", "B"), pickRows(listOf(d("A", -60f), d("B", -62f)), signalOrder = order).first.map { it.address })
        // B 比 A 强了 3 dB：位置不动，行上写真实的 −58
        val wobble = listOf(d("A", -61f), d("B", -58f))
        order = stableSignalOrder(order, wobble)
        val (rows, _) = pickRows(wobble, signalOrder = order)
        assertEquals(listOf("A", "B"), rows.map { it.address })
        assertEquals(listOf(-61, -58), rows.map { it.rssiDbm })
        // B 比 A 强 7 dB：换到前面
        val moved = listOf(d("A", -61f), d("B", -54f))
        order = stableSignalOrder(order, moved)
        assertEquals(listOf("B", "A"), pickRows(moved, signalOrder = order).first.map { it.address })
    }

    @Test fun serviceGroupsCarryCollapsedCharacteristics() {
        val services = listOf(service(0x180F, 1), service(0x181A, 2))
        val groups = serviceGroups(services, setOf(1))
        assertEquals(listOf(false, true), groups.map { it.service.expanded })
        // 收起的服务也带着它的特征（收起的动画要用），键和摊平的行一样
        assertEquals(listOf(1, 2), groups.map { it.characteristics.size })
        assertEquals(treeRows(services, setOf(1)).map { it.key }, listOf("s0", "s1", "c1.0", "c1.1"))
        val allKeys = groups.flatMap { g -> listOf(g.service.key) + g.characteristics.map { it.key } }
        assertEquals(allKeys.size, allKeys.toSet().size)
    }

    @Test fun permissionListsPerSdk() {
        assertEquals(listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"), nearbyConnectPermissions(31))
        // Android 10、11：连接不是运行时权限，扫描和蓝牙扫描页一样要精确位置
        assertEquals(nearbyDevicesPermissions(30), nearbyConnectPermissions(30))
        assertEquals(listOf("android.permission.BLUETOOTH_SCAN"), nearbyDevicesPermissions(31))
    }

    @Test
    fun `link haptic confirms a connection and rejects only drops the user did not ask for`() {
        assertEquals(HapticKind.CONFIRM, linkHaptic(LinkPhase.DISCOVERING, LinkPhase.CONNECTED, null))
        assertNull(linkHaptic(LinkPhase.IDLE, LinkPhase.CONNECTING, null))
        assertNull(linkHaptic(LinkPhase.CONNECTING, LinkPhase.DISCOVERING, null))
        assertNull(linkHaptic(LinkPhase.CONNECTED, LinkPhase.CONNECTED, null))

        assertEquals(HapticKind.REJECT, linkHaptic(LinkPhase.CONNECTING, LinkPhase.FAILED, LinkDrop(DropKind.TIMEOUT)))
        assertEquals(HapticKind.REJECT, linkHaptic(LinkPhase.CONNECTED, LinkPhase.DISCONNECTED, LinkDrop(DropKind.REMOTE)))
        assertEquals(HapticKind.REJECT, linkHaptic(LinkPhase.CONNECTED, LinkPhase.DISCONNECTED, LinkDrop(DropKind.OUT_OF_RANGE)))
        // 用户自己断开、退到后台被断开：不振
        assertNull(linkHaptic(LinkPhase.CONNECTED, LinkPhase.DISCONNECTED, LinkDrop(DropKind.USER)))
        assertNull(linkHaptic(LinkPhase.CONNECTING, LinkPhase.FAILED, LinkDrop(DropKind.USER)))
        assertNull(linkHaptic(LinkPhase.CONNECTED, LinkPhase.DISCONNECTED, LinkDrop(DropKind.BACKGROUND)))
        assertNull(linkHaptic(LinkPhase.CONNECTED, LinkPhase.IDLE, null))
    }
}
