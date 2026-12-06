package dev.toolbox.core.source.cellular

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.Settings
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoCdma
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoTdscdma
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrength
import android.telephony.CellSignalStrengthCdma
import android.telephony.CellSignalStrengthGsm
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.CellSignalStrengthTdscdma
import android.telephony.CellSignalStrengthWcdma
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.DataSource
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.SourceInfo
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executor

/**
 * 蜂窝信号的一次读数（不需要权限的部分）。
 *
 * @property state 飞行模式 / 没有 SIM / 无服务 / 在服务中；还不知道为 null。
 * @property mode 制式（5G SA、5G NSA、LTE……）。
 * @property primary 主读数那一路（见 [CellularMath.primary]）；不在服务中时为 null。
 * @property slotIndex 这张卡在第几个卡槽（从 0 起）；不知道为 null。
 * @property signals 在服务中时的全部各路信号（5G NSA 时有 LTE 和 NR 两路）；不在服务中时为空。
 * @property cellBandwidthsKhz 服务状态里报的各载波带宽（kHz，`ServiceState.getCellBandwidths()`），载波聚合时有几个；
 *   很多调制解调器不报，为空。
 * @property signalsNanos [signals] 是什么时候报上来的（`elapsedRealtimeNanos`，见 [CellularMath.signalNanos]）；不知道多旧时是
 *   [CellularMath.SIGNAL_TIME_UNKNOWN]。服务状态变化也会发一条读数，那时 [timestampNanos] 是新的，[signals] 却还是上一次
 *   信号回调留下的；系统缓存里读到、重放的信号也可能早就过时。要判断信号本身新不新得看这个。
 */
data class CellularReading(
    val state: CellState?,
    val mode: CellMode?,
    val primary: CellSignal?,
    val slotIndex: Int?,
    override val timestampNanos: Long,
    val signals: List<CellSignal> = emptyList(),
    val cellBandwidthsKhz: List<Int> = emptyList(),
    val signalsNanos: Long = timestampNanos,
) : Reading

/**
 * 状态栏网络图标背后的两样东西（`TelephonyDisplayInfo`）。拿不到时 [unavailable] 说明原因，两个类型为 null。
 *
 * @property networkType 系统认为数据实际走的制式（`TelephonyManager.NETWORK_TYPE_*`）。
 * @property overrideType 图标的覆盖类型（`TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_*`）：运营商规则让图标显示成
 *   5G、4G+ 等，和实际驻留的网络可以不同。
 */
data class CellDisplayReading(
    val networkType: Int? = null,
    val overrideType: Int? = null,
    val unavailable: CellDisplayUnavailable? = null,
    override val timestampNanos: Long,
) : Reading

/** 拿不到图标类型的原因。 */
enum class CellDisplayUnavailable {
    /** Android 11 及以下：普通应用要 `READ_PHONE_STATE` 才能收到，本应用不申请。 */
    OS_TOO_OLD,

    /** 登记回调时系统抛了 `SecurityException`（要「电话」权限）。 */
    NEEDS_PHONE_PERMISSION,

    /** 登记回调时出了别的错。 */
    FAILED,
}

/** 一次小区信息：本卡看得到的全部小区（已注册的和邻区）。需要精确位置权限。 */
data class CellInfoSnapshot(
    val cells: List<CellIdentityInfo>,
    override val timestampNanos: Long,
) : Reading

/**
 * 一张卡（一个卡槽）看得到的小区。
 *
 * @property slotIndex 卡槽，从 0 起。
 * @property operatorName 注册的网络名称（`getNetworkOperatorName`），没有时用卡上的运营商名称；都没有为 null。
 * @property isDataSim 是移动数据用的那张卡。
 * @property cells 最近一次的小区列表；这张卡还没有回过结果为 null。
 * @property updatedNanos [cells] 是什么时候收到的（`elapsedRealtimeNanos` 基准）。
 */
