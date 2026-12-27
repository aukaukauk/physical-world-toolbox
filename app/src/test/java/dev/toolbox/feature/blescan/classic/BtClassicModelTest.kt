package dev.toolbox.feature.blescan.classic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BtClassicModelTest {

    private val speaker = "00:11:22:33:3A:9F"
    private val car = "00:11:22:33:C0:41"
    private val laptop = "00:11:22:33:5E:07"
    private val phone = "00:11:22:33:12:6C"

    private val none: BtDevices = emptyMap()

    @Test
    fun `sightings of one address merge and keep the latest signal and round`() {
        val devices = none
            .seen(BtSighting(speaker, "客厅音箱", cod = 0x240414, rssiDbm = -70), round = 1)
            .seen(BtSighting(speaker.lowercase(), rssiDbm = -52), round = 2)
        assertEquals(1, devices.size)
        val device = devices.getValue(speaker)
        assertEquals(-52, device.rssiDbm)
        assertEquals(2, device.lastRound)
        // 第二次没带名称和类别，留着第一次的
        assertEquals("客厅音箱", device.name)
        assertEquals(0x240414, device.cod)
    }

    @Test
    fun `a sighting without signal keeps the previous one and a blank name is ignored`() {
        val devices = none
            .seen(BtSighting(car, "车载蓝牙", rssiDbm = -67), round = 1)
            .seen(BtSighting(car, "  "), round = 1)
        val device = devices.getValue(car)
        assertEquals(-67, device.rssiDbm)
        assertEquals("车载蓝牙", device.name)
    }

    @Test
    fun `updates touch known devices only and do not count as seen`() {
        val devices = none
            .seen(BtSighting(car, rssiDbm = -67), round = 1)
            .updated(BtSighting(car, name = "车载蓝牙", uuids = listOf("0000111e-0000-1000-8000-00805f9b34fb")))
            .updated(BtSighting(laptop, name = "不在表里"))
        assertEquals(setOf(car), devices.keys)
        val device = devices.getValue(car)
        assertEquals("车载蓝牙", device.name)
        assertEquals(1, device.lastRound)
        assertEquals(listOf("0000111e-0000-1000-8000-00805f9b34fb"), device.uuids)
    }

    @Test
    fun `bonded devices are added unseen and stale bonds are cleared`() {
        val seen = none
            .seen(BtSighting(speaker, "客厅音箱", rssiDbm = -52, bond = BtBond.BONDED), round = 1)
            .seen(BtSighting(car, "车载蓝牙", rssiDbm = -67, bond = BtBond.BONDED), round = 1)
        val devices = seen.withBonded(listOf(BtSighting(speaker, "客厅音箱"), BtSighting(phone, "旧手机", cod = 0x5A020C)))
        // 见到过的那台信号和轮次不变
        assertEquals(-52, devices.getValue(speaker).rssiDbm)
        assertEquals(1, devices.getValue(speaker).lastRound)
        assertTrue(devices.getValue(speaker).bonded)
        // 不在已配对表里了
        assertEquals(BtBond.NONE, devices.getValue(car).bond)
        // 没见到过的已配对设备也在表里，没有信号
        val added = devices.getValue(phone)
        assertTrue(added.bonded)
        assertEquals(0, added.lastRound)
        assertNull(added.rssiDbm)
        assertEquals("旧手机", added.name)
    }

    @Test
    fun `nearby means seen this round or the one before`() {
        val device = BtDevice(speaker, lastRound = 2)
        assertTrue(device.nearby(2))
        assertTrue(device.nearby(3))
        assertFalse(device.nearby(4))
        // 只在已配对表里、没见到过的不算
        assertFalse(BtDevice(phone).nearby(0))
        assertFalse(BtDevice(phone).nearby(1))
    }

    @Test
    fun `pruning drops stale unbonded devices and keeps bonded and the open one`() {
        val devices = none
            .seen(BtSighting(speaker, rssiDbm = -52, bond = BtBond.BONDED), round = 1)
            .seen(BtSighting(car, rssiDbm = -67), round = 1)
            .seen(BtSighting(laptop, rssiDbm = -74), round = 1)
            .seen(BtSighting(phone, rssiDbm = -80), round = 2)
        assertEquals(setOf(speaker, car, laptop, phone), devices.pruned(round = 2).keys)
        assertEquals(setOf(speaker, phone), devices.pruned(round = 3).keys)
        assertEquals(setOf(speaker, laptop, phone), devices.pruned(round = 3, keep = laptop).keys)
    }

    @Test
    fun `rows put nearby devices first by signal and bonded-only ones after by name`() {
        val devices = none
            .seen(BtSighting(car, "车载蓝牙", cod = 0x200408, rssiDbm = -67), round = 3)
            .seen(BtSighting(speaker, "客厅音箱", cod = 0x240414, rssiDbm = -52), round = 3)
            .seen(BtSighting(laptop, null, rssiDbm = null), round = 2)
            .withBonded(listOf(BtSighting(speaker), BtSighting(phone, "b 手机"), BtSighting("00:11:22:33:77:E3", "A 耳机")))
        val rows = btRows(devices.values, round = 3)
        assertEquals(listOf(speaker, car, laptop, "00:11:22:33:77:E3", phone), rows.map { it.key })
        assertEquals(listOf(-52, -67, null, null, null), rows.map { it.rssiDbm })
        assertEquals(listOf(true, false, false, true, true), rows.map { it.bonded })
        assertEquals("3A:9F", rows[0].tail)
        assertEquals(BtKind.SPEAKER, rows[0].kind)
        assertEquals(BtKind.HANDSFREE, rows[1].kind)
        assertNull(rows[2].kind)
    }

    @Test
    fun `a bonded device seen earlier falls back to the end without its signal`() {
        val devices = none
            .seen(BtSighting(speaker, "客厅音箱", rssiDbm = -52, bond = BtBond.BONDED), round = 1)
            .seen(BtSighting(car, "车载蓝牙", rssiDbm = -90), round = 3)
        val rows = btRows(devices.values, round = 3)
        assertEquals(listOf(car, speaker), rows.map { it.key })
        assertNull(rows[1].rssiDbm)
    }

    @Test
    fun `equal signals order by address so rows do not jump`() {
        val devices = none
            .seen(BtSighting(laptop, rssiDbm = -60), round = 1)
            .seen(BtSighting(car, rssiDbm = -60), round = 1)
            .seen(BtSighting(speaker, rssiDbm = -60), round = 1)
        assertEquals(listOf(speaker, laptop, car), btRows(devices.values, round = 1).map { it.key })
    }

    @Test
    fun `count stays missing until something is seen or a round has finished`() {
        assertFalse(BtSession().toUi().counted)
        assertFalse(BtSession(running = true, round = 1).toUi().counted)
        // 一轮跑完什么也没见到：0 台
        val empty = BtSession(running = true, round = 2, roundsDone = 1).toUi()
        assertTrue(empty.counted)
        assertEquals(0, empty.nearby)
        val found = BtSession(running = true, round = 1, devices = none.seen(BtSighting(car, rssiDbm = -67), round = 1)).toUi()
        assertTrue(found.counted)
        assertEquals(1, found.nearby)
    }

    @Test
    fun `ui state counts nearby devices`() {
        val devices = none
            .seen(BtSighting(car, rssiDbm = -67), round = 2)
            .seen(BtSighting(speaker, rssiDbm = -52), round = 1)
            .seen(BtSighting(laptop, rssiDbm = -30), round = 0)
            .withBonded(listOf(BtSighting(phone, "旧手机"), BtSighting(speaker)))
        val ui = BtSession(running = true, round = 2, roundsDone = 1, devices = devices, connect = true).toUi()
        assertEquals(2, ui.nearby)
        assertEquals(4, ui.rows.size)
        // 剪影：在附近的在前，先后按进表的顺序，不跟着信号换
        assertEquals(listOf(car, speaker, laptop, phone), ui.icons.map { it.key })
        assertEquals(listOf(true, true, false, false), ui.icons.map { it.near })
    }

    @Test
    fun `icons are capped with nearby devices kept first`() {
        val bonded = (0..9).map { BtSighting("00:11:22:33:44:0$it", "旧设备 $it") }
        val devices = none.withBonded(bonded).seen(BtSighting(car, cod = 0x200408, rssiDbm = -80), round = 1)
        val icons = btIcons(devices.values, round = 1)
        assertEquals(BT_ICONS, icons.size)
        assertEquals(BtIcon(car, BtKind.HANDSFREE, near = true), icons.first())
        assertTrue(icons.drop(1).none { it.near })
    }

    @Test
    fun `detail shows the selected device with decoded class and services`() {
        val devices = none
            .seen(BtSighting(speaker, "客厅音箱", cod = 0x240414, rssiDbm = -52, type = BtType.CLASSIC, bond = BtBond.BONDED), round = 1)
            .updated(
                BtSighting(
                    speaker,
                    uuids = listOf("0000110b-0000-1000-8000-00805f9b34fb", "0000110e-0000-1000-8000-00805f9b34fb"),
                ),
            )
        val detail = BtSession(round = 4, devices = devices, selected = speaker, connect = true).toUi().detail!!
        assertEquals("客厅音箱", detail.name)
        assertEquals("3A:9F", detail.tail)
        assertEquals(BtKind.SPEAKER, detail.kind)
        assertEquals(BtType.CLASSIC, detail.type)
        assertEquals(BtBond.BONDED, detail.bond)
        // 不在附近了也留着上一次的信号
        assertEquals(-52, detail.rssiDbm)
        assertEquals("0x240414", detail.cod)
        assertEquals(listOf(BtServiceClass.RENDERING, BtServiceClass.AUDIO), detail.serviceClasses)
        assertEquals(
            listOf(BtService(BtProfile.AUDIO_SINK, "0x110B"), BtService(BtProfile.REMOTE_CONTROL, "0x110E")),
            detail.services,
        )
    }

    @Test
    fun `detail of a device with nothing known is all missing`() {
        val devices = none.withBonded(listOf(BtSighting(phone)))
        val detail = BtSession(devices = devices, selected = phone).toUi().detail!!
        assertNull(detail.name)
        assertNull(detail.kind)
        assertNull(detail.type)
        assertNull(detail.rssiDbm)
        assertNull(detail.cod)
        assertTrue(detail.serviceClasses.isEmpty())
        assertTrue(detail.services.isEmpty())
        // 选中的地址不在表里：没有详情
        assertNull(BtSession(devices = devices, selected = car).toUi().detail)
    }

    @Test
    fun `signed numbers use the real minus sign`() {
        assertEquals("−63", btSigned(-63))
        assertEquals("0", btSigned(0))
        assertEquals("4", btSigned(4))
    }

    @Test
    fun `keys are upper case and trimmed`() {
        assertEquals("AA:BB:CC:DD:EE:FF", btKey(" aa:bb:cc:dd:ee:ff "))
    }
}
