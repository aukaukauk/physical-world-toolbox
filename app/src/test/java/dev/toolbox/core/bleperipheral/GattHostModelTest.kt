package dev.toolbox.core.bleperipheral

import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.source.bluetooth.BleBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GattHostModelTest {
    private fun bytes(vararg values: Int) = BleBytes(ByteArray(values.size) { values[it].toByte() })

    private val key = HostKey(0, 0)
    private val locked = HostKey(0, 1)
    private val services = listOf(
        HostService(
            uuid16(0xFFF0),
            listOf(
                HostCharacteristic(uuid16(0xFFF1), read = true, write = true, notify = true, value = bytes(1, 2, 3)),
                HostCharacteristic(uuid16(0xFFF2), read = false, write = false, notify = false),
            ),
        ),
    )

    @Test
    fun `long reads come in pieces and count once`() {
        val t = GattHostTable(services)
        assertEquals(HostReply(AttStatus.SUCCESS, bytes(1, 2, 3)), t.read("A", key, 0))
        assertEquals(bytes(3), t.read("A", key, 2).value)
        assertEquals(bytes(), t.read("A", key, 3).value)
        assertEquals(AttStatus.INVALID_OFFSET, t.read("A", key, 4).status)
        assertEquals(1, t.stats.reads)
        assertEquals(AttStatus.READ_NOT_PERMITTED, t.read("A", locked, 0).status)
        assertEquals(AttStatus.READ_NOT_PERMITTED, t.read("A", null, 0).status)
    }

    @Test
    fun `writes change the value and are reported`() {
        val t = GattHostTable(services)
        assertEquals(AttStatus.SUCCESS, t.write("A", key, bytes(9), 0, isPrepared = false).status)
        assertEquals(bytes(9), t.value(key))
        assertEquals(mapOf(key to bytes(9)), t.stats.written)
        assertEquals(AttStatus.WRITE_NOT_PERMITTED, t.write("A", locked, bytes(9), 0, isPrepared = false).status)
        assertEquals(AttStatus.INVALID_LENGTH, t.write("A", key, BleBytes(ByteArray(513)), 0, isPrepared = false).status)
    }

    @Test
    fun `prepared writes only land when executed`() {
        val t = GattHostTable(services)
        assertEquals(bytes(1, 1), t.write("A", key, bytes(1, 1), 0, isPrepared = true).value)
        t.write("A", key, bytes(2, 2), 2, isPrepared = true)
        assertEquals(bytes(1, 2, 3), t.value(key))
        t.execute("A", commit = true)
        assertEquals(bytes(1, 1, 2, 2), t.value(key))
        assertEquals(1, t.stats.writes)
        t.write("A", key, bytes(5), 0, isPrepared = true)
        t.execute("A", commit = false)
        assertEquals(bytes(1, 1, 2, 2), t.value(key))
        // 中间缺一段
        t.write("A", key, bytes(5), 3, isPrepared = true)
        assertEquals(AttStatus.INVALID_OFFSET, t.execute("A", commit = true).status)
    }

    @Test
    fun `only subscribers get notified`() {
        val t = GattHostTable(services)
        assertTrue(t.set(key, bytes(7), notify = true).isEmpty())
        assertEquals(AttStatus.SUCCESS, t.subscribe("A", key, bytes(1, 0)).status)
        assertEquals(bytes(1, 0), t.subscription("A", key, 0).value)
        assertEquals(bytes(0, 0), t.subscription("B", key, 0).value)
        assertEquals(listOf(HostNotification("A", key, bytes(8))), t.set(key, bytes(8), notify = true))
        assertTrue(t.set(key, bytes(9), notify = false).isEmpty())
        assertEquals(AttStatus.REQUEST_NOT_SUPPORTED, t.subscribe("A", key, bytes(2, 0)).status)
        assertEquals(AttStatus.WRITE_NOT_PERMITTED, t.subscribe("A", locked, bytes(1, 0)).status)
        t.disconnected("A")
        assertFalse(t.isSubscribed("A", key))
    }

    @Test
    fun `devices connected before opening count only when they ask for something`() {
        val g = HostGuests<String>(known = setOf("W"))
        // 手表：问系统就知道连着。键盘：问不到，server 一开才报上来
        assertTrue(g.wasHere("W"))
        assertTrue(g.wasHere("K"))
        g.opened()
        assertTrue(g.wasHere("K"))
        assertFalse(g.wasHere("A"))
        val t = GattHostTable(services)
        assertEquals(0, t.stats.devices)
        t.connected("A")
        assertEquals(1, t.stats.devices)
        t.read("W", key, 0)
        assertEquals(2, t.stats.devices)
        t.disconnected("A")
        assertEquals(1, t.stats.devices)
        assertEquals(key, t.find(uuid16(0xFFF0), uuid16(0xFFF1)))
        assertNull(t.find(uuid16(0xFFF0), uuid16(0x2A19)))
    }

    @Test
    fun `one notification in flight per device, the newest value waits`() {
        val q = NotifyQueue(timeoutMillis = 2_000)
        fun item(v: Int, to: String = "A") = HostNotification(to, key, bytes(v))
        assertEquals(item(1), q.offer(item(1), 0))
        assertNull(q.offer(item(2), 10))
        assertNull(q.offer(item(3), 20))
        assertEquals(item(1, "B"), q.offer(item(1, "B"), 20))
        assertEquals(item(3), q.sent("A", 30))
        assertNull(q.sent("A", 40))
        // 系统一直不回话：两秒以后照发
        assertEquals(item(4), q.offer(item(4), 50))
        assertNull(q.offer(item(5), 100))
        assertEquals(item(6), q.offer(item(6), 2_100))
        q.drop("A")
        assertNull(q.sent("A", 2_200))
    }

    // ── 停的时候断开谁 ──

    /** server 已经开好的一轮。 */
    private fun guests(known: Set<String> = emptySet()) = HostGuests<String>(known).apply { opened() }

    @Test
    fun `devices connected before opening are never cut, even after they read a value`() {
        val t = GattHostTable(services)
        val g = guests(known = setOf("W"))
        // 手表：开之前就连着，来读过值，中途断开又连上
        assertFalse(g.arrived("W", "watch"))
        t.read("W", key, 0)
        assertEquals(1, t.stats.devices)
        assertFalse(g.left("W"))
        assertFalse(g.arrived("W", "watch"))
        assertTrue(g.arrived("A", "phone"))
        // 同一台再报一次，不用再占
        assertFalse(g.arrived("A", "phone"))
        assertEquals(listOf("phone"), g.leave())
    }

    @Test
    fun `devices reported while the server is still opening were there before`() {
        val g = HostGuests<String>()
        // 键盘：开之前问系统问不到，server 一开就报连着
        assertFalse(g.arrived("K", "keyboard"))
        g.opened()
        assertTrue(g.arrived("A", "phone"))
        // 断开又连上也还是它
        assertFalse(g.left("K"))
        assertFalse(g.arrived("K", "keyboard"))
        assertEquals(listOf("phone"), g.leave())
    }

    @Test
    fun `the server may close only after every guest has left`() {
        val g = guests()
        g.arrived("A", "a")
        g.arrived("B", "b")
        g.arrived("C", "c")
        assertTrue(g.left("C"))
        assertEquals(listOf("a", "b"), g.leave())
        assertFalse(g.gone)
        assertTrue(g.left("A"))
        // 别的设备断开不算
        assertFalse(g.left("W"))
        assertFalse(g.gone)
        assertTrue(g.left("B"))
        assertTrue(g.gone)
        // 同一次断开系统可能再报一遍
        assertFalse(g.left("B"))
    }

    @Test
    fun `without guests the server closes at once, but not while it is still open`() {
        val g = guests()
        g.arrived("A", "a")
        g.left("A")
        assertFalse(g.gone)
        assertTrue(g.leave().isEmpty())
        assertTrue(g.gone)
    }

    @Test
    fun `a device that slips in while leaving is waited for as well`() {
        val g = guests()
        g.arrived("A", "a")
        g.leave()
        assertTrue(g.arrived("B", "b"))
        g.left("A")
        assertFalse(g.gone)
        g.left("B")
        assertTrue(g.gone)
    }
}