data class SimCells(
    val slotIndex: Int,
    val subscriptionId: Int,
    val operatorName: String?,
    val isDataSim: Boolean,
    val cells: List<CellIdentityInfo>?,
    val updatedNanos: Long?,
)

/**
 * 每张卡各自的小区信息。
 *
 * @property sims 有卡的卡槽，按卡槽顺序；一张卡都没有时为空。
 * @property locationOn 系统定位开关开着。关着时系统不给小区信息（列表一直为空）。
 */
data class SimCellsSnapshot(
    val sims: List<SimCells>,
    val locationOn: Boolean,
    override val timestampNanos: Long,
) : Reading

/** 蜂窝数据源没有型号、厂商可报。 */
data class CellularSourceInfo(override val name: String = "", override val vendor: String = "") : SourceInfo

/**
 * 蜂窝小区数据源。跟着「移动数据」用的那张卡（双卡时是数据卡），不需要 `READ_PHONE_STATE`。
 * 页面开着时用户切换了数据卡，[readings] 和 [cellInfo] 几秒内换到新卡（见 [dataSubscription]）。
 *
 * - [readings]：信号强度（`TelephonyCallback.SignalStrengthsListener`，Android 11 及以下用 `PhoneStateListener`）
 *   和服务状态，**不需要运行时权限**，首页和数据源页的主读数、曲线用它。信号变化时由调制解调器上报，几秒一次，
 *   不轮询。飞行模式（系统设置）、SIM 卡状态、卡槽（`SubscriptionManager` 的静态方法）都不要权限。
 * - [cellInfo]：频段、PCI、信道号、带宽、邻区，来自 `requestCellInfoUpdate`，系统要求精确位置权限
 *   （并且定位开着）。没有权限时流直接结束；页面拿到权限后才订阅。每 [CELL_INFO_MILLIS] 请求一次
 *   （系统对过于频繁的请求返回缓存）。
 * - [displayInfo]：状态栏图标背后的类型（`TelephonyDisplayInfo`），Android 12 起不要权限。
 * - 都在没有订阅者或 app 不在前台时注销（[shareWhileForeground]）。
 *
 * 日志标签 `CellularSource` 打印每次注册和注销。
 */
