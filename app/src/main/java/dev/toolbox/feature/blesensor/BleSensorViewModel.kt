package dev.toolbox.feature.blesensor

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.PeripheralAdvertiser
import dev.toolbox.core.bleperipheral.isActive
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update

/**
 * BLE 传感器页的 ViewModel：读气压、照度、电量，点「开始」后先开 GATT 服务端、加好服务，再发一组可连接的广播
 * （服务端开不起来就退成不可连接、只带 BTHome 的广播），每秒按读数换广播内容、给订阅了的设备发通知。
 *
 * 读数只在页面可见且权限就绪（[setActive]）时订阅；蓝牙开关每秒查一次（中途被关系统不回调）。
 * 这些都挂在 [state] 的上游，页面不收集时不跑。所有方法在主线程上调。
 *
 * @param pressure 气压（hPa）；本机没有气压计为 null。
 * @param light 照度（lx）；本机没有光线传感器为 null。
 * @param battery 电量（%）；拿不到为 null。
 * @param ticks 每秒一拍：换广播内容、发通知、取气压的一秒平均。测试里手动发。
 * @param nanos 和读数时间戳同一基准（`SystemClock.elapsedRealtimeNanos()`），用来丢掉订阅前别的页面留下的旧读数。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BleSensorViewModel(
    private val pressure: Flow<SensorSample>?,
    private val light: Flow<SensorSample>?,
    private val battery: Flow<Int?>?,
    private val advertiser: PeripheralAdvertiser,
    private val server: SensorServer,
    hasBle: Boolean,
    private val bluetoothOn: () -> Boolean,
    private val ticks: Flow<Unit> = everySecond(),
    private val nanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val pollMillis: Long = BLUETOOTH_POLL_MILLIS,
) : ViewModel() {

    /** ViewModel 自己管的那部分状态；广播器、服务端、蓝牙开关的状态另外合进来。 */
    private data class Model(
        val running: Boolean = false,
        val pressureHpa: Double? = null,
        val lux: Double? = null,
        val batteryPercent: Int? = null,
        val packetId: Int? = null,
        val updates: Int = 0,
        val sentPayload: BleBytes? = null,
        val connectable: Boolean = false,
    )

    private val initial = BleSensorUiState(
        bluetoothLe = hasBle,
        hasPressure = pressure != null,
        hasLight = light != null,
        bluetoothOn = false,
    )
    private val present = initial.present
    private val model = MutableStateFlow(Model())
    private val active = MutableStateFlow(false)

    // 以下字段只在主线程上读写
    private var permissionReady = false
    private val mean = IntervalMean()
    private val publisher = BtHomePublisher()
    private var tick = 0L

    /** 这一轮已经把广播交给了广播器（服务端开好或开失败以后只交一次）。 */
    private var advertiseRequested = false

    /** 上一次看到的读数设备数，用来认「最后一台断开」。 */
    private var lastReaderCount = 0

    /**
     * 请广播器恢复以后，到第几拍还是暂停就改成重开一组；没有待查的为 null。
     * 系统收回了整组广播（不只是暂停）时恢复不了，这时只能用当前内容重开。
     */
    private var resumeCheckTick: Long? = null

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

    /** 读数：只在 [active] 时订阅。气压是连续的，先丢掉订阅前的旧读数；照度变了才报，旧的那条就是当前值，留着。 */
    private val readings: Flow<Any?> = active.flatMapLatest { on ->
        if (!on) {
            emptyFlow()
        } else {
            val since = nanos()
            merge(
                pressure?.filter { it.timestampNanos >= since }?.onEach { mean.add(it.value.toDouble()) } ?: emptyFlow(),
                light?.onEach { s -> model.update { it.copy(lux = s.value.toDouble()) } } ?: emptyFlow(),
                battery?.onEach { level -> model.update { it.copy(batteryPercent = level) } } ?: emptyFlow(),
                ticks.onEach { onTick() },
            )
        }
    }

    /** 服务端和广播器的状态变化要在这一轮里接着做的事；页面收集状态时跑。 */
    private val reactions: Flow<Unit> = flow {
        merge(
            server.state.onEach(::onServerState),
            advertiser.state.onEach(::onAdvertiserState),
            readings,
        ).collect { }
    }

    private val driver: Flow<Unit> = flow {
        emit(Unit)
        reactions.collect { }
    }

    val state: StateFlow<BleSensorUiState> =
        combine(model, advertiser.state, server.state, bluetooth, driver) { m, adv, srv, bt, _ ->
            initial.copy(
                bluetoothOn = bt,
                running = m.running,
                advertiser = adv,
                server = srv,
                pressureHpa = m.pressureHpa,
                lux = m.lux,
                batteryPercent = m.batteryPercent,
                packetId = m.packetId,
                updates = m.updates,
                sentPayload = m.sentPayload,
                connectable = m.connectable,
            )
        }.stateInScreen(
            viewModelScope,
            // 第一帧就是真实的开关状态，蓝牙关着时不会先闪一下正常的页面
            initial.copy(bluetoothOn = present && bluetoothOn()),
        )

    /** 权限闸门的结果；权限没了就停。 */
    fun setPermissionReady(ready: Boolean) {
        permissionReady = ready
        if (!ready) stop()
    }

    /** 读数订阅开关：权限就绪且页面打开转场走完时为真。 */
    fun setActive(on: Boolean) {
        active.value = on
    }

    /** 「开始 ↔ 停止」。 */
    fun toggle() {
        if (model.value.running) stop() else start()
    }

    private fun start() {
        if (!present || !permissionReady || !bluetoothOn()) return
        val adv = advertiser.state.value
        if ((adv as? AdvertiserState.Failed)?.reason == AdvertiseFailure.UNSUPPORTED) return
        // 上一轮留下的失败原因在开始新一轮时清掉
        if (adv !is AdvertiserState.Idle) advertiser.stop()
        advertiseRequested = false
        lastReaderCount = 0
        resumeCheckTick = null
        publisher.reset()
        model.update { it.copy(running = true, packetId = null, updates = 0, sentPayload = null, connectable = false) }
        server.open(hasPressure = pressure != null, hasLight = light != null)
        // 服务端是同步失败的（拿不到服务端）时，状态流可能不再变化，这里补一次
        onServerState(server.state.value)
    }

    /** 停止（离开页面、锁屏、点「停止」、权限没了）。先停广播再关服务端。可以重复调用；广播失败的原因保留显示。 */
    fun stop() {
        if (!model.value.running) return
        model.update { it.copy(running = false, packetId = null, sentPayload = null, connectable = false) }
        advertiseRequested = false
        lastReaderCount = 0
        resumeCheckTick = null
        val adv = advertiser.state.value
        if (adv.isActive || adv is AdvertiserState.Paused) advertiser.stop()
        server.close()
    }

    private fun onBluetoothOff() {
        if (!model.value.running) return
        model.update { it.copy(running = false, packetId = null, sentPayload = null, connectable = false) }
        advertiseRequested = false
        lastReaderCount = 0
        resumeCheckTick = null
        val adv = advertiser.state.value
        if (adv.isActive || adv is AdvertiserState.Paused) advertiser.onBluetoothOff()
        server.close()
    }

    private fun onServerState(s: ServerState) {
        if (!model.value.running) return
        when (s) {
            is ServerState.Open -> {
                if (!advertiseRequested) startAdvertising(connectable = true)
                val count = s.readers.size
                // 有设备连着时系统可能暂停了广播；最后一台读数设备断开时请它恢复，不循环重试
                if (lastReaderCount > 0 && count == 0 && advertiser.state.value is AdvertiserState.Paused) {
                    advertiser.resume()
                    // 至少隔满一秒再查，给系统回调留时间
                    resumeCheckTick = tick + 2
                }
                lastReaderCount = count
            }
            ServerState.Failed -> if (!advertiseRequested) startAdvertising(connectable = false)
            ServerState.Closed, ServerState.Opening -> Unit
        }
    }

    private fun onAdvertiserState(a: AdvertiserState) {
        // 广播没发出去：这一轮结束，服务端也关掉，失败原因留在页面上
        if (model.value.running && advertiseRequested && a is AdvertiserState.Failed) {
            model.update { it.copy(running = false, packetId = null, sentPayload = null, connectable = false) }
            advertiseRequested = false
            lastReaderCount = 0
            resumeCheckTick = null
            server.close()
        }
    }

    private fun startAdvertising(connectable: Boolean) {
        advertiseRequested = true
        val payload = publisher.offer(currentReadings()) ?: return
        model.update {
            it.copy(packetId = publisher.packetId, updates = 0, sentPayload = BleBytes(payload), connectable = connectable)
        }
        advertiser.start(sensorAdvertisement(payload, connectable))
    }

    private fun onTick() {
        tick++
        if (pressure != null) {
            val p = mean.take()
            model.update { it.copy(pressureHpa = p) }
        }
        val m = model.value
        if (!m.running) return
        server.publish(m.pressureHpa, m.lux, tick)
        checkResumed(m.connectable)
        val adv = advertiser.state.value
        // 广播组还没建好时换不了内容，等它开始发了再比
        if (!advertiseRequested || (adv !is AdvertiserState.Advertising && adv !is AdvertiserState.Paused)) return
        val payload = publisher.offer(currentReadings()) ?: return
        advertiser.update(sensorAdvertisement(payload, m.connectable).data)
        model.update { it.copy(packetId = publisher.packetId, updates = it.updates + 1, sentPayload = BleBytes(payload)) }
    }

    /** 恢复请求发出一秒多以后仍是暂停、也没有设备连着：广播组已被系统收回，用上一次的内容重开一组，只试这一次。 */
    private fun checkResumed(connectable: Boolean) {
        val due = resumeCheckTick ?: return
        if (tick < due) return
        resumeCheckTick = null
        val readers = (server.state.value as? ServerState.Open)?.readers ?: return
        if (advertiser.state.value !is AdvertiserState.Paused || readers.isNotEmpty()) return
        val payload = publisher.lastPayload ?: return
        advertiser.start(sensorAdvertisement(payload, connectable))
    }

    private fun currentReadings(): BtHomeReadings {
        val m = model.value
        return BtHomeReadings(batteryPercent = m.batteryPercent, pressureHpa = m.pressureHpa, lux = m.lux)
    }

    override fun onCleared() {
        advertiser.stop()
        server.close()
    }

    companion object {
        /** 页面开着时多久查一次蓝牙开关。 */
        const val BLUETOOTH_POLL_MILLIS = 1_000L

        /** 默认的节拍：每秒一次。 */
        fun everySecond(): Flow<Unit> = flow {
            while (true) {
                delay(1_000)
                emit(Unit)
            }
        }
    }
}
