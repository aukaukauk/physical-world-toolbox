package dev.toolbox.feature.hid

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HidViewModelTest {

    /** 记下调用的假 HID 端；系统回调由测试手动发。 */
    private class FakePort : HidPort {
        val emitter = MutableSharedFlow<HidEvent>(extraBufferCapacity = 16)
        override val events: Flow<HidEvent> = emitter
        var opens = 0
        var openResult = true
        var registers = 0
        var registerResult = true
        var unregisters = 0
        var closes = 0
        var hosts = listOf(HidHost("Laptop", HOST))
        val connects = mutableListOf<String>()
        var connectResult = true
        val sent = mutableListOf<Pair<Int, ByteArray>>()

        override fun open(): Boolean {
            opens++
            return openResult
        }

        override fun register(): Boolean {
            registers++
            return registerResult
        }

        override fun bonded(): List<HidHost> = hosts

        override fun connect(address: String): Boolean {
            connects += address
            return connectResult
        }

        override fun send(id: Int, data: ByteArray): Boolean {
            sent += id to data.copyOf()
            return true
        }

        override fun unregister() {
            unregisters++
        }

        override fun close() {
            closes++
        }

        override fun localName(): String = "Pixel 8"

        fun emit(event: HidEvent) = check(emitter.tryEmit(event))

        fun sentOf(id: Int) = sent.filter { it.first == id }.map { it.second }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val port = FakePort()
    private var bluetooth = true
    private val store = object : TouchpadStore {
        var saved = TouchpadSettings()
        override fun load() = saved
        override fun save(settings: TouchpadSettings) {
            saved = settings
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun newViewModel(port: HidPort? = this.port) = HidViewModel(
        port = port,
        bluetoothOn = { bluetooth },
        store = store,
        sender = dispatcher,
        io = dispatcher,
    )

    private fun TestScope.collect(vm: HidViewModel) {
        backgroundScope.launch { vm.state.collect { } }
        runCurrent()
    }

    /** 走到「已连接」。 */
    private fun TestScope.connected(): HidViewModel {
        val vm = newViewModel()
        collect(vm)
        vm.setPermissionReady(true)
        port.emit(HidEvent.ProxyReady)
        vm.toggle()
        port.emit(HidEvent.AppStatus(true))
        port.emit(HidEvent.Host("Laptop", HOST, HostState.CONNECTED))
        assertEquals(HidPhase.CONNECTED, vm.state.value.phase)
        return vm
    }

    @Test
    fun `no bluetooth adapter is unsupported on the first frame`() = runTest {
        val vm = newViewModel(port = null)
        assertEquals(HidPhase.UNSUPPORTED, vm.state.value.phase)
        collect(vm)
        assertEquals(HidPhase.UNSUPPORTED, vm.state.value.phase)
    }

    @Test
    fun `bluetooth off on the first frame and no proxy until it is on`() = runTest {
        bluetooth = false
        val vm = newViewModel()
        assertEquals(HidPhase.BLUETOOTH_OFF, vm.state.value.phase)
        collect(vm)
        assertEquals(0, port.opens)
        advanceTimeBy(10_000)
        assertEquals(HidPhase.BLUETOOTH_OFF, vm.state.value.phase)
        bluetooth = true
        advanceTimeBy(HidViewModel.BLUETOOTH_POLL_MILLIS + 1)
        assertEquals(HidPhase.IDLE, vm.state.value.phase)
        assertEquals(1, port.opens)
    }

    @Test
    fun `proxy that never answers makes the page unsupported`() = runTest {
        val vm = newViewModel()
        collect(vm)
        assertEquals(1, port.opens)
        assertEquals(HidPhase.IDLE, vm.state.value.phase)
        advanceTimeBy(HidViewModel.PROXY_TIMEOUT_MILLIS + 1)
        assertEquals(HidPhase.UNSUPPORTED, vm.state.value.phase)
        assertEquals(1, port.closes)
    }

    @Test
    fun `proxy refused on the spot is unsupported`() = runTest {
        port.openResult = false
        val vm = newViewModel()
        collect(vm)
        assertEquals(HidPhase.UNSUPPORTED, vm.state.value.phase)
    }

    @Test
    fun `proxy in time cancels the timeout`() = runTest {
        val vm = newViewModel()
        collect(vm)
        port.emit(HidEvent.ProxyReady)
        advanceTimeBy(HidViewModel.PROXY_TIMEOUT_MILLIS * 2)
        assertEquals(HidPhase.IDLE, vm.state.value.phase)
        assertTrue(vm.state.value.link.canStart)
    }

    @Test
    fun `start needs permission and proxy`() = runTest {
        val vm = newViewModel()
        collect(vm)
        vm.toggle()
        assertEquals(0, port.registers)
        vm.setPermissionReady(true)
        vm.toggle()
        assertEquals(0, port.registers)
        port.emit(HidEvent.ProxyReady)
        vm.toggle()
        assertEquals(1, port.registers)
        assertEquals(HidPhase.REGISTERING, vm.state.value.phase)
    }

    @Test
    fun `registration leads to waiting with bonded hosts and the local name`() = runTest {
        val vm = newViewModel()
        collect(vm)
        vm.setPermissionReady(true)
        port.emit(HidEvent.ProxyReady)
        vm.toggle()
        port.emit(HidEvent.AppStatus(true))
        val s = vm.state.value
        assertEquals(HidPhase.WAITING_HOST, s.phase)
        assertEquals(listOf(HidHost("Laptop", HOST)), s.hosts)
        assertEquals("Pixel 8", s.bluetoothName)
        // 等主机时每秒刷新配对过的设备
        port.hosts = listOf(HidHost("Laptop", HOST), HidHost("Tablet", OTHER))
        advanceTimeBy(HidViewModel.BLUETOOTH_POLL_MILLIS + 1)
        assertEquals(2, vm.state.value.hosts.size)
        // 注册超时不再起作用
        advanceTimeBy(HidViewModel.REGISTER_TIMEOUT_MILLIS * 2)
        assertEquals(HidPhase.WAITING_HOST, vm.state.value.phase)
    }

    @Test
    fun `register refused on the spot fails`() = runTest {
        port.registerResult = false
        val vm = newViewModel()
        collect(vm)
        vm.setPermissionReady(true)
        port.emit(HidEvent.ProxyReady)
        vm.toggle()
        assertEquals(HidPhase.FAILED, vm.state.value.phase)
        assertEquals(HidFailure.REFUSED, vm.state.value.link.failure)
        // 失败以后可以再点开始
        port.registerResult = true
        vm.toggle()
        assertEquals(HidPhase.REGISTERING, vm.state.value.phase)
    }

    @Test
    fun `no answer to registration times out and unregisters`() = runTest {
        val vm = newViewModel()
        collect(vm)
        vm.setPermissionReady(true)
        port.emit(HidEvent.ProxyReady)
        vm.toggle()
        advanceTimeBy(HidViewModel.REGISTER_TIMEOUT_MILLIS + 1)
        assertEquals(HidPhase.FAILED, vm.state.value.phase)
        assertEquals(HidFailure.TIMEOUT, vm.state.value.link.failure)
        assertEquals(1, port.unregisters)
    }

    @Test
    fun `tapping a bonded host connects to it`() = runTest {
        val vm = newViewModel()
        collect(vm)
        vm.setPermissionReady(true)
        port.emit(HidEvent.ProxyReady)
        vm.toggle()
        port.emit(HidEvent.AppStatus(true))
        vm.connect(HidHost("Laptop", HOST))
        assertEquals(listOf(HOST), port.connects)
        assertEquals(HidPhase.CONNECTING, vm.state.value.phase)
        port.emit(HidEvent.Host(null, HOST, HostState.CONNECTED))
        assertEquals(HidPhase.CONNECTED, vm.state.value.phase)
        assertEquals("Laptop", vm.state.value.link.hostName)
    }

    @Test
    fun `a host tapped before registration finishes is connected right after`() = runTest {
        val vm = newViewModel()
        collect(vm)
        vm.setPermissionReady(true)
        port.emit(HidEvent.ProxyReady)
        val picking = mutableListOf<Boolean>()
        backgroundScope.launch { vm.state.collect { picking += it.picking } }
        vm.toggle()
        // 单子一升起来就有设备
        assertEquals(listOf(HidHost("Laptop", HOST)), vm.state.value.hosts)
        vm.connect(HidHost("Laptop", HOST))
        assertTrue(port.connects.isEmpty())
        assertEquals(HidStage.CONNECTING, hidStage(vm.state.value))
        picking.clear()
        port.emit(HidEvent.AppStatus(true))
        assertEquals(listOf(HOST), port.connects)
        assertEquals(HidPhase.CONNECTING, vm.state.value.phase)
        assertNull(vm.state.value.pending)
        // 中途单子不会又闪出来
        assertFalse(true in picking)
    }

    @Test
    fun `stopping forgets the host that was about to be connected`() = runTest {
        val vm = newViewModel()
        collect(vm)
        vm.setPermissionReady(true)
        port.emit(HidEvent.ProxyReady)
        vm.toggle()
        vm.connect(HidHost("Laptop", HOST))
        vm.stop()
        assertNull(vm.state.value.pending)
        vm.toggle()
        port.emit(HidEvent.AppStatus(true))
        assertTrue(port.connects.isEmpty())
        assertTrue(vm.state.value.picking)
    }

    @Test
    fun `failed connect stays waiting`() = runTest {
        port.connectResult = false
        val vm = newViewModel()
        collect(vm)
        vm.setPermissionReady(true)
        port.emit(HidEvent.ProxyReady)
        vm.toggle()
        port.emit(HidEvent.AppStatus(true))
        vm.connect(HidHost("Laptop", HOST))
        assertEquals(HidPhase.WAITING_HOST, vm.state.value.phase)
        assertTrue(vm.state.value.picking)
    }

    @Test
    fun `a key press sends press then release after the gap`() = runTest {
        val vm = connected()
        vm.pressKey(HidKeys.PAGE_DOWN)
        assertEquals(1, port.sentOf(REPORT_KEYBOARD).size)
        assertArrayEquals(keyboardReport(0, HidKeys.PAGE_DOWN), port.sentOf(REPORT_KEYBOARD)[0])
        advanceTimeBy(HidViewModel.KEY_GAP_MILLIS + 1)
        assertArrayEquals(keyboardReport(0, 0), port.sentOf(REPORT_KEYBOARD)[1])
    }

    @Test
    fun `media keys and mouse clicks`() = runTest {
        val vm = connected()
        vm.pressMedia(ConsumerKeys.VOLUME_UP)
        vm.touchpad.click(MOUSE_RIGHT)
        advanceTimeBy(HidViewModel.KEY_GAP_MILLIS + 1)
        assertEquals(listOf(listOf(0xE9, 0x00), listOf(0, 0)), port.sentOf(REPORT_CONSUMER).map { it.map { b -> b.toInt() and 0xFF } })
        assertArrayEquals(mouseReport(MOUSE_RIGHT, 0, 0, 0), port.sentOf(REPORT_MOUSE)[0])
        assertArrayEquals(mouseReport(0, 0, 0, 0), port.sentOf(REPORT_MOUSE)[1])
    }

    @Test
    fun `keys are not sent before connecting`() = runTest {
        val vm = newViewModel()
        collect(vm)
        vm.pressKey(HidKeys.PAGE_UP)
        vm.pressMedia(ConsumerKeys.MUTE)
        vm.touchpad.move(10f, 0f)
        advanceTimeBy(100)
        assertTrue(port.sent.isEmpty())
    }

    @Test
    fun `touchpad movement accumulates into counts`() = runTest {
        val vm = connected()
        vm.selectSpeed(PointerSpeed.SLOW)
        vm.touchpad.move(0.4f, 0f)
        vm.touchpad.move(0.4f, 0f)
        assertTrue(port.sent.isEmpty())
        vm.touchpad.move(0.4f, 0f)
        assertArrayEquals(mouseReport(0, 1, 0, 0), port.sentOf(REPORT_MOUSE).single())
        vm.touchpad.move(10f, -500f)
        assertArrayEquals(mouseReport(0, 10, -127, 0), port.sentOf(REPORT_MOUSE)[1])
    }

    private fun keys(vararg reports: Pair<Int, Int>) = reports.map { (modifiers, usage) -> keyboardReport(modifiers, usage).toList() }

    @Test
    fun `a held button goes along with movement and clicks`() = runTest {
        val vm = connected()
        vm.touchpad.button(MOUSE_LEFT, true)
        vm.touchpad.move(10f, 0f)
        vm.touchpad.click(MOUSE_RIGHT)
        advanceTimeBy(HidViewModel.KEY_GAP_MILLIS + 1)
        vm.touchpad.button(MOUSE_LEFT, false)
        vm.touchpad.button(MOUSE_LEFT, false)
        assertEquals(
            listOf(mouseReport(1, 0, 0, 0), mouseReport(1, 16, 0, 0), mouseReport(3, 0, 0, 0), mouseReport(1, 0, 0, 0), mouseReport(0, 0, 0, 0)).map { it.toList() },
            port.sentOf(REPORT_MOUSE).map { it.toList() },
        )
    }

    @Test
    fun `scrolling follows the fingers on both systems`() = runTest {
        val vm = connected()
        vm.touchpad.scroll(0f, SCROLL_DP_PER_NOTCH)
        vm.touchpad.scroll(SCROLL_DP_PER_NOTCH, 0f)
        vm.selectSystem(HostSystem.MAC)
        vm.touchpad.scroll(0f, SCROLL_DP_PER_NOTCH)
        vm.touchpad.scroll(SCROLL_DP_PER_NOTCH, 0f)
        assertEquals(listOf(mouseReport(0, 0, 0, 1), mouseReport(0, 0, 0, -1)).map { it.toList() }, port.sentOf(REPORT_MOUSE).map { it.toList() })
        assertEquals(listOf(panReport(-1), panReport(1)).map { it.toList() }, port.sentOf(REPORT_PAN).map { it.toList() })
    }

    @Test
    fun `zooming holds ctrl for the whole pinch on windows`() = runTest {
        val vm = connected()
        vm.touchpad.zoom(ZOOM_DP_PER_NOTCH)
        vm.touchpad.zoom(ZOOM_DP_PER_NOTCH)
        assertEquals(keys(MODIFIER_LEFT_CTRL to 0), port.sentOf(REPORT_KEYBOARD).map { it.toList() })
        assertEquals(2, port.sentOf(REPORT_MOUSE).count { it[3].toInt() == 1 })
        vm.touchpad.release()
        advanceTimeBy(HidViewModel.KEY_GAP_MILLIS + 1)
        assertEquals(keys(MODIFIER_LEFT_CTRL to 0, 0 to 0), port.sentOf(REPORT_KEYBOARD).map { it.toList() })
    }

    @Test
    fun `zooming on a mac presses command and minus`() = runTest {
        val vm = connected()
        vm.selectSystem(HostSystem.MAC)
        vm.touchpad.zoom(-ZOOM_DP_PER_NOTCH)
        advanceTimeBy(HidViewModel.KEY_GAP_MILLIS + 1)
        assertEquals(keys(MODIFIER_LEFT_GUI to HidKeys.MINUS, 0 to 0), port.sentOf(REPORT_KEYBOARD).map { it.toList() })
        assertTrue(port.sentOf(REPORT_MOUSE).isEmpty())
    }

    @Test
    fun `a swipe presses the shortcut`() = runTest {
        val vm = connected()
        vm.touchpad.swipe(3, SwipeDirection.UP)
        advanceTimeBy(HidViewModel.KEY_GAP_MILLIS + 1)
        assertEquals(keys(MODIFIER_LEFT_GUI to HidKeys.TAB, 0 to 0), port.sentOf(REPORT_KEYBOARD).map { it.toList() })
    }

    @Test
    fun `touchpad choices are remembered`() = runTest {
        store.saved = TouchpadSettings(HostSystem.MAC, PointerSpeed.FAST)
        val vm = newViewModel()
        collect(vm)
        assertEquals(store.saved, vm.state.value.touchpad)
        vm.selectSystem(HostSystem.WINDOWS)
        assertEquals(TouchpadSettings(HostSystem.WINDOWS, PointerSpeed.FAST), store.saved)
    }

    @Test
    fun `full screen needs a connected touchpad and ends with it`() = runTest {
        val vm = connected()
        vm.setFullscreen(true)
        assertFalse(vm.state.value.fullscreen)
        vm.openPage(HidTab.MOUSE)
        vm.setFullscreen(true)
        assertTrue(vm.state.value.fullscreen)
        vm.touchpad.button(MOUSE_LEFT, true)
        port.emit(HidEvent.Host("Laptop", HOST, HostState.DISCONNECTED))
        assertFalse(vm.state.value.fullscreen)
        // 断开前按着的键不带到下一次连接
        port.emit(HidEvent.Host("Laptop", HOST, HostState.CONNECTED))
        port.sent.clear()
        vm.touchpad.move(10f, 0f)
        assertArrayEquals(mouseReport(0, 16, 0, 0), port.sentOf(REPORT_MOUSE).single())
    }

    @Test
    fun `typing sends every character and can finish`() = runTest {
        val vm = connected()
        vm.setTypingText("Hi")
        assertEquals(2, vm.state.value.typingTotal)
        vm.toggleTyping()
        assertTrue(vm.state.value.typing)
        advanceTimeBy(4 * HidViewModel.KEY_GAP_MILLIS + 1)
        assertFalse(vm.state.value.typing)
        assertEquals(2, vm.state.value.typingSent)
        val reports = port.sentOf(REPORT_KEYBOARD)
        assertEquals(typingReports("Hi").map { it.toList() }, reports.map { it.toList() })
    }

    @Test
    fun `typing can be stopped midway and releases the keys`() = runTest {
        val vm = connected()
        vm.setTypingText("abcdef")
        vm.toggleTyping()
        advanceTimeBy(HidViewModel.KEY_GAP_MILLIS / 2)
        vm.toggleTyping()
        assertFalse(vm.state.value.typing)
        val reports = port.sentOf(REPORT_KEYBOARD)
        assertArrayEquals(keyboardReport(0, 0), reports.last())
        val count = port.sent.size
        advanceTimeBy(1_000)
        assertEquals(count, port.sent.size)
    }

    @Test
    fun `typing nothing typeable does nothing`() = runTest {
        val vm = connected()
        vm.setTypingText("中文")
        vm.toggleTyping()
        assertFalse(vm.state.value.typing)
        assertTrue(port.sent.isEmpty())
    }

    @Test
    fun `host disconnecting stops typing and goes back to waiting`() = runTest {
        val vm = connected()
        vm.setTypingText("abcdef")
        vm.toggleTyping()
        port.emit(HidEvent.Host("Laptop", HOST, HostState.DISCONNECTED))
        assertEquals(HidPhase.WAITING_HOST, vm.state.value.phase)
        assertFalse(vm.state.value.typing)
        val count = port.sent.size
        advanceTimeBy(1_000)
        assertEquals(count, port.sent.size)
    }

    @Test
    fun `stop releases everything and unregisters`() = runTest {
        val vm = connected()
        vm.stop()
        assertEquals(HidPhase.IDLE, vm.state.value.phase)
        assertEquals(1, port.unregisters)
        assertEquals(listOf(REPORT_KEYBOARD, REPORT_MOUSE, REPORT_CONSUMER), port.sent.map { it.first })
        assertTrue(port.sent.all { (_, data) -> data.all { it.toInt() == 0 } })
        // 再停一次不重复
        vm.stop()
        assertEquals(1, port.unregisters)
    }

    @Test
    fun `stop while not registered keeps the failure`() = runTest {
        port.registerResult = false
        val vm = newViewModel()
        collect(vm)
        vm.setPermissionReady(true)
        port.emit(HidEvent.ProxyReady)
        vm.toggle()
        vm.stop()
        assertEquals(HidPhase.FAILED, vm.state.value.phase)
        assertEquals(0, port.unregisters)
    }

    @Test
    fun `losing permission disconnects`() = runTest {
        val vm = connected()
        vm.setPermissionReady(false)
        assertEquals(HidPhase.IDLE, vm.state.value.phase)
        assertEquals(1, port.unregisters)
    }

    @Test
    fun `registration revoked by the system fails`() = runTest {
        val vm = connected()
        port.emit(HidEvent.AppStatus(false))
        assertEquals(HidPhase.FAILED, vm.state.value.phase)
        assertEquals(HidFailure.REVOKED, vm.state.value.link.failure)
    }

    @Test
    fun `bluetooth turned off midway shows bluetooth off, back on allows a restart`() = runTest {
        val vm = connected()
        bluetooth = false
        advanceTimeBy(HidViewModel.BLUETOOTH_POLL_MILLIS + 1)
        assertEquals(HidPhase.BLUETOOTH_OFF, vm.state.value.phase)
        assertEquals(1, port.unregisters)
        port.emit(HidEvent.ProxyLost)
        assertFalse(vm.state.value.link.proxyReady)
        bluetooth = true
        advanceTimeBy(HidViewModel.BLUETOOTH_POLL_MILLIS + 1)
        assertEquals(HidPhase.IDLE, vm.state.value.phase)
        // 拿到过代理：蓝牙再开时不限时，等它自己回来
        advanceTimeBy(HidViewModel.PROXY_TIMEOUT_MILLIS * 2)
        assertEquals(HidPhase.IDLE, vm.state.value.phase)
        port.emit(HidEvent.ProxyReady)
        vm.toggle()
        assertEquals(HidPhase.REGISTERING, vm.state.value.phase)
    }

    /** 关蓝牙时系统事件先于轮询到达：直接进「蓝牙已关闭」，中途不出现失败，也不重复注销。 */
    private fun TestScope.bluetoothOffBeforePoll(first: HidEvent) {
        val vm = connected()
        val phases = mutableListOf<HidPhase>()
        backgroundScope.launch { vm.state.collect { phases += it.phase } }
        runCurrent()
        bluetooth = false
        port.emit(first)
        assertEquals(HidPhase.BLUETOOTH_OFF, vm.state.value.phase)
        assertEquals(1, port.unregisters)
        port.emit(if (first == HidEvent.ProxyLost) HidEvent.AppStatus(false) else HidEvent.ProxyLost)
        advanceTimeBy(HidViewModel.BLUETOOTH_POLL_MILLIS * 3)
        assertEquals(HidPhase.BLUETOOTH_OFF, vm.state.value.phase)
        assertNull(vm.state.value.link.failure)
        assertFalse(vm.state.value.link.proxyReady)
        assertFalse(HidPhase.FAILED in phases)
        assertEquals(1, port.unregisters)
    }

    @Test
    fun `proxy lost before the poll notices bluetooth off never fails`() = runTest {
        bluetoothOffBeforePoll(HidEvent.ProxyLost)
    }

    @Test
    fun `registration dropped before the poll notices bluetooth off never fails`() = runTest {
        bluetoothOffBeforePoll(HidEvent.AppStatus(false))
    }

    @Test
    fun `proxy lost with bluetooth still on is a revoke`() = runTest {
        val vm = connected()
        port.emit(HidEvent.ProxyLost)
        assertEquals(HidPhase.FAILED, vm.state.value.phase)
        assertEquals(HidFailure.REVOKED, vm.state.value.link.failure)
    }

    @Test
    fun `editing the text while sending keeps the progress line on what is being sent`() = runTest {
        val vm = connected()
        vm.setTypingText("abcdef")
        vm.toggleTyping()
        advanceTimeBy(2 * HidViewModel.KEY_GAP_MILLIS + 1)
        vm.setTypingText("ab")
        assertEquals(6, vm.state.value.typingTotal)
        advanceTimeBy(20 * HidViewModel.KEY_GAP_MILLIS)
        assertFalse(vm.state.value.typing)
        assertEquals(6, vm.state.value.typingSent)
        assertEquals(typingReports("abcdef").map { it.toList() }, port.sentOf(REPORT_KEYBOARD).map { it.toList() })
        // 发完以后按框里现在的文字算
        assertEquals(2, vm.state.value.typingTotal)
    }

    @Test
    fun `discoverable result shows and expires`() = runTest {
        val vm = newViewModel()
        collect(vm)
        vm.setPermissionReady(true)
        port.emit(HidEvent.ProxyReady)
        // 没注册时不理
        vm.onDiscoverableResult(120)
        assertEquals(Discoverable.NONE, vm.state.value.discoverable)
        vm.toggle()
        port.emit(HidEvent.AppStatus(true))
        vm.onDiscoverableResult(0)
        assertEquals(Discoverable.REFUSED, vm.state.value.discoverable)
        vm.onDiscoverableResult(120)
        assertEquals(Discoverable.ON, vm.state.value.discoverable)
        advanceTimeBy(120_001)
        assertEquals(Discoverable.NONE, vm.state.value.discoverable)
    }

    @Test
    fun `stopping clears the discoverable line`() = runTest {
        val vm = connected()
        vm.onDiscoverableResult(120)
        vm.stop()
        assertEquals(Discoverable.NONE, vm.state.value.discoverable)
        assertNull(vm.state.value.link.hostAddress)
    }

    // ── 脚本 ──

    @Test
    fun `a script runs line by line and clears itself`() = runTest {
        val vm = connected()
        vm.toggleScript(parseDucky("GUI r\nDELAY 100\nENTER"))
        assertEquals(0, vm.state.value.scriptLine)
        advanceTimeBy(HidViewModel.KEY_GAP_MILLIS * 2 + 1)
        assertEquals(1, vm.state.value.scriptLine)
        advanceTimeBy(1_000)
        assertNull(vm.state.value.scriptLine)
        assertEquals(4, port.sentOf(REPORT_KEYBOARD).size)
    }

    @Test
    fun `a script with an unknown line never starts`() = runTest {
        val vm = connected()
        vm.toggleScript(parseDucky("ENTER\nWHILE TRUE"))
        assertNull(vm.state.value.scriptLine)
        assertTrue(port.sent.isEmpty())
    }

    @Test
    fun `stopping a script lets every key go`() = runTest {
        val vm = connected()
        vm.toggleScript(parseDucky("HOLD CTRL\nDELAY 5000\nENTER"))
        advanceTimeBy(100)
        vm.toggleScript(emptyList())
        runCurrent()
        assertNull(vm.state.value.scriptLine)
        assertArrayEquals(keyboardReport(0, 0), port.sentOf(REPORT_KEYBOARD).last())
        assertArrayEquals(mouseReport(0, 0, 0, 0), port.sentOf(REPORT_MOUSE).last())
        val count = port.sent.size
        advanceTimeBy(10_000)
        assertEquals(count, port.sent.size)
    }

    @Test
    fun `a script waits for the button`() = runTest {
        val vm = connected()
        vm.toggleScript(parseDucky("WAIT_FOR_BUTTON_PRESS\nENTER"))
        advanceTimeBy(60_000)
        assertTrue(vm.state.value.scriptWaiting)
        assertTrue(port.sent.isEmpty())
        vm.continueScript()
        advanceTimeBy(100)
        assertFalse(vm.state.value.scriptWaiting)
        assertNull(vm.state.value.scriptLine)
        assertEquals(2, port.sent.size)
    }

    @Test
    fun `losing the host stops the script`() = runTest {
        val vm = connected()
        vm.toggleScript(parseDucky("DELAY 1000\nENTER"))
        port.emit(HidEvent.Host("Laptop", HOST, HostState.DISCONNECTED))
        runCurrent()
        assertNull(vm.state.value.scriptLine)
        advanceTimeBy(5_000)
        assertTrue(port.sentOf(REPORT_KEYBOARD).isEmpty())
    }

    @Test
    fun `coming back from the file picker reconnects the same host`() = runTest {
        val vm = connected()
        vm.rememberHost()
        vm.stop()
        assertEquals(HidPhase.IDLE, vm.state.value.phase)
        vm.resumeHost()
        assertEquals(HidPhase.REGISTERING, vm.state.value.phase)
        port.emit(HidEvent.AppStatus(true))
        assertEquals(listOf(HOST), port.connects)
        assertEquals(HidPhase.CONNECTING, vm.state.value.phase)
        // 只连这一次：之后自己停了再开始不会又连上去
        vm.stop()
        vm.resumeHost()
        assertEquals(HidPhase.IDLE, vm.state.value.phase)
    }

    private companion object {
        const val HOST = "4C:11:AE:02:3A:9F"
        const val OTHER = "D8:3B:BF:6E:11:C0"
    }
}