class CellularSource(
    context: Context,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) : DataSource<CellularReading> {
    override val key: SourceKey = DataSourceId.CELLULAR.key
    override val id = DataSourceId.CELLULAR
    override val info: CellularSourceInfo = CellularSourceInfo()

    private val app = context.applicationContext
    private val telephony: TelephonyManager? = app.getSystemService(TelephonyManager::class.java)

    // 电话回调都在这条线程上，按顺序来，不占主线程
    private val executor: Executor by lazy {
        val handler = Handler(HandlerThread("cellular").apply { start() }.looper)
        Executor { handler.post(it) }
    }

    /**
     * 移动数据用的那张卡的订阅号：订阅时先发一次，之后每 [DATA_SUB_POLL_MILLIS] 重新查一次，变了（用户在设置里
     * 切换数据卡、通话时临时切换）才再发。只在有人订阅期间查。
     *
     * 不用换卡回调：`TelephonyCallback.ActiveDataSubscriptionIdListener`（Android 12 起）和
     * `PhoneStateListener.LISTEN_ACTIVE_DATA_SUBSCRIPTION_ID_CHANGE` 在 Android 16 模拟器上注册时系统要
     * `READ_PHONE_STATE`（`TelephonyRegistry.checkListenerPermission`），本应用不申请它；系统也没有公开的
     * 换数据卡广播。查订阅号用的是 [SubscriptionManager] 的静态方法，不要权限，Android 10–16 都有
     * （`getActiveDataSubscriptionId` 从 11 起，10 上退到默认数据卡）。
     */
    private val dataSubscription: Flow<Int> = flow {
        while (true) {
            emit(dataSubscriptionId())
            delay(DATA_SUB_POLL_MILLIS)
        }
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    /** 信号读数：跟着数据卡，换了卡就注销旧卡的回调、注册新卡的。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    override val readings: SharedFlow<CellularReading> = dataSubscription
        .flatMapLatest { subId -> signalReadings(subId) }
        .shareWhileForeground(foreground, scope)

    /** 一张卡（[subId]）的信号读数；[subId] 无效时用默认的 TelephonyManager。 */
    private fun signalReadings(subId: Int): Flow<CellularReading> = callbackFlow {
        val base = telephony
        if (base == null) {
            Log.i(TAG, "没有 TelephonyManager，不注册")
            close()
            return@callbackFlow
        }
        val validSub = SubscriptionManager.isValidSubscriptionId(subId)
        val tm = if (validSub) base.createForSubscriptionId(subId) else base
        val slot = if (validSub) SubscriptionManager.getSlotIndex(subId).takeIf { it >= 0 } else null

        // 两个回调在同一条线程上按顺序来；第一次读在注册之前，所以不用加锁
        val first = runCatching { tm.signalStrength }.getOrNull()
        var signals: List<CellSignal> = runCatching { first?.toSignals() }.getOrNull().orEmpty()
        // 第一次读到的是系统缓存的那份，可能早就过时：按它自己的时间算
        var signalsNanos = first?.receivedNanos(cached = true) ?: SystemClock.elapsedRealtimeNanos()
        // 登记后系统马上把缓存的那份重放一次，第一次信号回调就是它
        var replayed = false
        var service: Int? = null
        var bandwidths: List<Int> = emptyList()
        fun publish() {
            val simState = runCatching { tm.simState }.getOrDefault(TelephonyManager.SIM_STATE_UNKNOWN)
            val state = CellularMath.stateOf(
                airplane = airplaneMode(),
                simUsable = validSub || simState == TelephonyManager.SIM_STATE_READY,
                simKnown = simState != TelephonyManager.SIM_STATE_UNKNOWN,
                serviceState = service,
                signals = signals,
            )
            trySend(CellularMath.reading(state, signals, slot, SystemClock.elapsedRealtimeNanos(), bandwidths, signalsNanos))
        }
        publish()

        val onSignal: (SignalStrength) -> Unit = {
            signals = it.toSignals()
            signalsNanos = it.receivedNanos(cached = !replayed)
            replayed = true
            publish()
        }
        val onService: (ServiceState) -> Unit = {
            service = it.state
            // 系统按位置权限裁剪 ServiceState 时只去掉注册信息和运营商名，带宽照样在
            bandwidths = runCatching { it.cellBandwidths.toList() }.getOrDefault(emptyList())
                .filter { b -> b in CellularMath.CELL_BANDWIDTH_KHZ }
            publish()
        }
        val unregister: () -> Unit = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                registerCallback(tm, onSignal, onService)
            } else {
                registerLegacyListener(tm, onSignal, onService)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "信号回调注册失败", e)
            close()
            return@callbackFlow
        }
        Log.i(TAG, "register sub=$subId slot=$slot")
        awaitClose {
            runCatching { unregister() }
            Log.i(TAG, "unregister")
        }
    }
        // 注册、第一次读都是跨进程调用，放在 IO 线程上
        .flowOn(Dispatchers.IO)

    /**
     * 状态栏网络图标背后的类型（[CellDisplayReading]），跟着数据卡。Android 12 起登记
     * `TelephonyCallback.DisplayInfoListener`，target 在 Android 12 及以上的应用不要 `READ_PHONE_STATE`；
     * 万一某台机器仍然要，发一条「拿不到」并保持订阅。更早的系统直接发一条「系统太旧」。
     * 用单独的回调对象登记，它出错不连累 [readings]。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val displayInfo: SharedFlow<CellDisplayReading> = dataSubscription
        .flatMapLatest { subId -> displayInfoUpdates(subId) }
        .shareWhileForeground(foreground, scope)

    /** 一张卡（[subId]）的图标类型；[subId] 无效时用默认的 TelephonyManager。 */
    private fun displayInfoUpdates(subId: Int): Flow<CellDisplayReading> = callbackFlow {
        val base = telephony
        if (base == null) {
            close()
            return@callbackFlow
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val tm = if (SubscriptionManager.isValidSubscriptionId(subId)) base.createForSubscriptionId(subId) else base
            val unregister = try {
                registerDisplayCallback(tm) { network, override ->
                    trySend(CellDisplayReading(network, override, timestampNanos = SystemClock.elapsedRealtimeNanos()))
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "图标类型回调登记失败", e)
                trySend(
                    CellDisplayReading(
                        unavailable = CellularMath.displayFailure(e),
                        timestampNanos = SystemClock.elapsedRealtimeNanos(),
                    ),
                )
                null
            }
            Log.i(TAG, "display register sub=$subId ok=${unregister != null}")
            awaitClose {
                unregister?.let { runCatching { it() } }
                Log.i(TAG, "display unregister")
            }
        } else {
            trySend(
                CellDisplayReading(
                    unavailable = CellDisplayUnavailable.OS_TOO_OLD,
                    timestampNanos = SystemClock.elapsedRealtimeNanos(),
                ),
            )
            awaitClose {}
        }
    }
        .flowOn(Dispatchers.IO)

    /** Android 12 起：登记图标类型的回调，返回注销的办法。 */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerDisplayCallback(tm: TelephonyManager, onInfo: (Int, Int) -> Unit): () -> Unit {
        val callback = DisplayCallback(onInfo)
        tm.registerTelephonyCallback(executor, callback)
        return { tm.unregisterTelephonyCallback(callback) }
    }

    /**
     * 小区信息。没有精确位置权限时直接结束，不抛异常。定位开关关着时系统返回空列表。跟着数据卡，换了卡就换着请求。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val cellInfo: SharedFlow<CellInfoSnapshot> = flow {
        if (telephony == null || !hasFineLocation()) {
            Log.i(TAG, "没有精确位置权限，不读小区信息")
            return@flow
        }
        emitAll(dataSubscription.flatMapLatest { subId -> cellInfoUpdates(subId) })
    }
        .shareWhileForeground(foreground, scope)

    private fun hasFineLocation(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** 一张卡（[subId]）的小区信息，每 [CELL_INFO_MILLIS] 请求一次。 */
    @SuppressLint("MissingPermission") // 下面先检查了精确位置权限
    private fun cellInfoUpdates(subId: Int): Flow<CellInfoSnapshot> = callbackFlow {
        val base = telephony
        if (base == null || !hasFineLocation()) {
            Log.i(TAG, "没有精确位置权限，不读小区信息")
            close()
            return@callbackFlow
        }
        val tm = if (SubscriptionManager.isValidSubscriptionId(subId)) base.createForSubscriptionId(subId) else base
        val callback = object : TelephonyManager.CellInfoCallback() {
            override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                trySend(CellInfoSnapshot(cellInfo.mapNotNull { it.toIdentity() }, SystemClock.elapsedRealtimeNanos()))
            }

            override fun onError(errorCode: Int, detail: Throwable?) {
                // 射频关着（飞行模式）时每次都会失败，只记一行，不打印调用栈
                Log.w(TAG, "小区信息请求失败 code=$errorCode ${detail?.message.orEmpty()}")
            }
        }
        Log.i(TAG, "cell info start sub=$subId")
        val poller = launch {
            while (isActive) {
                try {
                    tm.requestCellInfoUpdate(executor, callback)
                } catch (e: SecurityException) {
                    // 订阅期间权限被收回
                    Log.w(TAG, "没有权限读小区信息", e)
                    this@callbackFlow.close()
                    break
                } catch (e: RuntimeException) {
                    Log.w(TAG, "小区信息请求出错", e)
                }
                delay(CELL_INFO_MILLIS)
            }
        }
        awaitClose {
            poller.cancel()
            Log.i(TAG, "cell info stop")
        }
    }
        .flowOn(Dispatchers.IO)

    /**
     * 每张卡各自的小区信息（双卡时两张卡分开）。和 [cellInfo] 一样要精确位置权限，没有时流直接结束。
     *
     * 每 [CELL_INFO_MILLIS] 重新数一遍有卡的卡槽（插拔卡、切换数据卡都跟得上），再给每张卡各请求一次
     * `requestCellInfoUpdate`。数卡槽、取订阅号、取运营商名称用的都是不要权限的方法，不需要 `READ_PHONE_STATE`。
     * 每张卡回结果、每轮开始时各发一份快照。
     */
    @SuppressLint("MissingPermission") // 下面先检查了精确位置权限
    val simCells: SharedFlow<SimCellsSnapshot> = callbackFlow {
        val base = telephony
        val fine = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (base == null || !fine) {
            Log.i(TAG, "没有精确位置权限，不读各卡的小区信息")
            close()
            return@callbackFlow
        }
        val subscriptions = app.getSystemService(SubscriptionManager::class.java)
        val lock = Any()
        var sims: List<SimSlot> = emptyList()
        val latest = HashMap<Int, Pair<List<CellIdentityInfo>, Long>>() // 订阅号 → （小区，收到的时间）

        fun publish() {
            val now = SystemClock.elapsedRealtimeNanos()
            val list = synchronized(lock) {
                sims.map { s ->
                    val got = latest[s.subId]
                    SimCells(s.slot, s.subId, s.operatorName, s.isDataSim, got?.first, got?.second)
                }
            }
            trySend(SimCellsSnapshot(list, locationOn(), now))
        }

        Log.i(TAG, "sim cells start")
        val poller = launch {
            while (isActive) {
                val found = runCatching { activeSims(base, subscriptions) }
                    .onFailure { Log.w(TAG, "数卡槽出错", it) }
                    .getOrDefault(emptyList())
                synchronized(lock) {
                    sims = found
                    latest.keys.retainAll(found.mapTo(HashSet()) { it.subId })
                }
                publish()
                for (sim in found) {
                    val callback = object : TelephonyManager.CellInfoCallback() {
                        override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                            val cells = cellInfo.mapNotNull { it.toIdentity() }
                            synchronized(lock) { latest[sim.subId] = cells to SystemClock.elapsedRealtimeNanos() }
                            publish()
                        }

                        override fun onError(errorCode: Int, detail: Throwable?) {
                            Log.w(TAG, "卡槽 ${sim.slot} 小区信息请求失败 code=$errorCode ${detail?.message.orEmpty()}")
                        }
                    }
                    try {
                        base.createForSubscriptionId(sim.subId).requestCellInfoUpdate(executor, callback)
                    } catch (e: SecurityException) {
                        Log.w(TAG, "没有权限读小区信息", e)
                        this@callbackFlow.close()
                        return@launch
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "卡槽 ${sim.slot} 小区信息请求出错", e)
                    }
                }
                delay(CELL_INFO_MILLIS)
            }
        }
        awaitClose {
            poller.cancel()
            Log.i(TAG, "sim cells stop")
        }
    }
        .flowOn(Dispatchers.IO)
        .shareWhileForeground(foreground, scope)

    /** 一个有卡的卡槽。 */
    private data class SimSlot(val slot: Int, val subId: Int, val operatorName: String?, val isDataSim: Boolean)

    /** 有卡的卡槽，按卡槽顺序。 */
    private fun activeSims(base: TelephonyManager, subscriptions: SubscriptionManager?): List<SimSlot> {
        val count = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            base.activeModemCount
        } else {
            @Suppress("DEPRECATION")
            base.phoneCount
        }
        val dataSub = dataSubscriptionId()
        return (0 until count).mapNotNull { slot ->
            val subId = subscriptionIdOf(slot, subscriptions) ?: return@mapNotNull null
            val tm = base.createForSubscriptionId(subId)
            val name = listOf({ tm.networkOperatorName }, { tm.simOperatorName })
                .firstNotNullOfOrNull { read -> runCatching(read).getOrNull()?.trim()?.takeIf { it.isNotEmpty() } }
            SimSlot(slot, subId, name, subId == dataSub)
        }
    }

    /** 卡槽里那张卡的订阅号；没有卡为 null。 */
    private fun subscriptionIdOf(slot: Int, subscriptions: SubscriptionManager?): Int? {
        val id = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            SubscriptionManager.getSubscriptionId(slot)
        } else {
            @Suppress("DEPRECATION")
            subscriptions?.getSubscriptionIds(slot)?.firstOrNull() ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }
        return id.takeIf { SubscriptionManager.isValidSubscriptionId(it) }
    }

    private fun locationOn(): Boolean =
        app.getSystemService(LocationManager::class.java)?.let { LocationManagerCompat.isLocationEnabled(it) } == true

    /** Android 12 起：注册 [TelephonyCallback]，返回注销的办法。 */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerCallback(
        tm: TelephonyManager,
        onSignal: (SignalStrength) -> Unit,
        onService: (ServiceState) -> Unit,
    ): () -> Unit {
        val callback = SignalCallback(onSignal, onService)
        tm.registerTelephonyCallback(executor, callback)
        return { tm.unregisterTelephonyCallback(callback) }
    }

    /** Android 10、11：注册 [PhoneStateListener]，返回注销的办法。 */
    @Suppress("DEPRECATION")
    private fun registerLegacyListener(
        tm: TelephonyManager,
        onSignal: (SignalStrength) -> Unit,
        onService: (ServiceState) -> Unit,
    ): () -> Unit {
        val listener = LegacySignalListener(executor, onSignal, onService)
        tm.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or PhoneStateListener.LISTEN_SERVICE_STATE)
        return { tm.listen(listener, PhoneStateListener.LISTEN_NONE) }
    }

    private fun airplaneMode(): Boolean =
        runCatching { Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0 }
            .getOrDefault(false)

    /** 移动数据用的那张卡；没有时退到默认卡。都是不要权限的静态方法（Android 10 没有 `getActiveDataSubscriptionId`）。 */
    private fun dataSubscriptionId(): Int = CellularMath.dataSubscription(
        listOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) SubscriptionManager.getActiveDataSubscriptionId() else null,
            SubscriptionManager.getDefaultDataSubscriptionId(),
            SubscriptionManager.getDefaultSubscriptionId(),
        ),
    )

    private companion object {
        const val TAG = "CellularSource"

        /** 小区信息多久请求一次。屏幕亮着时系统对两秒内的重复请求返回缓存。 */
        const val CELL_INFO_MILLIS = 3_000L

        /** 多久重新查一次数据卡（和小区信息同一个节拍）。 */
        const val DATA_SUB_POLL_MILLIS = 3_000L
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private class SignalCallback(
    private val onSignal: (SignalStrength) -> Unit,
    private val onService: (ServiceState) -> Unit,
) : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener, TelephonyCallback.ServiceStateListener {
    override fun onSignalStrengthsChanged(signalStrength: SignalStrength) = onSignal(signalStrength)
    override fun onServiceStateChanged(serviceState: ServiceState) = onService(serviceState)
}

/** 图标类型单独一个回调对象（见 [CellularSource.displayInfo]）。回调给出（制式，覆盖类型）。 */
@RequiresApi(Build.VERSION_CODES.S)
private class DisplayCallback(
    private val onInfo: (Int, Int) -> Unit,
) : TelephonyCallback(), TelephonyCallback.DisplayInfoListener {
    override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) =
        onInfo(telephonyDisplayInfo.networkType, telephonyDisplayInfo.overrideNetworkType)
}

