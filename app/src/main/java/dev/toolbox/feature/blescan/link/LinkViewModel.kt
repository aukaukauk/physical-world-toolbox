package dev.toolbox.feature.blescan.link

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.gatt.GattBond
import dev.toolbox.core.gatt.GattConnectionState
import dev.toolbox.core.gatt.GattLink
import dev.toolbox.core.gatt.GattPhy
import dev.toolbox.core.gatt.GattServiceInfo
import dev.toolbox.core.source.bluetooth.BleBytes
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * 连着一台蓝牙设备。
 *
 * - 权限到位、页面展开完、在前台时自动连一次；之后断开（退后台、对方断开、超时）都不自动重连，等用户点「重新连接」。
 * - 连上以后把能读的特征从头读一遍。读加密的特征时系统会弹配对框，这是系统行为。
 * - 写入只在用户点「写入」时发生，订阅只在用户点「订阅」时开始。
 * - 退到后台、离开页面都断开。每次连接用一个新的 [GattLink]，协程挂在 [Session.scope] 上，取消即释放。
 *
 * @param open 给一条新的连接；本机没有蓝牙为 null。
 * @param bluetoothOn 蓝牙开关，在前台时每秒查一次。
 */
class LinkViewModel(
    name: String?,
    private val open: (() -> GattLink)?,
    private val bluetoothOn: () -> Boolean,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val wallClock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val mutableState = MutableStateFlow(LinkUiState(present = open != null, bluetoothOn = open != null && bluetoothOn(), name = name))
    val state: StateFlow<LinkUiState> = mutableState.asStateFlow()

    private val book = LinkLog()
    private val mutableLog = MutableStateFlow<List<LogEntry>>(emptyList())

    /** 操作日志，旧的在前。 */
    val log: StateFlow<List<LogEntry>> = mutableLog.asStateFlow()
    private val logIds = AtomicLong()

    private data class Conditions(val permission: Boolean = false, val settled: Boolean = false, val foreground: Boolean = true) {
        val ok: Boolean get() = permission && settled && foreground
    }

    private val conditions = MutableStateFlow(Conditions())
    private val session = AtomicReference<Session?>(null)

    private inner class Session(val link: GattLink) {
        val scope = CoroutineScope(SupervisorJob(viewModelScope.coroutineContext.job) + dispatcher)
        val subscriptions = ConcurrentHashMap<CharKey, Job>()

        @Volatile
        var connected = false
    }

    fun setPermission(ready: Boolean) = change { it.copy(permission = ready) }

    fun setSettled(settled: Boolean) = change { it.copy(settled = settled) }

    fun onForeground() = change { it.copy(foreground = true) }

    /** 退到后台：断开。 */
    fun onBackground() {
        conditions.update { it.copy(foreground = false) }
        session.get()?.let { finish(it, LinkDrop(DropKind.BACKGROUND)) }
    }

    private fun change(block: (Conditions) -> Conditions) {
        conditions.update(block)
        autoConnect()
    }

    /** 页面在前台时每秒调一次：蓝牙被关掉时系统不一定回调。 */
    fun pollBluetooth() {
        val on = open != null && bluetoothOn()
        val was = mutableState.value.bluetoothOn
        mutableState.update { it.copy(bluetoothOn = on) }
        if (was && !on) session.get()?.let { finish(it, LinkDrop(DropKind.BLUETOOTH_OFF)) }
        if (on) autoConnect()
    }

    private fun autoConnect() {
        if (!mutableState.value.attempted) connect()
    }

    fun reconnect() = connect()

    fun disconnect() {
        session.get()?.let { finish(it, LinkDrop(DropKind.USER)) }
    }

    private fun connect() {
        val factory = open ?: return
        if (session.get() != null || !conditions.value.ok || !mutableState.value.bluetoothOn) return
        val s = Session(factory())
        if (!session.compareAndSet(null, s)) return
        mutableState.update {
            it.copy(
                phase = LinkPhase.CONNECTING, attempted = true, drop = null, mtu = null, phy = null,
                phyOptions = s.link.phyOptions, bond = s.link.bond(),
            )
        }
        note(LogKind.CONNECTING)
        s.scope.launch { s.link.state.collect { if (it is GattConnectionState.Disconnected && s.connected && it.reason != null) finish(s, linkLost(it)) } }
        s.scope.launch { s.link.phy.collect { phy -> if (phy != null) onPhy(s, phy) } }
        s.scope.launch {
            val services = try {
                s.link.connect()
            } catch (failure: Throwable) {
                if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                finish(s, connectFailure(failure, s.link.state.value))
                return@launch
            }
            if (session.get() !== s) return@launch
            s.connected = true
            // 刚连上就断了：上面的监听那时还不管断开，状态也不会再发一遍
            val now = s.link.state.value
            if (now is GattConnectionState.Disconnected && now.reason != null) {
                finish(s, linkLost(now))
                return@launch
            }
            onConnected(s, services)
        }
    }

    private suspend fun onConnected(s: Session, services: List<GattServiceInfo>) {
        val order = displayOrder(services)
        update(s) { old ->
            // 重新连上同一台设备：服务没变时留着刚才看的那一个和已经读到的值
            val same = old.services == services
            old.copy(
                phase = LinkPhase.CONNECTED,
                services = services,
                order = order,
                selected = old.selected.takeIf { same } ?: firstSelection(services),
                chars = if (same) old.chars else emptyMap(),
            )
        }
        note(LogKind.CONNECTED, detail = order.size.toString())
        // Android 14 起系统已经协商过，这里只是取回实际值；更早的系统按最大的请求
        val mtu = attempt { s.link.requestMtu(REQUESTED_MTU) }.getOrElse { s.link.mtu }
        update(s) { it.copy(mtu = mtu) }
        note(LogKind.MTU, detail = mtu.toString())
        s.link.refreshPhy()
        s.scope.launch { watch(s) }
        readAll(s, services, order)
    }

    /** 信号强度和配对状态，每两秒看一次。 */
    private suspend fun watch(s: Session) {
        while (true) {
            attempt { s.link.readRssi() }.onSuccess { rssi -> update(s) { it.copy(rssiDbm = rssi) } }
            onBond(s)
            delay(WATCH_MILLIS)
        }
    }

    private fun onBond(s: Session) {
        val bond = s.link.bond()
        val was = mutableState.value.bond
        if (bond == was) return
        update(s) { it.copy(bond = bond) }
        if (bond == GattBond.PAIRED) note(LogKind.PAIRED)
    }

    private fun onPhy(s: Session, phy: GattPhy) {
        if (mutableState.value.phy != phy) note(LogKind.PHY, detail = phy.label)
        update(s) { it.copy(phy = phy) }
    }

    /** 从头读一遍：先问设备自己起的名字和格式，再读值。连接没了就停。 */
    private suspend fun readAll(s: Session, services: List<GattServiceInfo>, order: List<CharKey>) {
        for (key in order) {
            val service = services[key.service].uuid
            val ch = services[key.service].characteristics[key.characteristic]
            if (USER_DESCRIPTION in ch.descriptors && characteristicName(ch.uuid) == null) {
                descriptor(s, service, ch.uuid, USER_DESCRIPTION, ch.instance)?.let { bytes ->
                    val label = String(bytes, Charsets.UTF_8).trim { it.isWhitespace() || it == '\u0000' }
                    if (label.isNotEmpty()) updateChar(s, key) { it.copy(label = label) }
                }
            }
            if (PRESENTATION_FORMAT in ch.descriptors) {
                descriptor(s, service, ch.uuid, PRESENTATION_FORMAT, ch.instance)?.let { bytes -> updateChar(s, key) { it.copy(format = BleBytes(bytes)) } }
            }
            if (ch.canRead) readNow(s, key)
            if (session.get() !== s) return
        }
    }

    private suspend fun descriptor(s: Session, service: UUID, characteristic: UUID, descriptor: UUID, instance: Int?): ByteArray? =
        attempt { s.link.readDescriptor(service, characteristic, descriptor, SLOW_MILLIS, instance) }.getOrNull()

    /** 选中一个特征，放到最上面看；能读的顺便再读一次。 */
    fun select(key: CharKey) {
        mutableState.update { it.copy(selected = key) }
        val info = mutableState.value.info(key) ?: return
        if (info.canRead && mutableState.value.charState(key).sub == SubState.OFF) read(key)
    }

    fun read(key: CharKey) {
        val s = session.get()?.takeIf { it.connected } ?: return
        s.scope.launch { readNow(s, key) }
    }

    private suspend fun readNow(s: Session, key: CharKey) {
        val (service, ch) = target(key) ?: return
        if (!claim(key, OpKind.READ)) return
        attempt { s.link.read(service, ch.uuid, SLOW_MILLIS, ch.instance) }
            .onSuccess { bytes ->
                val value = BleBytes(bytes)
                note(LogKind.READ, key, value.hex())
                updateChar(s, key) { it.received(ch.uuid, value, notified = false).copy(busy = null) }
            }
            .onFailure { fail(s, key, it) }
    }

    /** 用户点了「写入」。能读的写完再读一次，看设备真正存了什么；不能读的显示刚写的值。 */
    fun write(key: CharKey, value: BleBytes) {
        val s = session.get()?.takeIf { it.connected } ?: return
        val (service, ch) = target(key) ?: return
        if (!claim(key, OpKind.WRITE)) return
        s.scope.launch {
            attempt { s.link.write(service, ch.uuid, value.toArray(), withResponse = ch.canWrite, timeoutMs = SLOW_MILLIS, instance = ch.instance) }
                .onSuccess {
                    note(LogKind.WRITTEN, key, value.hex())
                    updateChar(s, key) { it.received(ch.uuid, value, notified = false).copy(busy = null) }
                    if (ch.canRead) readNow(s, key)
                }
                .onFailure { fail(s, key, it) }
        }
    }

    fun toggleSubscribe(key: CharKey) {
        val s = session.get()?.takeIf { it.connected } ?: return
        val (service, ch) = target(key) ?: return
        val running = s.subscriptions.remove(key)
        if (running != null) {
            // 取消收集就是停用：连接在没有别的收集者时把订阅开关写回去
            running.cancel()
            updateChar(s, key) { it.copy(sub = SubState.OFF) }
            note(LogKind.UNSUBSCRIBED, key)
            return
        }
        updateChar(s, key) { it.copy(sub = SubState.STARTING, error = null) }
        val job = s.scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext.job
            attempt {
                s.link.notifications(service, ch.uuid, ch.instance) {
                    note(LogKind.SUBSCRIBED, key)
                    updateChar(s, key) { if (it.sub == SubState.STARTING) it.copy(sub = SubState.ON) else it }
                }.collect { bytes ->
                    val value = BleBytes(bytes)
                    note(LogKind.NOTIFIED, key, value.hex())
                    updateChar(s, key) { it.received(ch.uuid, value, notified = true) }
                }
            }.onFailure {
                s.subscriptions.remove(key, self)
                updateChar(s, key) { c -> c.copy(sub = SubState.OFF) }
                fail(s, key, it)
            }
        }
        s.subscriptions[key] = job
        job.start()
    }

    fun pair() {
        val s = session.get()?.takeIf { it.connected } ?: return
        if (s.link.pair()) onBond(s)
    }

    fun setPhy(phy: GattPhy) {
        session.get()?.takeIf { it.connected }?.link?.requestPhy(phy)
    }

    // ── 内部 ──

    private fun CharState.received(uuid: UUID, bytes: BleBytes, notified: Boolean): CharState {
        val view = valueView(uuid, bytes, format)
        // 订阅前读到的那个值当曲线的起点
        val start = if (notified && trace.isEmpty()) appendTrace(emptyList(), this.view?.number) else trace
        return copy(value = bytes, view = view, error = null, trace = if (notified) appendTrace(start, view.number) else trace)
    }

    private fun target(key: CharKey) = mutableState.value.let { st -> st.info(key)?.let { st.services[key.service].uuid to it } }

    /** 这个特征没有进行中的读写时占上，返回 true。 */
    private fun claim(key: CharKey, op: OpKind): Boolean {
        while (true) {
            val st = mutableState.value
            val c = st.charState(key)
            if (c.busy != null) return false
            if (mutableState.compareAndSet(st, st.copy(chars = st.chars + (key to c.copy(busy = op, error = null))))) return true
        }
    }

    private fun update(s: Session, block: (LinkUiState) -> LinkUiState) = mutableState.update { if (session.get() === s) block(it) else it }

    private fun updateChar(s: Session, key: CharKey, block: (CharState) -> CharState) =
        update(s) { it.copy(chars = it.chars + (key to block(it.charState(key)))) }

    private fun fail(s: Session, key: CharKey, failure: Throwable) {
        val error = opError(failure, linkUp = session.get() === s)
        note(LogKind.FAILED, key, error.kind.name, error.code)
        updateChar(s, key) { it.copy(busy = null, error = error) }
    }

    private fun note(kind: LogKind, key: CharKey? = null, detail: String? = null, code: Int? = null) {
        val entry = LogEntry(logIds.incrementAndGet(), wallClock(), kind, key?.let(mutableState.value::title), detail, code)
        // 几条协程会同时记，一条一条来
        synchronized(book) { mutableLog.value = book.add(entry) }
    }

    /** 结束一次连接。读到的值留在页面上。 */
    private fun finish(s: Session, drop: LinkDrop) {
        if (!session.compareAndSet(s, null)) return
        s.link.close()
        s.scope.cancel()
        note(LogKind.DROPPED, detail = drop.kind.name, code = drop.code)
        mutableState.update { st ->
            st.copy(
                phase = if (s.connected) LinkPhase.DISCONNECTED else LinkPhase.FAILED,
                drop = drop,
                rssiDbm = null,
                chars = st.chars.mapValues { (_, c) -> c.copy(busy = null, sub = SubState.OFF) },
            )
        }
    }

    /** 跑一个 GATT 操作，失败装进 Result；只有自己的取消往外抛（超时算失败）。 */
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (failure: Throwable) {
        if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
        Result.failure(failure)
    }

    override fun onCleared() {
        session.getAndSet(null)?.let {
            it.link.close()
            it.scope.cancel()
        }
    }

    private companion object {
        const val WATCH_MILLIS = 2_000L
        const val REQUESTED_MTU = 517

        /** 加密的特征会先弹配对框，留够用户配对的时间。 */
        const val SLOW_MILLIS = 30_000L
    }
}
