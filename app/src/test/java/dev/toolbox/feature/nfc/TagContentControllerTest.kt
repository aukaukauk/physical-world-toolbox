package dev.toolbox.feature.nfc

import dev.toolbox.core.nfc.hce.HceHub
import dev.toolbox.core.nfc.hce.HcePort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TagContentControllerTest {
    private class FakePort(var accept: Boolean = true) : HcePort {
        val calls = mutableListOf<String>()
        override fun prefer(): Boolean {
            calls += "prefer"
            return accept
        }
        override fun unprefer() {
            calls += "unprefer"
        }
        override fun setListenOnly(on: Boolean) {
            calls += "listenOnly=$on"
        }
    }

    private fun hex(s: String) = s.hexToByteArray()
    private fun HceHub.send(apdu: String) = process(hex(apdu)).toHexString().uppercase()

    /** 读卡方完整读一遍：选应用、选 NDEF 文件、一次读完。 */
    private fun HceHub.readAll(): String {
        send("00A4040007D276000085010100")
        send("00A4000C02E104")
        return send("00B0000000")
    }

    private val hub = HceHub()

    private fun TestScope.controller() = TagContentController(hub, backgroundScope).also {
        // 收集 hub 的被读次数要在测试调度器上跑起来
        testScheduler.runCurrent()
    }

    private fun TagContentController.typeUri(uri: String) = setInput(ContentInput.URI, uri)

    @Test fun `starts idle with nothing to emulate`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        val s = c.state.value
        assertFalse(s.emulating)
        assertEquals(ContentDraft.Empty, s.draft)
        assertFalse(s.canToggle)
        assertFalse(hub.armed)
    }

    @Test fun `toggle does nothing while the content is invalid`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        assertFalse(c.state.value.emulating)
        c.typeUri("exa mple.com")
        c.toggle()
        assertFalse(c.state.value.emulating)
    }

    @Test fun `engage arms the hub, prefers, then listens only`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        c.toggle()
        assertTrue(c.state.value.emulating)
        // 点了开始但页面还没在前台：不应答
        assertFalse(hub.armed)
        assertNull(c.state.value.preferred)
        val port = FakePort()
        c.engage(port)
        assertTrue(hub.armed)
        assertTrue(c.isEngaged)
        assertEquals(listOf("prefer", "listenOnly=true"), port.calls)
        assertEquals(true, c.state.value.preferred)
        assertEquals("0010D1010C55046578616D706C652E636F6D9000", hub.readAll())
    }

    @Test fun `engage twice only prefers once`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        c.toggle()
        val port = FakePort()
        c.engage(port)
        c.engage(port)
        assertEquals(listOf("prefer", "listenOnly=true"), port.calls)
    }

    @Test fun `engage without starting does nothing`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        val port = FakePort()
        c.engage(port)
        assertFalse(hub.armed)
        assertTrue(port.calls.isEmpty())
    }

    @Test fun `a refused preference still emulates and is reported`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        c.toggle()
        c.engage(FakePort(accept = false))
        assertTrue(hub.armed)
        assertEquals(false, c.state.value.preferred)
    }

    @Test fun `release undoes in reverse order and is idempotent`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        c.toggle()
        val port = FakePort()
        c.engage(port)
        port.calls.clear()
        c.release()
        c.release()
        assertEquals(listOf("listenOnly=false", "unprefer"), port.calls)
        assertFalse(hub.armed)
        // 暂停不是停止：回到前台再接上
        assertTrue(c.state.value.emulating)
        c.engage(port)
        assertTrue(hub.armed)
    }

    @Test fun `stopping releases right away`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        c.toggle()
        val port = FakePort()
        c.engage(port)
        c.toggle()
        assertFalse(c.state.value.emulating)
        assertFalse(hub.armed)
        assertEquals("unprefer", port.calls.last())
        // 停下以后页面再调 engage 也不会应答
        c.engage(port)
        assertFalse(hub.armed)
    }

    @Test fun `editing the content while emulating stops and never sends the half edit`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        c.toggle()
        val port = FakePort()
        c.engage(port)
        c.typeUri("example.co")
        assertFalse(c.state.value.emulating)
        assertFalse(hub.armed)
        assertEquals("6A82", hub.send("00A4040007D276000085010100"))
    }

    @Test fun `the same text pushed again does not stop emulation`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        c.toggle()
        c.engage(FakePort())
        c.typeUri("example.com")
        assertTrue(c.state.value.emulating)
        assertTrue(hub.armed)
    }

    @Test fun `switching kind stops emulation`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        c.toggle()
        c.engage(FakePort())
        c.selectKind(ContentKind.TEXT)
        assertFalse(c.state.value.emulating)
        assertFalse(hub.armed)
        assertEquals(ContentDraft.Empty, c.state.value.draft)
        // 切回来，之前输入的网址还在
        c.selectKind(ContentKind.URI)
        assertTrue(c.state.value.draft is ContentDraft.Ready)
    }

    @Test fun `changing the wifi password stops emulation and re-validates`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.selectKind(ContentKind.WIFI)
        c.setInput(ContentInput.SSID, "Home")
        assertTrue(c.state.value.draft is ContentDraft.Ready)
        c.toggle()
        c.engage(FakePort())
        c.setInput(ContentInput.PASSWORD, "short")
        assertEquals(ContentDraft.Invalid(ContentProblem.PASSWORD_LENGTH), c.state.value.draft)
        assertFalse(c.state.value.emulating)
        assertFalse(hub.armed)
    }

    @Test fun `reads are counted per start`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        c.toggle()
        c.engage(FakePort())
        hub.readAll()
        hub.deactivated()
        hub.readAll()
        assertEquals(2, c.state.value.reads)
        c.toggle()
        assertEquals(2, c.state.value.reads)
        c.toggle()
        assertEquals(0, c.state.value.reads)
    }

    @Test fun `a new page starts from a clean hub`() = runTest(UnconfinedTestDispatcher()) {
        hub.arm(hex("0003D00000"))
        val c = controller()
        assertFalse(hub.armed)
        assertEquals(0, c.state.value.reads)
    }

    @Test fun `close releases and disarms`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.typeUri("example.com")
        c.toggle()
        val port = FakePort()
        c.engage(port)
        c.close()
        assertFalse(hub.armed)
        assertEquals("unprefer", port.calls.last())
    }
}