/** Android 10、11 的写法。 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
private class LegacySignalListener(
    executor: Executor,
    private val onSignal: (SignalStrength) -> Unit,
    private val onService: (ServiceState) -> Unit,
) : PhoneStateListener(executor) {
    override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
        signalStrength?.let(onSignal)
    }

    override fun onServiceStateChanged(serviceState: ServiceState?) {
        serviceState?.let(onService)
    }
}

/** 系统的信号强度 → 各路信号，范围外的值去掉。 */
internal fun SignalStrength.toSignals(): List<CellSignal> = cellSignalStrengths.mapNotNull { it.toSignal() }

/** 这份信号是什么时候报上来的；Android 11 起用它自带的时间戳（见 [CellularMath.signalNanos]）。 */
private fun SignalStrength.receivedNanos(cached: Boolean): Long = CellularMath.signalNanos(
    stampMillis = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) timestampMillis else null,
    cached = cached,
    nowNanos = SystemClock.elapsedRealtimeNanos(),
)

/** 一路信号强度 → [CellSignal]，范围外的值去掉。不认识的类型为 null。 */
internal fun CellSignalStrength.toSignal(): CellSignal? {
    return when (val s = this) {
        is CellSignalStrengthNr -> CellSignal(
            CellRat.NR,
            power = CellularMath.valid(s.ssRsrp, CellularMath.NR_SS_RSRP),
            quality = CellularMath.valid(s.ssRsrq, CellularMath.NR_SS_RSRQ),
            sinr = CellularMath.valid(s.ssSinr, CellularMath.NR_SS_SINR),
            timingAdvance = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                CellularMath.valid(s.timingAdvanceMicros, CellularMath.NR_TA)
            } else {
                null
            },
            cqi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) CellularMath.cqiOf(s.csiCqiReport) else null,
        )
        is CellSignalStrengthLte -> CellSignal(
            CellRat.LTE,
            power = CellularMath.valid(s.rsrp, CellularMath.LTE_RSRP),
            quality = CellularMath.valid(s.rsrq, CellularMath.LTE_RSRQ),
            sinr = CellularMath.valid(s.rssnr, CellularMath.LTE_RSSNR),
            timingAdvance = CellularMath.valid(s.timingAdvance, CellularMath.LTE_TA),
            cqi = CellularMath.valid(s.cqi, CellularMath.CQI),
        )
        is CellSignalStrengthWcdma -> CellSignal(
            CellRat.WCDMA,
            power = CellularMath.valid(s.dbm, CellularMath.WCDMA_RSCP),
            quality = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                CellularMath.valid(s.ecNo, CellularMath.WCDMA_EC_NO)
            } else {
                null
            },
        )
        is CellSignalStrengthTdscdma -> CellSignal(CellRat.TDSCDMA, CellularMath.valid(s.rscp, CellularMath.TDSCDMA_RSCP))
        is CellSignalStrengthGsm -> CellSignal(
            CellRat.GSM,
            CellularMath.valid(s.dbm, CellularMath.GSM_RSSI),
            timingAdvance = CellularMath.valid(s.timingAdvance, CellularMath.GSM_TA),
        )
        is CellSignalStrengthCdma -> CellSignal(CellRat.CDMA, CellularMath.valid(s.dbm, CellularMath.CDMA_RSSI))
        else -> null
    }
}

