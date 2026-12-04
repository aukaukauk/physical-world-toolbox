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
 */
data class CellularReading(
    val state: CellState?,
    val mode: CellMode?,
    val primary: CellSignal?,
    val slotIndex: Int?,
    override val timestampNanos: Long,
) : Reading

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
 * 页面开着时用户切换了数据卡，[readings] 和 [cellInfo] 换到新卡（见 [dataSubscription]）。
 *
 * - [readings]：信号强度（`TelephonyCallback.SignalStrengthsListener`，Android 11 及以下用 `PhoneStateListener`）
 *   和服务状态，**不需要运行时权限**，首页和数据源页的主读数、曲线用它。信号变化时由调制解调器上报，几秒一次，
 *   不轮询。飞行模式（系统设置）、SIM 卡状态、卡槽（`SubscriptionManager` 的静态方法）都不要权限。
 * - [cellInfo]：频段、PCI、信道号、带宽、邻区，来自 `requestCellInfoUpdate`，系统要求精确位置权限
 *   （并且定位开着）。没有权限时流直接结束；页面拿到权限后才订阅。每 [CELL_INFO_MILLIS] 请求一次
 *   （系统对过于频繁的请求返回缓存）。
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
     * 移动数据用的那张卡的订阅号：订阅时先发一次，系统换了数据卡（用户在设置里切换、通话时临时切换）再发一次。
     * 只在有人订阅期间监听：Android 12 起用 `TelephonyCallback.ActiveDataSubscriptionIdListener`，
     * Android 10、11 用 `PhoneStateListener.LISTEN_ACTIVE_DATA_SUBSCRIPTION_ID_CHANGE`，都不要权限；
     * 注册不上时退回每 [DATA_SUB_POLL_MILLIS] 重新查一次。
     */
    private val dataSubscription: Flow<Int> = callbackFlow {
        trySend(dataSubscriptionId())
        val onChange: (Int) -> Unit = { reported -> trySend(dataSubscriptionId(reported)) }
        val unregister: (() -> Unit)? = telephony?.let { tm ->
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    registerDataSubCallback(tm, onChange)
                } else {
                    registerLegacyDataSubListener(tm, onChange)
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "数据卡变化监听注册失败，改为定时查", e)
                null
            }
        }
        val poller = if (unregister == null) {
            launch {
                while (isActive) {
                    delay(DATA_SUB_POLL_MILLIS)
                    trySend(dataSubscriptionId())
                }
            }
        } else {
            null
        }
        awaitClose {
            unregister?.let { runCatching(it) }
            poller?.cancel()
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
        var signals: List<CellSignal> = runCatching { tm.signalStrength?.toSignals() }.getOrNull().orEmpty()
        var service: Int? = null
        fun publish() {
            val simState = runCatching { tm.simState }.getOrDefault(TelephonyManager.SIM_STATE_UNKNOWN)
            val state = CellularMath.stateOf(
                airplane = airplaneMode(),
                simUsable = validSub || simState == TelephonyManager.SIM_STATE_READY,
                simKnown = simState != TelephonyManager.SIM_STATE_UNKNOWN,
                serviceState = service,
                signals = signals,
            )
            trySend(CellularMath.reading(state, signals, slot, SystemClock.elapsedRealtimeNanos()))
        }
        publish()

        val onSignal: (SignalStrength) -> Unit = {
            signals = it.toSignals()
            publish()
        }
        val onService: (ServiceState) -> Unit = {
            service = it.state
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

    /** Android 12 起：监听移动数据换卡，返回注销的办法。 */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerDataSubCallback(tm: TelephonyManager, onChange: (Int) -> Unit): () -> Unit {
        val callback = DataSubCallback(onChange)
        tm.registerTelephonyCallback(executor, callback)
        return { tm.unregisterTelephonyCallback(callback) }
    }

    /** Android 10、11：监听移动数据换卡，返回注销的办法。 */
    @Suppress("DEPRECATION")
    private fun registerLegacyDataSubListener(tm: TelephonyManager, onChange: (Int) -> Unit): () -> Unit {
        val listener = LegacyDataSubListener(executor, onChange)
        tm.listen(listener, PhoneStateListener.LISTEN_ACTIVE_DATA_SUBSCRIPTION_ID_CHANGE)
        return { tm.listen(listener, PhoneStateListener.LISTEN_NONE) }
    }

    private fun airplaneMode(): Boolean =
        runCatching { Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0 }
            .getOrDefault(false)

    /**
     * 移动数据用的那张卡；没有时退到默认卡。都是不要权限的静态方法。
     * [reported] 是换卡回调报来的订阅号，排在最前（Android 10 没有 `getActiveDataSubscriptionId`）。
     */
    private fun dataSubscriptionId(reported: Int? = null): Int = CellularMath.dataSubscription(
        listOf(
            reported,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) SubscriptionManager.getActiveDataSubscriptionId() else null,
            SubscriptionManager.getDefaultDataSubscriptionId(),
            SubscriptionManager.getDefaultSubscriptionId(),
        ),
    )

    private companion object {
        const val TAG = "CellularSource"

        /** 小区信息多久请求一次。屏幕亮着时系统对两秒内的重复请求返回缓存。 */
        const val CELL_INFO_MILLIS = 3_000L

        /** 换卡监听注册不上时，多久重新查一次数据卡。 */
        const val DATA_SUB_POLL_MILLIS = 5_000L
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private class DataSubCallback(
    private val onChange: (Int) -> Unit,
) : TelephonyCallback(), TelephonyCallback.ActiveDataSubscriptionIdListener {
    override fun onActiveDataSubscriptionIdChanged(subId: Int) = onChange(subId)
}

/** Android 10、11 的写法。 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
private class LegacyDataSubListener(
    executor: Executor,
    private val onChange: (Int) -> Unit,
) : PhoneStateListener(executor) {
    override fun onActiveDataSubscriptionIdChanged(subId: Int) = onChange(subId)
}

@RequiresApi(Build.VERSION_CODES.S)
private class SignalCallback(
    private val onSignal: (SignalStrength) -> Unit,
    private val onService: (ServiceState) -> Unit,
) : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener, TelephonyCallback.ServiceStateListener {
    override fun onSignalStrengthsChanged(signalStrength: SignalStrength) = onSignal(signalStrength)
    override fun onServiceStateChanged(serviceState: ServiceState) = onService(serviceState)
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

/** 一路信号强度 → [CellSignal]，范围外的值去掉。不认识的类型为 null。 */
internal fun CellSignalStrength.toSignal(): CellSignal? {
    return when (val s = this) {
        is CellSignalStrengthNr -> CellSignal(
            CellRat.NR,
            power = CellularMath.valid(s.ssRsrp, CellularMath.NR_SS_RSRP),
            quality = CellularMath.valid(s.ssRsrq, CellularMath.NR_SS_RSRQ),
            sinr = CellularMath.valid(s.ssSinr, CellularMath.NR_SS_SINR),
        )
        is CellSignalStrengthLte -> CellSignal(
            CellRat.LTE,
            power = CellularMath.valid(s.rsrp, CellularMath.LTE_RSRP),
            quality = CellularMath.valid(s.rsrq, CellularMath.LTE_RSRQ),
            sinr = CellularMath.valid(s.rssnr, CellularMath.LTE_RSSNR),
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
        is CellSignalStrengthGsm -> CellSignal(CellRat.GSM, CellularMath.valid(s.dbm, CellularMath.GSM_RSSI))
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