class HostTurnsTest {
    private val turns = HostTurns()
    private val started = mutableListOf<String>()

    private fun open(owner: String, run: String) = turns.open(owner) { started += run }

    @Test
    fun `a new run waits until the last one is closed`() {
        open("page", "1")
        assertEquals(listOf("1"), started)
        turns.closing("1")
        open("page", "2")
        assertEquals(listOf("1"), started)
        turns.closed("1")
        assertEquals(listOf("1", "2"), started)
        // 等够了先关，迟到的断开消息又收一次尾：不会再开一遍
        turns.closed("1")
        assertEquals(listOf("1", "2"), started)
    }

    @Test
    fun `stopping while waiting drops the start`() {
        turns.closing("1")
        open("page", "2")
        turns.cancel("page")
        turns.closed("1")
        assertTrue(started.isEmpty())
    }

    @Test
    fun `only the newest start counts and an old page cannot drop it`() {
        turns.closing("1")
        open("new page", "2")
        open("new page", "3")
        // 旧页面清掉时又关一次
        turns.cancel("old page")
        turns.closed("1")
        assertEquals(listOf("3"), started)
    }

    @Test
    fun `waits for every run that is still closing`() {
        turns.closing("1")
        turns.closing("2")
        open("page", "3")
        turns.closed("2")
        assertTrue(started.isEmpty())
        turns.closed("1")
        assertEquals(listOf("3"), started)
    }
}
