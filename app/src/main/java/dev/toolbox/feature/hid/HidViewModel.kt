package dev.toolbox.feature.hid

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 蓝牙遥控页的 ViewModel：取 HID 设备代理、注册、连主机，把页面上的按键、触摸板手势、键入的文字、脚本变成输入报告发出去。
 *
 * - 没有蓝牙适配器（[port] 为 null）：第一帧就是「本机不支持」。
 * - 蓝牙开着才要代理；第一次要代理 [proxyTimeoutMillis] 内没有回应，算系统没开放这项服务。
 * - 注册以后 [registerTimeoutMillis] 内系统没回话算失败。
 * - 蓝牙开关每秒查一次（中途被关系统不一定回调），挂在 [state] 的上游，页面不收集时不跑。
 *
 * 发报告排在 [sender] 上（一次一条，保证先后）；断开时先在主线程上补发三种全零报告（免得对方卡键）再注销。所有公开方法在主线程上调。
 *
 * @param port 系统 HID 设备服务；本机没有蓝牙时为 null。
 * @param bluetoothOn 读系统蓝牙开关（不需要权限）。
 * @param store 记住触摸板的选择；为 null 时不记。
 */
class HidViewModel(
    private val port: HidPort?,
    private val bluetoothOn: () -> Boolean,
    private val store: TouchpadStore? = null,
    private val sender: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1, "hid-send"),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val pollMillis: Long = BLUETOOTH_POLL_MILLIS,
    private val proxyTimeoutMillis: Long = PROXY_TIMEOUT_MILLIS,
    private val registerTimeoutMillis: Long = REGISTER_TIMEOUT_MILLIS,
    private val keyGapMillis: Long = KEY_GAP_MILLIS,
) : ViewModel() {

    private val core = MutableStateFlow(
        HidUiState(
            link = HidLinkState(
                phase = when {
                    port == null -> HidPhase.UNSUPPORTED
                    !bluetoothOn() -> HidPhase.BLUETOOTH_OFF
                    else -> HidPhase.IDLE
                },
            ),
        ),
    )

    // 以下字段只在主线程上读写
    private var permissionReady = false
    private var proxyEverReady = false
    private var proxyTimeout: Job? = null
    private var registerTimeout: Job? = null
    private var typingJob: Job? = null
    private var scriptJob: Job? = null
    private var scriptGate: CompletableDeferred<Unit>? = null

    /** 去系统文件选择器前连着的那台：退到后台会断开，回来以后重新连它。 */
    private var hostToResume: HidHost? = null
    private var discoverableJob: Job? = null

    // 触摸板：没凑满一个计数、一格的余数；按着的鼠标键；缩放时按着的 Ctrl
    private val moves = PointerAccumulator()
    private val scrolls = PointerAccumulator()
    private val zooms = PointerAccumulator()
    private var heldButtons = 0
    private var zoomKeyHeld = false

    /** 断开或停止时加一：排在 [sender] 上还没发的旧报告不再发。 */
    @Volatile private var generation = 0

    /** 上一次处理过的蓝牙开关；系统事件抢先发现蓝牙关了时也改它，轮询就不再重复处理。 */
    private var lastBluetooth: Boolean? = null

    /** 每秒查一次蓝牙开关；等主机时顺带刷新配对过的设备（新设备可能刚配对上）。 */
    private val poller: Flow<Unit> =
        if (port == null) {
            flowOf(Unit)
        } else {
            flow {
                lastBluetooth = null
                while (true) {
                    val on = bluetoothOn()
                    if (on != lastBluetooth) {
                        lastBluetooth = on
                        onBluetooth(on)
                    }
                    // 每台设备都要问系统好几次，配对得多时要十几毫秒，不占主线程
                    if (on && core.value.showHosts) showHosts(withContext(io) { port.bonded() })
                    emit(Unit)
                    delay(pollMillis)
                }
            }
        }

    val state: StateFlow<HidUiState> = combine(core, poller) { s, _ -> s }.stateInScreen(viewModelScope, core.value)

    init {
        // 先订阅再要代理：事件流没有订阅者时会丢事件
        if (port != null) viewModelScope.launch { port.events.collect(::onEvent) }
        if (store != null) {
            viewModelScope.launch {
                val saved = withContext(io) { store.load() }
                core.update { it.copy(touchpad = saved) }
            }
        }
    }

    /** 权限闸门的结果；权限没了就断开。 */
    fun setPermissionReady(ready: Boolean) {
        permissionReady = ready
        if (!ready) stop()
    }

    /** 主按钮：「连接 ↔ 断开」。 */
    fun toggle() {
        if (core.value.link.registered) stop() else start()
    }

    private fun start() {
        val p = port ?: return
        if (!permissionReady || !core.value.link.canStart || !bluetoothOn()) return
        val accepted = p.register()
        reduce(HidEvent.RegisterSent(accepted))
        core.update { it.copy(bluetoothName = p.localName(), discoverable = Discoverable.NONE, typingSent = 0) }
        if (!accepted) return
        // 选设备的单子马上就升起来，先把配对过的设备列好
        refreshHosts()
        registerTimeout?.cancel()
        registerTimeout = viewModelScope.launch {
            delay(registerTimeoutMillis)
            if (core.value.link.phase == HidPhase.REGISTERING) {
                reduce(HidEvent.Timeout)
                p.unregister()
            }
        }
    }

    /** 断开（点「断开」、退到后台、锁屏、离开页面、权限没了）。可以重复调用；没注册时不动，失败原因留着。 */
    fun stop() {
        val link = core.value.link
        if (!link.registered) return
        val p = port ?: return
        if (link.connected) releaseAll(p)
        reduce(HidEvent.Stop)
        p.unregister()
    }

    /** 要打开系统的文件选择器了：记下现在连着的那台。 */
    fun rememberHost() {
        val link = core.value.link
        hostToResume = link.hostAddress?.takeIf { link.connected }?.let { HidHost(link.hostName, it) }
    }

    /** 从文件选择器回来：断开了就重新开始，注册好以后自动连回去（见 [reduce]）。 */
    fun resumeHost() {
        val host = hostToResume ?: return
        hostToResume = null
        if (core.value.link.registered) return
        start()
        connect(host)
    }

    /** 在单子里点了一台配对过的设备。系统还没注册好时先记下，注册好马上连。 */
    fun connect(host: HidHost) {
        when (core.value.phase) {
            HidPhase.REGISTERING -> core.update { it.copy(pending = host) }
            HidPhase.WAITING_HOST -> if (port?.connect(host.address) == true) reduce(HidEvent.Connect(host.name, host.address))
            else -> Unit
        }
    }

    /** 「允许被发现」对话框的结果码（0 是被拒绝，否则是秒数）。 */
    fun onDiscoverableResult(resultCode: Int) {
        val result = discoverableResult(resultCode)
        discoverableJob?.cancel()
        discoverableJob = null
        if (!core.value.link.registered) return
        core.update { it.copy(discoverable = result) }
        if (result == Discoverable.ON) {
            discoverableJob = viewModelScope.launch {
                delay(resultCode * 1_000L)
                core.update { it.copy(discoverable = Discoverable.NONE) }
            }
        }
    }

    /** 打开一种用法的页；null 是回首页。 */
    fun openPage(page: HidTab?) {
        core.update { it.copy(page = page, fullscreen = false) }
    }

    fun selectSystem(system: HostSystem) = saveTouchpad(core.value.touchpad.copy(system = system))

    fun selectSpeed(speed: PointerSpeed) = saveTouchpad(core.value.touchpad.copy(speed = speed))

    private fun saveTouchpad(settings: TouchpadSettings) {
        core.update { it.copy(touchpad = settings) }
        store?.save(settings)
    }

    /** 触摸板铺满全屏，或者退出来。没连上时进不去。 */
    fun setFullscreen(on: Boolean) {
        core.update { it.copy(fullscreen = on && it.link.connected && it.page == HidTab.MOUSE) }
    }

    // ── 按键 ──

    /** 键盘上的一个键：按下、隔一会儿、松开。 */
    fun pressKey(usage: Int, modifiers: Int = 0) {
        if (!core.value.link.connected) return
        viewModelScope.launch {
            send(REPORT_KEYBOARD, keyboardReport(modifiers, usage))
            delay(keyGapMillis)
            send(REPORT_KEYBOARD, keyboardReport(0, 0))
        }
    }

    /** 多媒体键（Consumer 页的用途编号）。 */
    fun pressMedia(usage: Int) {
        if (!core.value.link.connected) return
        viewModelScope.launch {
            send(REPORT_CONSUMER, consumerReport(usage))
            delay(keyGapMillis)
            send(REPORT_CONSUMER, consumerReport(0))
        }
    }

    // ── 触摸板 ──

    /** 触摸板认出来的动作，换成报告发出去。 */
    val touchpad: TouchpadSink = object : TouchpadSink {
        override fun move(dx: Float, dy: Float) {
            val s = core.value
            if (!s.link.connected) return
            val (x, y) = moves.add(touchpadStep(dx, dy, s.touchpad.speed.touchCountsPerDp))
            if (x != 0 || y != 0) sendMouse(dx = x, dy = y)
        }

        override fun button(mask: Int, pressed: Boolean) {
            if (!core.value.link.connected) return
            val buttons = if (pressed) heldButtons or mask else heldButtons and mask.inv()
            if (buttons == heldButtons) return
            heldButtons = buttons
            sendMouse()
        }

        override fun click(mask: Int) {
            if (!core.value.link.connected) return
            viewModelScope.launch {
                sendMouse(extra = mask)
                delay(keyGapMillis)
                sendMouse()
            }
        }

        override fun scroll(dx: Float, dy: Float) {
            val s = core.value
            if (!s.link.connected) return
            val (pan, wheel) = scrolls.add(scrollStep(dx, dy, s.touchpad.system))
            if (wheel != 0) sendMouse(wheel = wheel)
            if (pan != 0) send(REPORT_PAN, panReport(pan))
        }

        /** Windows 上是 Ctrl 加滚轮，整个手势里一直按着 Ctrl；Mac 上是 Command 加「=」「-」。 */
        override fun zoom(spread: Float) {
            val s = core.value
            if (!s.link.connected) return
            val (_, steps) = zooms.add(PointerDelta(0f, spread / ZOOM_DP_PER_NOTCH))
            if (steps == 0) return
            if (s.touchpad.system == HostSystem.MAC) {
                pressKey(if (steps > 0) HidKeys.EQUALS else HidKeys.MINUS, MODIFIER_LEFT_GUI)
                return
            }
            if (!zoomKeyHeld) {
                zoomKeyHeld = true
                send(REPORT_KEYBOARD, keyboardReport(MODIFIER_LEFT_CTRL, 0))
            }
            sendMouse(wheel = steps)
        }

        override fun swipe(fingers: Int, direction: SwipeDirection) {
            val stroke = swipeKeystroke(core.value.touchpad.system, fingers, direction)
            pressKey(stroke.usage, stroke.modifiers)
        }

        override fun release() {
            resetTouch()
            if (!zoomKeyHeld) return
            zoomKeyHeld = false
            // 键盘和滚轮是两种报告，隔一会儿再松，免得对方先看到 Ctrl 松开
            viewModelScope.launch {
                delay(keyGapMillis)
                if (!zoomKeyHeld && core.value.link.connected) send(REPORT_KEYBOARD, keyboardReport(0, 0))
            }
        }
    }

    private fun sendMouse(extra: Int = 0, dx: Int = 0, dy: Int = 0, wheel: Int = 0) =
        send(REPORT_MOUSE, mouseReport(heldButtons or extra, dx, dy, wheel))

    private fun resetTouch() {
        moves.reset()
        scrolls.reset()
        zooms.reset()
    }

    // ── 键入 ──

    fun setTypingText(text: String) {
        core.update { if (it.typingText == text) it else it.copy(typingText = text, typingSent = if (it.typing) it.typingSent else 0) }
    }

    /** 「发送 ↔ 停止」。 */
    fun toggleTyping() {
        if (core.value.typing) cancelTyping() else startTyping()
    }

    private fun startTyping() {
        val s = core.value
        if (!s.link.connected) return
        val strokes = s.typingText.take(MAX_TYPING_CHARS).mapNotNull(::asciiKeystroke)
        if (strokes.isEmpty()) return
        cancelScript()
        core.update { it.copy(typing = true, typingSent = 0, typingSending = strokes.size) }
        typingJob = viewModelScope.launch {
            strokes.forEachIndexed { i, stroke ->
                send(REPORT_KEYBOARD, keyboardReport(stroke.modifiers, stroke.usage))
                delay(keyGapMillis)
                send(REPORT_KEYBOARD, keyboardReport(0, 0))
                delay(keyGapMillis)
                core.update { it.copy(typingSent = i + 1) }
            }
            core.update { it.copy(typing = false) }
            typingJob = null
        }
    }

    private fun cancelTyping() {
        val job = typingJob ?: return
        job.cancel()
        typingJob = null
        core.update { it.copy(typing = false) }
        // 可能停在按下和松开之间
        if (core.value.link.connected) send(REPORT_KEYBOARD, keyboardReport(0, 0))
    }

    // ── 脚本 ──

    /** 「运行 ↔ 停止」。有不认识的行时不跑。 */
    fun toggleScript(lines: List<DuckyLine>) {
        if (scriptJob != null) cancelScript() else startScript(lines)
    }

    private fun startScript(lines: List<DuckyLine>) {
        if (!core.value.link.connected || !canRun(lines)) return
        cancelTyping()
        val runner = DuckyRunner(
            send = ::send,
            gapMillis = keyGapMillis,
            onLine = { line -> core.update { it.copy(scriptLine = line) } },
            waitForButton = {
                val gate = CompletableDeferred<Unit>()
                scriptGate = gate
                core.update { it.copy(scriptWaiting = true) }
                gate.await()
                core.update { it.copy(scriptWaiting = false) }
            },
        )
        core.update { it.copy(scriptLine = 0, scriptWaiting = false) }
        // 先登记再跑：马上就跑完的脚本也要能把自己清掉
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            runner.run(lines)
            clearScript()
        }
        scriptJob = job
        job.start()
    }

    /** 脚本停下等的时候点了「继续」。 */
    fun continueScript() {
        scriptGate?.complete(Unit)
    }

    private fun cancelScript() {
        if (scriptJob == null) return
        clearScript()
        // 可能停在按下和松开之间，或者还按住着几个键
        if (!core.value.link.connected) return
        for (id in listOf(REPORT_KEYBOARD, REPORT_MOUSE, REPORT_CONSUMER)) idleReport(id)?.let { send(id, it) }
    }

    private fun clearScript() {
        scriptJob?.cancel()
        scriptJob = null
        scriptGate = null
        core.update { it.copy(scriptLine = null, scriptWaiting = false) }
    }

    // ── 系统事件 ──

    private fun onBluetooth(on: Boolean) {
        if (on) {
            reduce(HidEvent.Bluetooth(true))
            requestProxy()
        } else {
            proxyTimeout?.cancel()
            proxyTimeout = null
            val wasRegistered = core.value.link.registered
            reduce(HidEvent.Bluetooth(false))
            // 系统关蓝牙时已经收回了注册，这里只是把自己这边归位
            if (wasRegistered) port?.unregister()
        }
    }

    private fun requestProxy() {
        val p = port ?: return
        val link = core.value.link
        if (link.proxyReady || link.phase == HidPhase.UNSUPPORTED) return
        if (!p.open()) {
            reduce(HidEvent.ProxyUnavailable)
            return
        }
        // 只在第一次要代理时限时：拿到过一次就说明系统有这项服务，蓝牙关了再开时等它自己回来
        if (proxyEverReady || proxyTimeout != null) return
        proxyTimeout = viewModelScope.launch {
            delay(proxyTimeoutMillis)
            proxyTimeout = null
            if (!proxyEverReady) reduce(HidEvent.ProxyUnavailable)
        }
    }

    private fun onEvent(event: HidEvent) {
        if (event == HidEvent.ProxyReady) {
            proxyEverReady = true
            proxyTimeout?.cancel()
            proxyTimeout = null
        }
        // 关蓝牙时系统先断代理、收回注册，比轮询早到：先按蓝牙关了处理，免得闪一下「被收回」还振一次失败
        val lostWithBluetooth = event == HidEvent.ProxyLost || event == HidEvent.AppStatus(false)
        if (lostWithBluetooth && core.value.phase != HidPhase.BLUETOOTH_OFF && !bluetoothOn()) {
            lastBluetooth = false
            onBluetooth(false)
        }
        reduce(event)
    }

    /** 归约一个事件，再做状态变化带来的收尾。 */
    private fun reduce(event: HidEvent) {
        val before = core.value.link
        val after = HidSession.reduce(before, event)
        if (after == before) return
        core.update { it.copy(link = after) }
        if (before.phase == HidPhase.REGISTERING && after.phase != HidPhase.REGISTERING) {
            registerTimeout?.cancel()
            registerTimeout = null
        }
        if (before.phase == HidPhase.REGISTERING && after.phase == HidPhase.WAITING_HOST) {
            refreshHosts()
            core.update { it.copy(bluetoothName = port?.localName()) }
            core.value.pending?.let { host ->
                connect(host)
                core.update { it.copy(pending = null) }
            }
        }
        if (before.connected && !after.connected) endInput()
        if (before.registered && !after.registered) {
            endInput()
            discoverableJob?.cancel()
            discoverableJob = null
            core.update { it.copy(discoverable = Discoverable.NONE, pending = null) }
        }
        if (after.phase == HidPhase.UNSUPPORTED) {
            proxyTimeout?.cancel()
            proxyTimeout = null
            port?.close()
        }
    }

    /** 连接断了或停了：停掉键入、脚本，退出全屏，丢掉还没发的报告。 */
    private fun endInput() {
        generation++
        typingJob?.cancel()
        typingJob = null
        clearScript()
        resetTouch()
        heldButtons = 0
        zoomKeyHeld = false
        core.update { it.copy(typing = false, fullscreen = false) }
    }

    private fun refreshHosts() {
        showHosts(port?.bonded() ?: return)
    }

    private fun showHosts(hosts: List<HidHost>) {
        core.update { if (it.hosts == hosts) it else it.copy(hosts = hosts) }
    }

    /** 排一条报告到发送线上；排队期间断开或停止了就不发。 */
    private fun send(id: Int, data: ByteArray) {
        val p = port ?: return
        val g = generation
        viewModelScope.launch(sender) {
            if (g == generation) p.send(id, data)
        }
    }

    /** 断开前直接补发三种全零报告：松开所有键和按钮。 */
    private fun releaseAll(p: HidPort) {
        endInput()
        p.send(REPORT_KEYBOARD, keyboardReport(0, 0))
        p.send(REPORT_MOUSE, mouseReport(0, 0, 0, 0))
        p.send(REPORT_CONSUMER, consumerReport(0))
    }

    override fun onCleared() {
        val p = port ?: return
        if (core.value.link.connected) releaseAll(p)
        p.close()
    }

    companion object {
        /** 页面开着时多久查一次蓝牙开关。 */
        const val BLUETOOTH_POLL_MILLIS = 1_000L

        /** 第一次要代理时等多久。 */
        const val PROXY_TIMEOUT_MILLIS = 3_000L

        /** 注册以后等系统回话多久。 */
        const val REGISTER_TIMEOUT_MILLIS = 5_000L

        /** 按下和松开之间、两个字符之间隔多久（保守值，主机来不及时会丢键）。 */
        const val KEY_GAP_MILLIS = 12L
    }
}
