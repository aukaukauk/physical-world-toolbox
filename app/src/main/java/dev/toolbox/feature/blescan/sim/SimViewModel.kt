package dev.toolbox.feature.blescan.sim

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.GattHost
import dev.toolbox.core.bleperipheral.HostKey
import dev.toolbox.core.bleperipheral.HostState
import dev.toolbox.core.bleperipheral.HostStats
import dev.toolbox.core.bleperipheral.PeripheralAdvertiser
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.flag
import dev.toolbox.core.settings.put
import dev.toolbox.feature.blescan.link.appendTrace
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 手机模拟一台蓝牙设备：先开 GATT server、加好服务，再发可连接的广播。
 *
 * 改数值不用重开；换种类、改服务或广播内容要重开一次，连着的设备会断开。
 * 离开这一档、退到后台都停。所有方法在主线程上调。
 */
class SimViewModel(
    private val host: GattHost,
    private val advertiser: PeripheralAdvertiser,
    private val store: SimStore,
    present: Boolean,
    private val bluetoothOn: () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val mutableState = MutableStateFlow(
        SimUiState(
            present = present,
            bluetoothOn = present && bluetoothOn(),
            customReady = false,
            config = SimConfig(
                kind = options.choice(OptionKey.SIM_KIND, SimKind.HEART),
                withName = options.flag(OptionKey.SIM_NAME, false),
                custom = emptyList(),
            ),
        ),
    )
    val state: StateFlow<SimUiState> = mutableState.asStateFlow()

    private var permissionReady = false
    private var positions = emptyList<HostKey>()

    /** 这一轮已经把广播交给了广播器。 */
    private var advertising = false

    /** 广播被系统停下、又没有设备连着，连续几秒了。 */
    private var pausedTicks = 0

    init {
        viewModelScope.launch {
            val saved = withContext(io) { store.load() }
            // 加载期间可以模拟其他种类。不能把示例当成已保存的自定义服务开放给编辑器或广播器。
            val custom = saved ?: DEFAULT_CUSTOM
            positions = customKeys(custom)
            mutableState.update { it.copy(config = it.config.copy(custom = custom), customReady = true) }
        }
        viewModelScope.launch { host.state.collect(::onHost) }
        viewModelScope.launch { advertiser.state.collect(::onAdvertiser) }
    }

    fun setPermission(ready: Boolean) {
        permissionReady = ready
        if (!ready) stop()
    }

    fun toggle() {
        if (mutableState.value.running) stop() else start()
    }

    private fun start() {
        val st = mutableState.value
        // 删完最后一个特征或切到空配置时，也走和开始按钮相同的条件。
        if (!st.hasServices) return stop()
        if (!st.present || !permissionReady || !bluetoothOn()) return
        advertising = false
        pausedTicks = 0
        if (advertiser.state.value !is AdvertiserState.Idle) advertiser.stop()
        mutableState.update { it.copy(phase = SimPhase.STARTING, failure = null, stats = HostStats()) }
        host.open(simServices(st.config))
        // 当场就开好或失败的，状态流可能看不出变化，这里补一次
        onHost(host.state.value)
    }

    fun stop() = end(null)

    private fun end(failure: AdvertiseFailure?) {
        if (!mutableState.value.running) return
        mutableState.update { it.copy(phase = SimPhase.OFF, failure = failure, stats = HostStats()) }
        advertising = false
        advertiser.stop()
        host.close()
    }

    private fun onHost(s: HostState) {
        if (!mutableState.value.running) return
        when (s) {
            is HostState.Open -> {
                absorb(s.stats)
                if (!advertising) {
                    advertising = true
                    // 前一轮还没关好时要等一两秒，那会儿改的值 server 收不到，开好了补一遍
                    publish(mutableState.value.config, notify = false)
                    advertiser.start(simAdvertisement(mutableState.value.config))
                    onAdvertiser(advertiser.state.value)
                }
            }
            HostState.Failed -> end(AdvertiseFailure.INTERNAL)
            HostState.Closed, HostState.Opening -> Unit
        }
    }

    /** 对方写进来的值也显示在列表里。 */
    private fun absorb(stats: HostStats) = mutableState.update { st ->
        // 读取只更新计数，不应重放已有写入。本机编辑后，对方重写相同字节仍要显示新值。
        if (st.config.kind != SimKind.CUSTOM || stats.writes == st.stats.writes) {
            return@update st.copy(stats = stats)
        }
        val custom = st.config.custom.mapIndexed { i, item ->
            val key = positions[i]
            val write = stats.written[key]
            if (write != null && st.stats.written[key] != write) item.copy(value = write.value) else item
        }
        st.copy(stats = stats, config = st.config.copy(custom = custom))
    }

    private fun onAdvertiser(a: AdvertiserState) {
        if (!mutableState.value.running || !advertising) return
        when (a) {
            is AdvertiserState.Advertising -> mutableState.update { it.copy(phase = SimPhase.ON) }
            is AdvertiserState.Failed -> end(a.reason)
            else -> Unit
        }
    }

    /** 页面开着时每秒调一次：查蓝牙开关、给订阅的设备发值、往曲线后面加一个点。 */
    fun tick() {
        val on = mutableState.value.present && bluetoothOn()
        if (!on) end(null)
        mutableState.update { it.copy(bluetoothOn = on) }
        val st = mutableState.value
        if (st.phase != SimPhase.ON) return
        mutableState.update { it.copy(trace = appendTrace(it.trace, simValue(it.config))) }
        if (sendsEverySecond(st.config.kind)) publish(st.config)
        // 有的手机在设备连上以后停掉广播，断开了也不恢复：没有设备时等两秒，还停着就重新发
        pausedTicks = if (advertiser.state.value is AdvertiserState.Paused && st.stats.devices == 0) pausedTicks + 1 else 0
        if (pausedTicks >= 2) {
            pausedTicks = 0
            advertiser.start(simAdvertisement(st.config))
        }
    }

    private fun publish(config: SimConfig, notify: Boolean = true) {
        simServices(config).forEachIndexed { s, service ->
            service.characteristics.forEachIndexed { c, ch ->
                host.publish(HostKey(s, c), ch.value, notify = notify && ch.notify)
            }
        }
    }

    // ── 设置 ──

    fun setKind(kind: SimKind) {
        if (kind == mutableState.value.config.kind) return
        change { it.copy(kind = kind) }
        options.put(OptionKey.SIM_KIND, kind)
    }

    fun stepHeart(delta: Int) = change { it.copy(heartRate = (it.heartRate + delta).coerceIn(HEART_RANGE)) }

    fun stepBattery(delta: Int) = change { it.copy(battery = (it.battery + delta).coerceIn(PERCENT_RANGE)) }

    fun stepTemperature(delta: Int) = change { it.copy(temperature = (it.temperature + delta).coerceIn(TEMPERATURE_RANGE)) }

    fun stepHumidity(delta: Int) = change { it.copy(humidity = (it.humidity + delta).coerceIn(PERCENT_RANGE)) }

    fun setWithName(value: Boolean) {
        change { it.copy(withName = value) }
        options.put(OptionKey.SIM_NAME, value)
    }

    fun select(index: Int) = mutableState.update { it.copy(selected = index) }

    /** 照抄一台设备的广播，切到「自定义」。[advert] 为 null 是不再照抄。 */
    fun copyAdvert(advert: CopiedAdvert?) = change { it.copy(kind = SimKind.CUSTOM, copied = advert) }

    /** 改第 [index] 个特征；[index] 等于个数时是新加一个。 */
    fun save(index: Int, item: SimCharacteristic) {
        val state = mutableState.value
        if (!state.customReady) return
        val list = state.config.custom.toMutableList()
        if (index in list.indices) list[index] = item else if (list.size < MAX_CUSTOM) list += item else return
        setCustom(list, index)
    }

    fun delete(index: Int) {
        val state = mutableState.value
        if (!state.customReady) return
        val list = state.config.custom.toMutableList()
        if (index !in list.indices) return
        list.removeAt(index)
        setCustom(list, (index - 1).coerceAtLeast(0))
    }

    private fun setCustom(list: List<SimCharacteristic>, selected: Int) {
        store.save(list)
        positions = customKeys(list)
        change { it.copy(custom = list) }
        mutableState.update { it.copy(selected = selected.coerceIn(0, (list.size - 1).coerceAtLeast(0))) }
    }

    /** 换设置：正在模拟时，只是值变了就直接换值，别的要重开。 */
    private fun change(block: (SimConfig) -> SimConfig) {
        val before = mutableState.value
        val config = block(before.config)
        if (config == before.config) return
        mutableState.update {
            it.copy(config = config, trace = if (config.kind == before.config.kind) it.trace else emptyList(), failure = null)
        }
        if (!before.running) return
        val sameServices = sameShape(simServices(before.config), simServices(config))
        if (sameServices && simAdvertisement(before.config) == simAdvertisement(config)) publish(config) else start()
    }

    override fun onCleared() {
        advertiser.stop()
        host.close()
    }
}