/**
 * 系统的小区信息 → 小区身份，范围外的值去掉。CDMA 没有这些字段，只记制式、是否注册和信号。
 * 同时带上这个小区自己的信号强度和服务关系（邻区也有）。
 */
@Suppress("DEPRECATION") // CellInfoCdma：CDMA 网络已经关停，类标为过时，老机型上仍可能报告
internal fun CellInfo.toIdentity(): CellIdentityInfo? {
    val connection = CellularMath.connectionOf(cellConnectionStatus)
    return when (this) {
        is CellInfoLte -> cellIdentity.let { id ->
            CellIdentityInfo(
                CellRat.LTE,
                isRegistered,
                bands = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) id.bands.toList() else emptyList(),
                pci = CellularMath.valid(id.pci, CellularMath.LTE_PCI),
                channel = CellularMath.valid(id.earfcn, CellularMath.EARFCN),
                bandwidthKhz = CellularMath.valid(id.bandwidth, CellularMath.LTE_BANDWIDTH_KHZ),
                cellId = CellularMath.valid(id.ci.toLong(), CellularMath.LTE_ECI),
                areaCode = CellularMath.valid(id.tac, CellularMath.LTE_TAC),
                mcc = CellularMath.plmnPart(id.mccString, 3..3),
                mnc = CellularMath.plmnPart(id.mncString, 2..3),
                signal = cellSignalStrength.toSignal(),
                connection = connection,
            )
        }
        is CellInfoNr -> (cellIdentity as? CellIdentityNr)?.let { id ->
            CellIdentityInfo(
                CellRat.NR,
                isRegistered,
                bands = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) id.bands.toList() else emptyList(),
                pci = CellularMath.valid(id.pci, CellularMath.NR_PCI),
                channel = CellularMath.valid(id.nrarfcn, CellularMath.NR_ARFCN),
                cellId = CellularMath.valid(id.nci, CellularMath.NR_NCI),
                areaCode = CellularMath.valid(id.tac, CellularMath.NR_TAC),
                mcc = CellularMath.plmnPart(id.mccString, 3..3),
                mnc = CellularMath.plmnPart(id.mncString, 2..3),
                signal = cellSignalStrength.toSignal(),
                connection = connection,
            )
        }
        is CellInfoWcdma -> cellIdentity.let { id ->
            CellIdentityInfo(
                CellRat.WCDMA,
                isRegistered,
                pci = CellularMath.valid(id.psc, CellularMath.WCDMA_PSC),
                channel = CellularMath.valid(id.uarfcn, CellularMath.UARFCN),
                cellId = CellularMath.valid(id.cid.toLong(), CellularMath.UTRAN_CID),
                areaCode = CellularMath.valid(id.lac, CellularMath.LAC),
                mcc = CellularMath.plmnPart(id.mccString, 3..3),
                mnc = CellularMath.plmnPart(id.mncString, 2..3),
                signal = cellSignalStrength.toSignal(),
                connection = connection,
            )
        }
        is CellInfoTdscdma -> cellIdentity.let { id ->
            CellIdentityInfo(
                CellRat.TDSCDMA,
                isRegistered,
                pci = CellularMath.valid(id.cpid, CellularMath.TDSCDMA_CPID),
                channel = CellularMath.valid(id.uarfcn, CellularMath.TDSCDMA_UARFCN),
                cellId = CellularMath.valid(id.cid.toLong(), CellularMath.UTRAN_CID),
                areaCode = CellularMath.valid(id.lac, CellularMath.LAC),
                mcc = CellularMath.plmnPart(id.mccString, 3..3),
                mnc = CellularMath.plmnPart(id.mncString, 2..3),
                signal = cellSignalStrength.toSignal(),
                connection = connection,
            )
        }
        is CellInfoGsm -> cellIdentity.let { id ->
            CellIdentityInfo(
                CellRat.GSM,
                isRegistered,
                pci = CellularMath.valid(id.bsic, CellularMath.GSM_BSIC),
                channel = CellularMath.valid(id.arfcn, CellularMath.GSM_ARFCN),
                cellId = CellularMath.valid(id.cid.toLong(), CellularMath.GSM_CID),
                areaCode = CellularMath.valid(id.lac, CellularMath.LAC),
                mcc = CellularMath.plmnPart(id.mccString, 3..3),
                mnc = CellularMath.plmnPart(id.mncString, 2..3),
                signal = cellSignalStrength.toSignal(),
                connection = connection,
            )
        }
        is CellInfoCdma -> CellIdentityInfo(
            CellRat.CDMA,
            isRegistered,
            signal = cellSignalStrength.toSignal(),
            connection = connection,
        )
        else -> null
    }
}
