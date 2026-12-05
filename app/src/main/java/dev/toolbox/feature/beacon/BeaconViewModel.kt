package dev.toolbox.feature.beacon

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiseInterval
import dev.toolbox.core.bleperipheral.AdvertiseSpec
import dev.toolbox.core.bleperipheral.AdvertiseTxPower
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.PeripheralAdvertiser
import dev.toolbox.core.bleperipheral.isActive
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * 信标发射页的 ViewModel：管填的内容（读回 / 存下）、蓝牙开关、开始和停止广播。
 *
 * 蓝牙中途被关掉系统不回调，页面开着时每秒查一次开关，关了就让广播器归位。
 * 所有方法在主线程上调。
 *
 * @param hasBle 本机有低功耗蓝牙。
 * @param bluetoothOn 读系统蓝牙开关（不需要权限）。
 * @param clock 和广播器的开始时刻同一基准（`SystemClock.elapsedRealtime()`）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BeaconViewModel(
    private val advertiser: PeripheralAdvertiser,
    private val store: BeaconStore,
    hasBle: Boolean,
    private val bluetoothOn: () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val random: Random = Random.Default,
    private val pollMillis: Long = BLUETOOTH_POLL_MILLIS,
) : ViewModel() {

    /** 填的内容和由它算出的结果放在一起，内容变了才重算。 */
    private data class Editor(val draft: BeaconDraft, val plan: BeaconPlan, val loaded: Boolean, val revision: Int)

    private val present = hasBle
    private val editor = MutableStateFlow(BeaconDraft().let { Editor(it, planBeacon(it), loaded = false, revision = 0) })
    private val toSave = MutableStateFlow<BeaconDraft?>(null)

    // 只在主线程上读写
    private var permissionReady = false

    private val bluetooth: Flow<Boolean> =
        if (!present) {
            flowOf(false)
        } else {
            flow {
                while (true) {
                    emit(bluetoothOn())
                    delay(pollMillis)
                }
            }.distinctUntilChanged().onEach { on -> if (!on) onBluetoothOff() }
        }

    private val elapsed: Flow<Long> = advertiser.state
        .map { (it as? AdvertiserState.Advertising)?.sinceMillis }
        .distinctUntilChanged()
        .flatMapLatest { since ->
            if (since == null) {
                flowOf(0L)
            } else {
                flow {
                    while (true) {
                        emit(((clock() - since) / 1000).coerceAtLeast(0))
                        delay(1000)
                    }
                }
            }
        }

    val state: StateFlow<BeaconUiState> = combine(editor, bluetooth, advertiser.state, elapsed) { e, bt, adv, seconds ->
        BeaconUiState(present, bt, e.draft, e.plan, adv, seconds, e.loaded, e.revision)
    }.stateInScreen(
        viewModelScope,
        // 第一帧就是真实的开关状态，蓝牙关着时不会先闪一下正常的页面
        BeaconUiState(present, present && bluetoothOn()),
    )

    init {
        viewModelScope.launch {
            val saved = withContext(io) { store.load() }
            val draft = saved ?: freshBeaconDraft(random)
            editor.value = Editor(draft, planBeacon(draft), loaded = true, revision = editor.value.revision + 1)
            if (saved == null) toSave.value = draft
        }
        // 一个协程按顺序写盘，后改的不会被先改的盖掉
        viewModelScope.launch {
            toSave.filterNotNull().collect { draft -> withContext(io) { store.save(draft) } }
        }
    }

    /** 权限闸门的结果；权限没了就停。 */
    fun setPermissionReady(ready: Boolean) {
        permissionReady = ready
        if (!ready) stop()
    }

    /** 「开始广播 ↔ 停止」。 */
    fun toggle() {
        if (advertiser.state.value.isActive) stop() else start()
    }

    private fun start() {
        val e = editor.value
        if (!present || !permissionReady || !e.loaded) return
        if (!bluetoothOn()) return
        val adv = advertiser.state.value
        if (adv is AdvertiserState.Failed && adv.reason == AdvertiseFailure.UNSUPPORTED) return
        val plan = e.plan as? BeaconPlan.Ready ?: return
        advertiser.start(AdvertiseSpec(plan.ad, BEACON_CONNECTABLE, e.draft.interval, e.draft.txPower))
    }

    /** 停止广播（离开页面、锁屏、点「停止」）。可以重复调用；已经失败的不清掉原因。 */
    fun stop() {
        when (advertiser.state.value) {
            AdvertiserState.Idle, is AdvertiserState.Failed -> Unit
            else -> advertiser.stop()
        }
    }

    private fun onBluetoothOff() {
        val adv = advertiser.state.value
        if (adv.isActive || adv is AdvertiserState.Paused) advertiser.onBluetoothOff()
    }

    // ── 改内容：广播中、还没读回存档时不收 ──

    fun selectFormat(format: BeaconFormat) = edit { it.copy(format = format) }

    fun setUuid(text: String) = edit { it.copy(uuid = filterUuidInput(text)) }

    fun setMajor(text: String) = edit { it.copy(major = filterUInt16Input(text)) }

    fun setMinor(text: String) = edit { it.copy(minor = filterUInt16Input(text)) }

    fun setNamespace(text: String) = edit { it.copy(namespace = filterHexInput(text, 20)) }

    fun setInstance(text: String) = edit { it.copy(instance = filterHexInput(text, 12)) }

    fun setCompanyId(text: String) = edit { it.copy(companyId = filterHexInput(text, 4)) }

    fun setPayload(text: String) = edit { it.copy(payload = filterPayloadInput(text)) }

    fun stepMeasuredPower(delta: Int) =
        edit { it.copy(measuredPowerDbm = (it.measuredPowerDbm + delta).coerceIn(MEASURED_POWER_MIN, MEASURED_POWER_MAX)) }

    fun selectInterval(interval: AdvertiseInterval) = edit { it.copy(interval = interval) }

    fun selectTxPower(power: AdvertiseTxPower) = edit { it.copy(txPower = power) }

    /** 「换一个 UUID」：输入框跟着重建。 */
    fun regenerateUuid() = edit(rebuildFields = true) { it.copy(uuid = randomBeaconUuid(random)) }

    /** Eddystone 的「换一组」：命名空间和实例一起换。 */
    fun regenerateEddystone() =
        edit(rebuildFields = true) { it.copy(namespace = randomHex(random, 10), instance = randomHex(random, 6)) }

    private fun edit(rebuildFields: Boolean = false, change: (BeaconDraft) -> BeaconDraft) {
        val e = editor.value
        if (!e.loaded || advertiser.state.value.isActive) return
        val next = change(e.draft)
        if (next == e.draft) return
        editor.value = Editor(next, planBeacon(next), loaded = true, revision = if (rebuildFields) e.revision + 1 else e.revision)
        toSave.value = next
    }

    override fun onCleared() {
        advertiser.stop()
    }

    companion object {
        /** 页面开着时多久查一次蓝牙开关。 */
        const val BLUETOOTH_POLL_MILLIS = 1_000L
    }
}
