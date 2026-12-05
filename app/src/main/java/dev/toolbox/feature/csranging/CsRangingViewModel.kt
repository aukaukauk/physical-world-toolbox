package dev.toolbox.feature.csranging

import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.bleperipheral.AdvertiseSpec
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.PeripheralAdvertiser
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.uwb.RateMeter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 蓝牙测距页的 ViewModel。
 *
 * - 系统低于 Android 16、没有 Channel Sounding 特性：[usable] 为假，页面不申请权限，这里也不建 [CsPort]。
 * - 权限到位、页面展开完（[setActive]）才建 [CsPort]、听测距服务的可用性。
 * - 发起方：「找对端」订阅蓝牙扫描数据源、列出候选；点一台以后停扫描，连接、配对、开测距会话（[pick]）。
 * - 响应方：「开始」发一组带本应用标记的可连接广播，别的什么都不做（测距服务由系统蓝牙栈提供）。
 * - 停止、退到后台、离开页面（页面调 [stop]）、蓝牙被关、ViewModel 清掉时全部停下，最后一次读数留着。
 *
 * 扫描、蓝牙开关、定时检查挂在 [state] 的上游，页面不收集时不跑；测距和广播的回调在 ViewModel 的作用域里一直听。
 * 所有方法在主线程上调。
 *
 * @param createPort 第一次用到时才建（Android 16 起的 `CsRanger`）。
 * @param scans 蓝牙扫描数据源的快照；本机没有低功耗蓝牙时为 null。
 * @param bluetoothOn 读系统蓝牙开关（不需要权限）。
 * @param nanos 和读数时间戳同一基准（`SystemClock.elapsedRealtimeNanos()`）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CsRangingViewModel(
    hasFeature: Boolean,
    private val createPort: () -> CsPort,
    private val advertiser: PeripheralAdvertiser,
    private val scans: Flow<BleScanSnapshot>?,
    private val bluetoothOn: () -> Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
    private val nanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val pollMillis: Long = BLUETOOTH_POLL_MILLIS,
    private val tickMillis: Long = TICK_MILLIS,
) : ViewModel() {

    private val initialSupport = csSupport(sdkInt, hasFeature)

    /** 系统版本和硬件都够：页面据此决定要不要申请权限。 */
    val usable: Boolean = initialSupport == CsSupport.CHECKING

    private val core = MutableStateFlow(CsUiState(support = initialSupport, bluetoothOn = usable && bluetoothOn()))
    private val rate = RateMeter()

    // 以下字段只在主线程上读写
    private var port: CsPort? = null
    private var active = false
    private var linkJob: Job? = null

    private val bluetooth: Flow<Boolean> =
        if (!usable) {
            flowOf(false)
        } else {
            flow {
                while (true) {
                    emit(bluetoothOn())
                    delay(pollMillis)
                }
            }.distinctUntilChanged().onEach(::onBluetooth)
        }

    /** 发起方在找对端、蓝牙开着、权限到位时才订阅扫描。 */
    private val scanning: Flow<Unit> = core
        .map { active && it.role == CsRole.INITIATOR && it.phase == CsPhase.SCANNING && it.bluetoothOn }
        .distinctUntilChanged()
        .flatMapLatest { on -> if (on && scans != null) scans else emptyFlow() }
        .map { snapshot -> onSnapshot(snapshot) }

    /** 定时检查（对端丢失、上次读数多久以前、刷新率）的时刻；顺带让扫描跟着页面的收集开关。 */
    private val clock: Flow<Long> = channelFlow {
        launch { scanning.collect { } }
        while (true) {
            val now = nanos()
            core.update { it.copy(session = it.session.tick(now)) }
            send(now)
            delay(tickMillis)
        }
    }

    val state: StateFlow<CsUiState> = combine(core, bluetooth, clock) { s, bt, now ->
        s.copy(
            bluetoothOn = bt,
            ageNanos = s.session.reading?.let { (now - it.receivedNanos).coerceAtLeast(0L) },
            rateHz = if (s.phase.ranging) rate.hz(now) else null,
        )
    }.stateInScreen(viewModelScope, core.value)

    init {
        // 响应方的广播器：没发出去、被系统停了都要换成失败
        viewModelScope.launch {
            advertiser.state.collect { adv -> core.update { it.copy(session = it.session.onAdvertiser(adv)) } }
        }
    }

    /** 权限到位、页面展开完时由页面置 true；收回权限、开始离开时置 false。 */
    fun setActive(value: Boolean) {
        if (!usable || value == active) return
        active = value
        if (value) {
            port().watchAvailability()
        } else {
            stop()
            port?.unwatchAvailability()
        }
    }

    /** 「暂时不让用」之后再问一次测距服务。 */
    fun retry() {
        if (!active) return
        val p = port ?: return
        p.unwatchAvailability()
        core.update { it.copy(support = CsSupport.CHECKING) }
        p.watchAvailability()
    }

    fun selectRole(role: CsRole) {
        val s = core.value
        if (role == s.role || s.running) return
        core.update { it.copy(role = role, session = CsSession(reading = it.session.reading), candidates = emptyList(), scan = null) }
    }

    /** 主按钮：发起方「找对端 / 停止」，响应方「开始 / 停止」。 */
    fun toggle() = if (core.value.running) stop() else start()

    private fun start() {
        val s = core.value
        if (!active || !s.canStart || s.running || !bluetoothOn()) return
        when (s.role) {
            CsRole.INITIATOR -> core.update {
                it.copy(session = it.session.startScan(), candidates = emptyList(), scan = null, scanFailure = null)
            }
            CsRole.RESPONDER -> {
                core.update { it.copy(session = it.session.advertise()) }
                advertiser.start(AdvertiseSpec(BleAdData(serviceUuids = listOf(CS_MARKER_UUID)), connectable = true))
                // 广播器可能当场失败，而且和上一次失败的值相等：状态流不会再发，这里自己归约一次
                core.update { it.copy(session = it.session.onAdvertiser(advertiser.state.value)) }
            }
        }
    }

    /** 发起方在列表里点了一台：停扫描，连接、配对、开测距会话，一步失败就停在失败。 */
    fun pick(candidate: CsCandidate) {
        val s = core.value
        val p = port
        if (s.phase != CsPhase.SCANNING || p == null) return
        val address = candidate.address
        core.update { it.copy(session = it.session.pick(address), candidates = emptyList(), scan = null) }
        linkJob?.cancel()
        linkJob = viewModelScope.launch {
            val result = p.connectAndBond(address) { core.update { it.copy(session = it.session.connected()) } }
            core.update { it.copy(session = it.session.bonded(result)) }
            if (core.value.phase != CsPhase.STARTING) {
                p.stop()
                return@launch
            }
            rate.reset()
            if (!p.startRanging(address)) {
                core.update { it.copy(session = it.session.sessionUnavailable()) }
                p.stop()
            }
        }
    }

    /** 停止（点停止、退到后台、离开页面、蓝牙被关）。可以重复调用；已经失败的不清掉原因。 */
    fun stop() {
        linkJob?.cancel()
        linkJob = null
        port?.stop()
        when (advertiser.state.value) {
            AdvertiserState.Idle, is AdvertiserState.Failed -> Unit
            else -> advertiser.stop()
        }
        rate.reset()
        core.update { if (it.running) it.copy(session = it.session.stop(), candidates = emptyList(), scan = null) else it }
    }

    private fun port(): CsPort = port ?: createPort().also { created ->
        port = created
        viewModelScope.launch { created.events.collect(::onEvent) }
    }

    private fun onEvent(event: CsEvent) {
        if (event is CsEvent.Availability) {
            val support = csAvailability(event.value)
            core.update { it.copy(support = support) }
            if (support != CsSupport.READY) stop()
            return
        }
        if (event is CsEvent.Result) rate.add(event.reading.receivedNanos)
        val before = core.value.phase
        core.update { it.copy(session = it.session.on(event)) }
        // 会话自己结束了（对端停、不支持、系统停）：连接也放掉
        if (before.ranging && !core.value.phase.ranging) {
            linkJob?.cancel()
            linkJob = null
            port?.stop()
            rate.reset()
        }
    }

    private fun onSnapshot(snapshot: BleScanSnapshot) {
        core.update {
            if (it.phase != CsPhase.SCANNING) {
                it
            } else {
                it.copy(scan = snapshot.state, scanFailure = snapshot.failureCode, candidates = csCandidates(snapshot.devices))
            }
        }
    }

    private fun onBluetooth(on: Boolean) {
        core.update { it.copy(bluetoothOn = on) }
        if (on) return
        // 系统关蓝牙时已经收回了广播和连接，这里只把状态归位
        val adv = advertiser.state.value
        if (adv !is AdvertiserState.Idle && adv !is AdvertiserState.Failed) advertiser.onBluetoothOff()
        stop()
    }

    override fun onCleared() {
        linkJob?.cancel()
        port?.stop()
        port?.unwatchAvailability()
        advertiser.stop()
    }

    companion object {
        /** 页面开着时多久查一次蓝牙开关。 */
        const val BLUETOOTH_POLL_MILLIS = 1_000L

        /** 定时检查的间隔。 */
        const val TICK_MILLIS = 250L
    }
}
