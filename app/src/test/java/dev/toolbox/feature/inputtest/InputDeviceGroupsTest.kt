package dev.toolbox.feature.inputtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 系统报的几个输入设备并成一台真实的设备。 */
class InputDeviceGroupsTest {

    private fun device(id: Int, name: String, kind: DeviceKind = DeviceKind.KEYBOARD, vid: Int = 0x1234, pid: Int = 0x0001) = InputDeviceInfo(
        id, name, vid, pid, kind, controllerNumber = if (kind == DeviceKind.GAMEPAD) id else 0, axes = emptyList(), declaredKeys = emptyList(),
        hasVibrator = false, batteryPercent = null,
    )

    @Test
    fun `a keyboard with several interfaces is one device`() {
        val groups = groupDevices(
            listOf(device(5, "Foo Keyboard Foo Keyboard System Control"), device(4, "Foo Keyboard Foo Keyboard"), device(6, "Foo Keyboard Foo Keyboard")),
        )
        assertEquals(1, groups.size)
        assertEquals(4, groups[0].info.id)
        assertEquals("Foo Keyboard", groups[0].info.name)
        assertEquals(setOf(4, 5, 6), groups[0].ids)
    }

    @Test
    fun `different keyboards stay apart`() {
        val groups = groupDevices(listOf(device(1, "A"), device(2, "B", pid = 2)))
        assertEquals(listOf("A", "B"), groups.map { it.info.name })
    }

    @Test
    fun `two pads of one model stay apart but a pad takes its own keyboard interface`() {
        val pad = DeviceKind.GAMEPAD
        assertEquals(2, groupDevices(listOf(device(1, "Pad", pad), device(2, "Pad", pad))).size)
        val merged = groupDevices(listOf(device(1, "Pad Keyboard"), device(2, "Pad", pad))).single()
        assertEquals(2, merged.info.id)
        assertEquals(pad, merged.info.kind)
        assertEquals(setOf(1, 2), merged.ids)
    }

    @Test
    fun `without ids the name decides`() {
        val groups = groupDevices(listOf(device(1, "A", vid = 0, pid = 0), device(2, "B", vid = 0, pid = 0), device(3, "A", vid = 0, pid = 0)))
        assertEquals(listOf(setOf(1, 3), setOf(2)), groups.map { it.ids })
    }

    @Test
    fun `repeated names are written once`() {
        assertEquals("Foo Gaming Keyboard", cleanDeviceName("Foo Gaming Keyboard Foo Gaming Keyboard"))
        assertEquals("Foo Mini", cleanDeviceName("Foo FOO Mini").replace("FOO", "Foo"))
        assertEquals("USB Keyboard", cleanDeviceName(" USB  Keyboard "))
        assertEquals("", cleanDeviceName(""))
    }

    @Test
    fun `keys from any interface land on the same device`() {
        val s = InputTestSession()
        s.setDevices(listOf(device(4, "K K"), device(5, "K K"), device(6, "Other", pid = 9)), 0L)
        assertTrue(s.isListed(5))
        assertFalse(s.shouldRelist(5))
        s.onKey(4, true, 30, 30, "A")
        s.onKey(5, true, 31, 31, "S")
        s.onKey(5, true, 32, 32, "D")
        s.onKey(5, false, 32, 32, "")
        val state = s.snapshot(0L)
        assertEquals(listOf(4, 6), state.devices.map { it.id })
        assertEquals(4, state.selectedId)
        assertEquals(2, state.keys.pressedCount)
        assertEquals(3, state.keys.maxSimultaneous)
        assertEquals(
            listOf(KeyChip("D", 32, ChipState.SEEN), KeyChip("S", 31, ChipState.PRESSED), KeyChip("A", 30, ChipState.PRESSED)),
            state.keys.recent,
        )
    }
}
