package dev.toolbox.feature.gatt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.gatt.GattClient
import dev.toolbox.core.gatt.GattConnectionState
import dev.toolbox.core.gatt.GattStatusException
import dev.toolbox.core.source.bluetooth.BluetoothScanSource
import dev.toolbox.feature.blescan.stableSignalOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * GATT 浏览器。
 *
 * - 选设备（[GattStage.PICK]）：权限到位、页面展开完、在前台、没按停止时订阅蓝牙扫描数据源，只列可连接的设备。
 *   点一台就停扫描、在本页切到连接（[pick]）；返回键断开并回到列表（[backToPick]）。
 * - 连接（[GattStage.DEVICE]）：每次连接用一个新的 [GattClient]（[Session]），所有 GATT 操作走它自己的队列。
 *   带地址进来的页面在条件都满足时自动连一次；之后断开（用户、退后台、对方、超时）都不自动重连，等用户点「重新连接」。
 * - 退到后台（[onBackground]）、页面开始离开（[onLeaving]）、ViewModel 清掉时都断开并释放 [GattClient]。
 *   连接协程挂在 [Session.scope] 上，取消即释放连接（`GattQueue` 在取消时放弃整条连接），转场中快速返回不会留下连接。
 * - 写入只在用户点「写入」时发生（[write]），订阅只在用户点开关时（[toggleSubscribe]）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GattViewModel(
    context: Context,
    private val scanner: BluetoothScanSource?,
    initialAddress: String?,
    hasBle: Boolean,
) : ViewModel() {

    private val app = context.applicationContext
    private val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter

    private val _state = MutableStateFlow(
        GattUiState(
            present = hasBle && adapter != null,
            bluetoothOn = adapter?.isEnabled == true,
            stage = if (initialAddress == null) GattStage.PICK else GattStage.DEVICE,
            address = initialAddress,
        ),
    )
    val state: StateFlow<GattUiState> = _state.asStateFlow()

    /** 页面条件：权限、展开完、在前台、没在离开。 */
    private data class Conditions(
        val permission: Boolean = false,
        val settled: Boolean = false,
        val foreground: Boolean = true,
        val leaving: Boolean = false,
    ) {
        val ok: Boolean get() = permission && settled && foreground && !leaving
    }

    private val conditions = MutableStateFlow(Conditions())
    private val session = AtomicReference<Session?>(null)
    private val logIds = AtomicLong()

    /** 选设备列表带回差的信号顺序（见 [stableSignalOrder]）。只在收集扫描快照的那个协程里读写。 */
    private var pickOrder: List<String> = emptyList()

    /** 一次连接：一个 [GattClient] 和挂在它上面的全部协程。 */
    private inner class Session(val client: GattClient) {
        val scope = CoroutineScope(SupervisorJob(viewModelScope.coroutineContext.job) + Dispatchers.Default)

        @Volatile var connected = false
        val subscriptions = ConcurrentHashMap<CharKey, Job>()
    }

    init {
        // 蓝牙开关：在前台时每秒查一次（读开关不需要权限）
        viewModelScope.launch {
            conditions.map { it.foreground && !it.leaving }.distinctUntilChanged().flatMapLatest { on ->
                if (on) adapterTicks() else emptyFlow()
            }.collect { onBluetooth(it) }
        }
        // 选设备时扫描
        if (scanner != null) {
            viewModelScope.launch {
                combine(conditions, _state.map { it.stage == GattStage.PICK && it.scanRunning && it.bluetoothOn }.distinctUntilChanged()) { c, scan ->
                    c.ok && scan
                }.distinctUntilChanged().flatMapLatest { on -> if (on) scanner.readings else emptyFlow() }.collect { snapshot ->
                    // 排序带回差，信号差不多的几台不会每秒换位置；只在这一个协程里读写
                    pickOrder = stableSignalOrder(pickOrder, snapshot.devices.filter { it.connectable })
                    val (rows, capped) = pickRows(snapshot.devices, signalOrder = pickOrder)
                    _state.update { s ->
                        if (s.stage != GattStage.PICK) s else s.copy(scan = snapshot.state, scanFailure = snapshot.failureCode, candidates = rows, candidatesCapped = capped)
                    }
                }
            }
        }
    }

    private fun adapterTicks() = flow {
        while (true) {
            emit(adapter?.isEnabled == true)
            delay(ADAPTER_POLL_MILLIS)
        }
    }

    private fun onBluetooth(on: Boolean) {
        val was = _state.value.bluetoothOn
        _state.update { it.copy(bluetoothOn = on) }
        if (!on && was) {
            session.get()?.let { finish(it, LinkDrop(DropKind.BLUETOOTH_OFF)) }
            _state.update { it.copy(candidates = emptyList(), scan = null) }
        }
        if (on) maybeAutoConnect()
    }

    // ── 页面条件 ──

    fun setPermission(ready: Boolean) = setConditions { it.copy(permission = ready) }

    fun setSettled(settled: Boolean) = setConditions { it.copy(settled = settled) }

    private fun setConditions(change: (Conditions) -> Conditions) {
        conditions.update(change)
        maybeAutoConnect()
    }

    /** 退到后台（Activity ON_STOP）：断开并释放；回到前台不自动重连。 */
    fun onBackground() {
        conditions.update { it.copy(foreground = false) }
        session.get()?.let { finish(it, LinkDrop(DropKind.BACKGROUND)) }
    }

    fun onForeground() {
        conditions.update { it.copy(foreground = true) }
        maybeAutoConnect()
    }

    /** 页面开始离开（返回的转场开始）：立即断开，之后不再连。 */
    fun onLeaving() {
        conditions.update { it.copy(leaving = true) }
        session.get()?.let { finish(it, LinkDrop(DropKind.USER)) }
    }

    /** 带地址进来、还没连过时，条件一满足就连一次。 */
    private fun maybeAutoConnect() {
        val s = _state.value
        if (s.stage == GattStage.DEVICE && !s.attempted && s.bluetoothOn && s.present && conditions.value.ok) connect()
    }

    // ── 选设备 ──

    fun toggleScan() = _state.update { it.copy(scanRunning = !it.scanRunning) }

    fun pick(row: PickRow) {
        if (_state.value.stage != GattStage.PICK) return
        _state.update {
            it.copy(
                stage = GattStage.DEVICE, fromPicker = true, address = row.address, name = row.name, rssiDbm = row.rssiDbm,
                attempted = false, link = LinkPhase.IDLE, drop = null,
            )
        }
        maybeAutoConnect()
    }

    /** 断开，回到选设备列表（扫描随之继续）。 */
    fun backToPick() {
        session.get()?.let { finish(it, LinkDrop(DropKind.USER)) }
        _state.update {
            GattUiState(present = it.present, bluetoothOn = it.bluetoothOn, stage = GattStage.PICK, scanRunning = true)
        }
    }

    // ── 连接 ──

    fun reconnect() {
        if (_state.value.linkActive) return
        connect()
    }

    fun disconnect() {
        session.get()?.let { finish(it, LinkDrop(DropKind.USER)) }
    }

    @SuppressLint("MissingPermission") // 页面过了权限闸门才会走到这里；SecurityException 另外接住
    private fun connect() {
        val address = _state.value.address ?: return
        if (session.get() != null || !conditions.value.ok) return
        if (adapter?.isEnabled != true) return
        val s = Session(GattClient(app, address))
        if (!session.compareAndSet(null, s)) return
        val name = _state.value.name ?: try {
            adapter.getRemoteDevice(address).name
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        _state.update {
            it.copy(
                name = name, link = LinkPhase.CONNECTING, attempted = true, drop = null, mtu = null,
                services = emptyList(), expanded = emptySet(), selected = null, chars = emptyMap(),
            )
        }
        Log.i(TAG, "connect …${address.takeLast(5)}")
        s.scope.launch { s.client.state.collect { onClientState(s, it) } }
        s.scope.launch {
            val services = try {
                s.client.connect()
            } catch (failure: Throwable) {
                if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                Log.i(TAG, "connect failed: $failure")
                finish(s, connectFailure(failure, s.client.state.value), failed = true)
                return@launch
            }
            if (session.get() !== s) return@launch
            s.connected = true
            _state.update { it.copy(link = LinkPhase.CONNECTED, services = services, expanded = defaultExpanded(services)) }
            // MTU：Android 14 起系统已经协商过，这里只是取回实际值；更早的系统按 517 请求
            val mtu = attempt { s.client.requestMtu(REQUESTED_MTU) }.getOrElse { s.client.mtu }
            _state.update { if (session.get() === s) it.copy(mtu = mtu) else it }
            // 连接后的信号强度：定时读，和其他请求排同一个队列。外设回了错误码就下次再试，连接没了就停
            while (true) {
                val result = attempt { s.client.readRssi() }
                result.onSuccess { rssi -> _state.update { if (session.get() === s) it.copy(rssiDbm = rssi) else it } }
                if (result.exceptionOrNull().let { it != null && it !is GattStatusException }) break
                delay(RSSI_PERIOD_MILLIS)
            }
        }
    }

    private fun onClientState(s: Session, state: GattConnectionState) {
        if (session.get() !== s) return
        when (state) {
            GattConnectionState.Connecting -> _state.update { it.copy(link = LinkPhase.CONNECTING) }
            GattConnectionState.Discovering -> _state.update { it.copy(link = LinkPhase.DISCOVERING) }
            GattConnectionState.Connected -> Unit
            // 连上以前的失败由 connect() 的异常处理（那里能分出超时）
            is GattConnectionState.Disconnected -> if (s.connected && state.reason != null) finish(s, linkLost(state))
        }
    }

    /** 结束一次连接：释放 [GattClient]、取消它的协程，界面停在「已断开 / 连接失败」并写明原因。 */
    private fun finish(s: Session, drop: LinkDrop, failed: Boolean = false) {
        if (!session.compareAndSet(s, null)) return
        s.client.close()
        s.scope.cancel()
        Log.i(TAG, "finish $drop")
        val phase = if (failed && !s.connected) LinkPhase.FAILED else LinkPhase.DISCONNECTED
        _state.update { st ->
            st.copy(
                link = phase,
                drop = drop,
                chars = st.chars.mapValues { (_, c) ->
                    c.copy(busy = null, sub = SubState.OFF, descriptors = c.descriptors.mapValues { (_, d) -> d.copy(busy = false) })
                },
            )
        }
    }

    // ── 树 ──

    fun toggleService(index: Int) = _state.update {
        it.copy(expanded = if (index in it.expanded) it.expanded - index else it.expanded + index)
    }

    fun setAllExpanded(expanded: Boolean) = _state.update {
        it.copy(expanded = if (expanded) it.services.indices.toSet() else emptySet())
    }

    fun select(key: CharKey) = _state.update { it.copy(selected = if (it.selected == key) null else key) }

    // ── 读、写、订阅 ──

    fun read(key: CharKey) {
        val (s, svc, ch) = target(key) ?: return
        if (!claim(key, OpKind.READ)) return
        s.scope.launch {
            attempt { s.client.read(svc, ch, OP_TIMEOUT_MILLIS) }
                .onSuccess { bytes ->
                    val sample = ValueSample(bytes, System.currentTimeMillis(), notified = false)
                    updateChar(s, key) { it.copy(busy = null, value = sample, error = null, errorOp = null) }
                }
                .onFailure { failure -> fail(s, key, OpKind.READ, failure) }
        }
    }

    /** 用户点了「写入」。[bytes] 已在页面上按 [checkWrite] 校验过。 */
    fun write(key: CharKey, bytes: ByteArray, withResponse: Boolean) {
        val (s, svc, ch) = target(key) ?: return
        if (!claim(key, OpKind.WRITE)) return
        s.scope.launch {
            val timeout = if (withResponse) OP_TIMEOUT_MILLIS else SHORT_TIMEOUT_MILLIS
            attempt { s.client.write(svc, ch, bytes, withResponse, timeout) }
                .onSuccess {
                    val done = WriteDone(bytes.size, withResponse, System.currentTimeMillis(), hexText(bytes, WRITE_ECHO_BYTES))
                    updateChar(s, key) { it.copy(busy = null, lastWrite = done, error = null, errorOp = null) }
                }
                .onFailure { failure -> fail(s, key, OpKind.WRITE, failure) }
        }
    }

    fun toggleSubscribe(key: CharKey) {
        val (s, svc, ch) = target(key) ?: return
        val running = s.subscriptions.remove(key)
        if (running != null) {
            // 取消收集：GattClient 在没有别的收集者时写 CCCD 停用
            running.cancel()
            updateChar(s, key) { it.copy(sub = SubState.OFF) }
            return
        }
        updateChar(s, key) { it.copy(sub = SubState.STARTING, error = null, errorOp = null) }
        val job = s.scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext.job
            attempt {
                s.client.notifications(svc, ch) {
                    updateChar(s, key) { c -> if (c.sub == SubState.STARTING) c.copy(sub = SubState.ON) else c }
                }.collect { bytes ->
                    val now = System.currentTimeMillis()
                    val entry = LogEntry(logIds.incrementAndGet(), now, bytes)
                    updateChar(s, key) { c -> c.copy(value = ValueSample(bytes, now, notified = true), log = appendLog(c.log, entry)) }
                }
            }.onFailure { failure ->
                s.subscriptions.remove(key, self)
                fail(s, key, OpKind.SUBSCRIBE, failure)
            }
        }
        s.subscriptions[key] = job
        job.start()
    }

    fun clearLog(key: CharKey) = _state.update { st ->
        st.chars[key]?.let { st.copy(chars = st.chars + (key to it.copy(log = emptyList()))) } ?: st
    }

    fun readDescriptor(key: CharKey, descriptor: UUID) {
        val (s, svc, ch) = target(key) ?: return
        val current = _state.value.charState(key).descriptors[descriptor]
        if (current?.busy == true) return
        updateChar(s, key) { it.copy(descriptors = it.descriptors + (descriptor to DescriptorState(busy = true, value = current?.value))) }
        s.scope.launch {
            val result = attempt { s.client.readDescriptor(svc, ch, descriptor, OP_TIMEOUT_MILLIS) }
            val now = System.currentTimeMillis()
            val linkUp = session.get() === s
            updateChar(s, key) { c ->
                val d = result.fold(
                    { DescriptorState(value = ValueSample(it, now, notified = false)) },
                    { DescriptorState(value = current?.value, error = opError(it, linkUp)) },
                )
                c.copy(descriptors = c.descriptors + (descriptor to d))
            }
        }
    }

    // ── 工具 ──

    private data class Target(val session: Session, val service: UUID, val characteristic: UUID)

    /** 已连接时，这个特征的服务和特征 UUID；没连上为 null。 */
    private fun target(key: CharKey): Target? {
        val s = session.get() ?: return null
        val st = _state.value
        if (st.link != LinkPhase.CONNECTED) return null
        val service = st.services.getOrNull(key.service) ?: return null
        val ch = service.characteristics.getOrNull(key.characteristic) ?: return null
        return Target(s, service.uuid, ch.uuid)
    }

    /** 这个特征没有进行中的读写时占上，返回 true。 */
    private fun claim(key: CharKey, op: OpKind): Boolean {
        var claimed = false
        _state.update { st ->
            val c = st.charState(key)
            if (c.busy != null) {
                claimed = false
                st
            } else {
                claimed = true
                st.copy(chars = st.chars + (key to c.copy(busy = op, error = null, errorOp = null)))
            }
        }
        return claimed
    }

    private fun updateChar(s: Session, key: CharKey, change: (CharState) -> CharState) {
        _state.update { st ->
            // 已经换了新连接：旧连接迟到的结果不再写进界面
            val current = session.get()
            if (current != null && current !== s) st else st.copy(chars = st.chars + (key to change(st.charState(key))))
        }
    }

    private fun fail(s: Session, key: CharKey, op: OpKind, failure: Throwable) {
        val error = opError(failure, linkUp = session.get() === s)
        Log.i(TAG, "$op failed: $failure")
        updateChar(s, key) { c ->
            c.copy(busy = null, error = error, errorOp = op, sub = if (op == OpKind.SUBSCRIBE) SubState.OFF else c.sub)
        }
    }

    /** 跑一个 GATT 操作，失败装进 Result；只有页面自己的取消继续往外抛（超时算失败）。 */
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (failure: Throwable) {
        if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
        Result.failure(failure)
    }

    override fun onCleared() {
        session.getAndSet(null)?.let {
            it.client.close()
            it.scope.cancel()
        }
    }

    private companion object {
        const val TAG = "GattBrowser"
        const val ADAPTER_POLL_MILLIS = 1_000L
        const val RSSI_PERIOD_MILLIS = 2_000L
        const val REQUESTED_MTU = 517

        /** 读、有应答写、读描述符：加密特征会先弹配对框，留够用户配对的时间。 */
        const val OP_TIMEOUT_MILLIS = 30_000L
        const val SHORT_TIMEOUT_MILLIS = 5_000L
        const val WRITE_ECHO_BYTES = 16
    }
}
