package dev.toolbox.feature.blescan.classic

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 蓝牙扫描页「可配对」那一档的 ViewModel：一轮接一轮地做经典蓝牙的设备发现，把系统报来的设备并成一张表。
 *
 * - 没有经典蓝牙（[link] 为 null）：页面上没有「可配对」这一档。
 * - 不自动开始：发现一轮要十几秒，期间本机连着的蓝牙耳机可能断续，用户切到「可配对」或点「开始扫描」时才开始。
 * - 一轮结束（系统报结束，或者 [roundTimeoutMillis] 内一直没报、自己取消）后隔 [roundGapMillis] 开下一轮，直到用户停止。
 * - 系统当场拒绝开始：停下来，[BtClassicUiState.failed] 为真；再点开始时重试。
 * - 蓝牙被关：停下来，页面换成原因；打开后不自动开始。
 * - 系统广播挂在 [state] 的上游：页面不收集（离开、退到后台）一秒后取消发现、注销接收器。
 * - 有连接权限时把已配对的设备并进表里，没在发现里见到的也列出来。
 *
 * 所有公开方法在主线程上调；设备表只留在内存里。
 */
class BtClassicViewModel(
    private val link: BtClassicLink?,
    private val roundTimeoutMillis: Long = ROUND_TIMEOUT_MILLIS,
    private val roundGapMillis: Long = ROUND_GAP_MILLIS,
) : ViewModel() {

    private val session = MutableStateFlow(BtSession(present = link != null, bluetoothOn = link?.bluetoothOn() ?: false))

    // 以下字段只在主线程上读写
    private var scanReady = false
    private var rounds: Job? = null

    /** 系统报「这一轮结束了」时放一个进来；只留最新的一个。 */
    private val roundEnded = Channel<Unit>(Channel.CONFLATED)

    /** 页面收集期间接收系统广播；开始收集时先对一遍蓝牙开关和已配对设备，停止收集时把扫描停掉。 */
    private val wire: Flow<Unit> =
        if (link == null) {
            flowOf(Unit)
        } else {
            flow {
                emit(Unit)
                onBluetooth(link.bluetoothOn())
                try {
                    link.events.collect(::onEvent)
                } finally {
                    stop()
                }
            }
        }

    val state: StateFlow<BtClassicUiState> =
        combine(session, wire) { s, _ -> s.toUi() }.stateInScreen(viewModelScope, session.value.toUi())

    /**
     * 两道权限闸门的结果。
     *
     * @param scan 「附近设备」到位（Android 11 及以下是精确位置加定位开关），可以做发现；没了就停。
     * @param connect 连接权限到位（Android 11 及以下不需要申请，恒为 true），读得到已配对设备。
     */
    fun setPermissions(scan: Boolean, connect: Boolean) {
        scanReady = scan
        if (!scan) stop()
        if (connect != session.value.connect) {
            session.update { it.copy(connect = connect) }
            refreshBonded()
        }
    }

    /** 主按钮：「开始扫描 ↔ 停止扫描」。 */
    fun toggle() {
        if (session.value.running) stop() else start()
    }

    /** 点一行进详情；null 回到列表。表里没有的地址不理。 */
    fun select(address: String?) {
        session.update { s -> s.copy(selected = address?.let(::btKey)?.takeIf { it in s.devices }) }
    }

    /** 向开着详情的那台设备查服务（SDP）。结果由系统广播回来；查不到时页面上那一块保持不显示。 */
    fun fetchServices() {
        val s = session.value
        val address = s.selected ?: return
        if (!s.connect || !s.bluetoothOn) return
        link?.fetchUuids(address)
    }

    /** 停止扫描（用户点了停止、切回「周围设备」、权限没了、页面不再收集）。已经见到的设备留在表里。 */
    fun stop() {
        rounds?.cancel()
        rounds = null
        if (!session.value.running) return
        link?.stop()
        session.update { it.copy(running = false) }
    }

    /** 开始扫描（用户切到「可配对」、点了开始）；已经在扫就不动。 */
    fun start() {
        val l = link ?: return
        if (!scanReady || rounds?.isActive == true) return
        if (!l.bluetoothOn()) {
            onBluetooth(false)
            return
        }
        session.update { it.copy(running = true, failed = false) }
        rounds = viewModelScope.launch {
            while (true) {
                // 上一轮迟到的「结束」不算进这一轮
                roundEnded.tryReceive()
                if (!l.start()) {
                    session.update { it.copy(running = false, failed = true) }
                    return@launch
                }
                session.update { s ->
                    val round = s.round + 1
                    s.copy(round = round, devices = s.devices.pruned(round, keep = s.selected))
                }
                // 每轮开头对一遍已配对设备：可能刚在系统设置里配对或取消了
                refreshBonded()
                val finished = withTimeoutOrNull(roundTimeoutMillis) { roundEnded.receive() }
                // 系统一直没报结束：自己取消这一轮
                if (finished == null) l.stop()
                session.update { it.copy(roundsDone = it.roundsDone + 1) }
                delay(roundGapMillis)
            }
        }
    }

    private fun onEvent(event: BtEvent) {
        when (event) {
            is BtEvent.Found -> session.update { s ->
                // 没在扫描时（比如系统设置页在发现）的广播不收，免得没点开始列表就自己长出来
                if (s.running) s.copy(devices = s.devices.seen(event.device, s.round)) else s
            }
            BtEvent.DiscoveryStarted -> Unit
            BtEvent.DiscoveryFinished -> roundEnded.trySend(Unit)
            is BtEvent.Adapter -> onBluetooth(event.on)
            is BtEvent.Name -> patch(BtSighting(event.address, name = event.name))
            is BtEvent.Uuids -> patch(BtSighting(event.address, uuids = event.uuids))
            is BtEvent.Bond -> {
                patch(BtSighting(event.address, bond = event.bond))
                // 刚配对上的可能还不在表里
                if (event.bond == BtBond.BONDED) refreshBonded()
            }
        }
    }

    private fun patch(sighting: BtSighting) = session.update { it.copy(devices = it.devices.updated(sighting)) }

    private fun onBluetooth(on: Boolean) {
        if (!on) stop()
        session.update { it.copy(bluetoothOn = on) }
        if (on) refreshBonded()
    }

    /** 换上系统现在的已配对设备表；读不到（没有连接权限、蓝牙关着）时表不动。 */
    private fun refreshBonded() {
        if (!session.value.connect) return
        val bonded = link?.bonded() ?: return
        session.update { it.copy(devices = it.devices.withBonded(bonded)) }
    }

    companion object {
        /**
         * 一轮发现最多等多久。系统的一轮是查询约 12 秒再加一段问设备名的时间，正常都会自己报结束；
         * 等到这个时长还没报就取消，开下一轮。
         */
        const val ROUND_TIMEOUT_MILLIS = 30_000L

        /** 一轮结束到下一轮开始之间隔多久：紧接着再开，系统有时会拒绝。 */
        const val ROUND_GAP_MILLIS = 1_000L
    }
}
