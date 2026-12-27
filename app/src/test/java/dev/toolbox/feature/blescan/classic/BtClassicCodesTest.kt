package dev.toolbox.feature.blescan.classic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BtClassicCodesTest {

    @Test
    fun `major and minor fields come from the right bits`() {
        // 手机常见的 0x5A020C：主类 2（电话）、子类 3（智能手机）
        assertEquals(0x02, btCodMajor(0x5A020C))
        assertEquals(0x03, btCodMinor(0x5A020C))
        // 最低两位是格式位，不算进子类
        assertEquals(0x3F, btCodMinor(0x0000FF))
        assertEquals(0x1F, btCodMajor(0x001F00))
    }

    @Test
    fun `phones and computers decode to their kinds`() {
        assertEquals(BtKind.PHONE, btKind(0x5A020C))
        assertEquals(BtKind.PHONE, btKind(0x000204))
        assertEquals(BtKind.CORDLESS_PHONE, btKind(0x000208))
        assertEquals(BtKind.COMPUTER, btKind(0x000104))
        assertEquals(BtKind.LAPTOP, btKind(0x2A010C))
        assertEquals(BtKind.TABLET, btKind(0x00011C))
        assertEquals(BtKind.NETWORK, btKind(0x020300))
    }

    @Test
    fun `audio and video devices decode to their kinds`() {
        assertEquals(BtKind.HEADSET, btKind(0x240404))
        assertEquals(BtKind.HEADSET, btKind(0x240418))
        assertEquals(BtKind.HANDSFREE, btKind(0x200408))
        assertEquals(BtKind.SPEAKER, btKind(0x240414))
        assertEquals(BtKind.CAR_AUDIO, btKind(0x240420))
        assertEquals(BtKind.TV, btKind(0x08043C))
        assertEquals(BtKind.AUDIO_VIDEO, btKind(0x200400))
    }

    @Test
    fun `peripherals prefer the specific device over the keyboard and pointer bits`() {
        assertEquals(BtKind.KEYBOARD, btKind(0x002540))
        assertEquals(BtKind.MOUSE, btKind(0x002580))
        assertEquals(BtKind.KEYBOARD_MOUSE, btKind(0x0025C0))
        assertEquals(BtKind.GAMEPAD, btKind(0x002508))
        assertEquals(BtKind.REMOTE, btKind(0x00250C))
        // 键盘位和手柄同时置位：按具体的那个算
        assertEquals(BtKind.GAMEPAD, btKind(0x002548))
        assertEquals(BtKind.PERIPHERAL, btKind(0x002500))
    }

    @Test
    fun `imaging, wearable, toy and health devices decode to their kinds`() {
        assertEquals(BtKind.PRINTER, btKind(0x040680))
        assertEquals(BtKind.CAMERA, btKind(0x000620))
        // 打印机和扫描仪两个标志都有：取打印机
        assertEquals(BtKind.PRINTER, btKind(0x0006C0))
        assertEquals(BtKind.WATCH, btKind(0x000704))
        assertEquals(BtKind.ROBOT, btKind(0x000804))
        assertEquals(BtKind.GAMEPAD, btKind(0x000810))
        assertEquals(BtKind.HEART_RATE, btKind(0x000918))
        assertEquals(BtKind.HEALTH, btKind(0x000900))
    }

    @Test
    fun `miscellaneous, uncategorized and unknown major classes have no kind`() {
        assertNull(btKind(0x000000))
        assertNull(btKind(0x001F00))
        assertNull(btKind(0x001200))
        // 只有服务类位、没有主类
        assertNull(btKind(0x200000))
    }

    @Test
    fun `service classes list the set bits from low to high`() {
        assertEquals(
            listOf(BtServiceClass.NETWORKING, BtServiceClass.CAPTURING, BtServiceClass.OBJECT_TRANSFER, BtServiceClass.TELEPHONY),
            btServiceClasses(0x5A020C),
        )
        assertEquals(listOf(BtServiceClass.RENDERING, BtServiceClass.AUDIO), btServiceClasses(0x240414))
        assertEquals(listOf(BtServiceClass.LIMITED_DISCOVERABLE, BtServiceClass.LE_AUDIO), btServiceClasses(0x006000))
        assertEquals(emptyList<BtServiceClass>(), btServiceClasses(0x000540))
        // 第 15 位是保留位，不算服务类
        assertEquals(emptyList<BtServiceClass>(), btServiceClasses(0x008000))
        assertEquals(BtServiceClass.entries.toList(), btServiceClasses(0xFF6000))
    }

    @Test
    fun `class of device prints as six hex digits`() {
        assertEquals("0x5A020C", btCodHex(0x5A020C))
        assertEquals("0x000414", btCodHex(0x414))
        assertEquals("0x000000", btCodHex(0))
        // 24 位以上的不算
        assertEquals("0x240404", btCodHex(0x7F240404))
    }

    @Test
    fun `short uuid is read off the bluetooth base uuid only`() {
        assertEquals(0x110BL, btShortUuid("0000110b-0000-1000-8000-00805f9b34fb"))
        assertEquals(0x110BL, btShortUuid(" 0000110B-0000-1000-8000-00805F9B34FB "))
        assertEquals(0x12345678L, btShortUuid("12345678-0000-1000-8000-00805f9b34fb"))
        assertEquals(0xFFFFFFFFL, btShortUuid("ffffffff-0000-1000-8000-00805f9b34fb"))
        assertNull(btShortUuid("8ce255c0-200a-11e0-ac64-0800200c9a66"))
        assertNull(btShortUuid("0000110b"))
        assertNull(btShortUuid("zzzz110b-0000-1000-8000-00805f9b34fb"))
    }

    @Test
    fun `known uuids are named and unknown ones keep their number`() {
        assertEquals(BtService(BtProfile.AUDIO_SINK, "0x110B"), btService("0000110b-0000-1000-8000-00805f9b34fb"))
        assertEquals(BtService(BtProfile.AUDIO_SOURCE, "0x110A"), btService("0000110A-0000-1000-8000-00805F9B34FB"))
        assertEquals(BtService(BtProfile.HANDSFREE, "0x111E"), btService("0000111e-0000-1000-8000-00805f9b34fb"))
        assertEquals(BtService(BtProfile.HEADSET, "0x1108"), btService("00001108-0000-1000-8000-00805f9b34fb"))
        assertEquals(BtService(BtProfile.REMOTE_CONTROL, "0x110E"), btService("0000110e-0000-1000-8000-00805f9b34fb"))
        assertEquals(BtService(BtProfile.SERIAL_PORT, "0x1101"), btService("00001101-0000-1000-8000-00805f9b34fb"))
        assertEquals(BtService(BtProfile.HID, "0x1124"), btService("00001124-0000-1000-8000-00805f9b34fb"))
        assertEquals(BtService(BtProfile.PHONEBOOK_SERVER, "0x112F"), btService("0000112f-0000-1000-8000-00805f9b34fb"))
        assertEquals(BtService(BtProfile.MESSAGE_SERVER, "0x1132"), btService("00001132-0000-1000-8000-00805f9b34fb"))
        assertEquals(BtService(BtProfile.PAN_ACCESS_POINT, "0x1116"), btService("00001116-0000-1000-8000-00805f9b34fb"))
        assertEquals(BtService(BtProfile.OBJECT_PUSH, "0x1105"), btService("00001105-0000-1000-8000-00805f9b34fb"))
        // 认不出的 16 位、32 位编号
        assertEquals(BtService(null, "0xFE2C"), btService("0000fe2c-0000-1000-8000-00805f9b34fb"))
        assertEquals(BtService(null, "0x12345678"), btService("12345678-0000-1000-8000-00805f9b34fb"))
        // 不在基础 UUID 上的整个写出来
        assertEquals(
            BtService(null, "8CE255C0-200A-11E0-AC64-0800200C9A66"),
            btService("8ce255c0-200a-11e0-ac64-0800200c9a66"),
        )
    }

    @Test
    fun `service list drops duplicates and placeholders and puts known ones first`() {
        val services = btServices(
            listOf(
                "8ce255c0-200a-11e0-ac64-0800200c9a66",
                "0000111e-0000-1000-8000-00805f9b34fb",
                "00000000-0000-0000-0000-000000000000",
                "0000fe2c-0000-1000-8000-00805f9b34fb",
                "0000110B-0000-1000-8000-00805F9B34FB",
                "0000110b-0000-1000-8000-00805f9b34fb",
                "00000000-0000-1000-8000-00805f9b34fb",
            ),
        )
        assertEquals(
            listOf(
                BtService(BtProfile.AUDIO_SINK, "0x110B"),
                BtService(BtProfile.HANDSFREE, "0x111E"),
                BtService(null, "0xFE2C"),
                BtService(null, "8CE255C0-200A-11E0-AC64-0800200C9A66"),
            ),
            services,
        )
        assertEquals(emptyList<BtService>(), btServices(emptyList()))
    }

    @Test
    fun `profile codes and service class bits are unique`() {
        assertEquals(BtProfile.entries.size, BtProfile.entries.map { it.code }.toSet().size)
        assertEquals(BtServiceClass.entries.size, BtServiceClass.entries.map { it.bit }.toSet().size)
        // 服务类只占第 13–23 位
        BtServiceClass.entries.forEach { assertEquals(true, it.bit in 13..23) }
    }
}
