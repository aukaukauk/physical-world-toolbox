package dev.toolbox.core.source.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.permission.nearbyDevicesNeedLocation
import dev.toolbox.core.permission.nearbyDevicesPermissions
import dev.toolbox.core.source.DataSource
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.SourceInfo
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import java.util.concurrent.atomic.AtomicInteger

/** 扫描现在处在什么状态。页面按它决定显示表格还是原因。 */
enum class BleScanState {
    /** 正在扫描（刚开始时设备表可能还是空的）。 */
    SCANNING,

    /** 蓝牙关着。打开后自动开始扫描。 */
    BLUETOOTH_OFF,

    /** 没有「附近设备」权限（Android 11 及以下是精确位置）。页面应该先过权限闸门；这里防权限中途被收回。 */
    NO_PERMISSION,

    /** Android 11 及以下：系统定位开关关着时扫不到任何设备。 */
    LOCATION_OFF,

    /** 30 秒内开始扫描的次数到了系统上限（[ScanStartBudget]），稍等自动开始。 */
    WAITING,

    /** 系统拒绝开始扫描（`onScanFailed`），过一会儿自动重试。错误码在 [BleScanSnapshot.failureCode]。 */
    FAILED,
}

/**
 * 一次扫描快照，每秒一份：当前状态和最近 10 秒内收到过广播的设备（已按信号从强到弱排好）。
 * 每秒一份而不是每条广播一份：低延迟扫描时一秒可能有上百条回调，表格每秒换一次就够，行也不会跳得看不清。
 *
 * @property extendedScan 状态是 [BleScanState.SCANNING] 时：这次扫描收不收扩展广播（本机支持、系统没拒绝过才收）；
 *   应用自己关掉了扩展扫描时、以及其余状态都为 null。
 */
data class BleScanSnapshot(
    val state: BleScanState,
    val devices: List<BleDevice>,
    override val timestampNanos: Long,
    val failureCode: Int? = null,
    val extendedScan: Boolean? = null,
) : Reading

/** [BluetoothScanSource.serviceAdverts] 发出的：扫描状态，或一条没合并的广播。 */
sealed interface BleServiceScan {
    /**
     * 扫描状态变了（同样的状态不重复发）。
     *
     * @property longRange 状态是 [BleScanState.SCANNING] 时：这次扫描也在长距离（Coded PHY）上收；其余状态为 false。
     * @property failureCode [BleScanState.FAILED] 时系统给的错误码。
     */
    data class State(val state: BleScanState, val longRange: Boolean = false, val failureCode: Int? = null) : BleServiceScan

    /**
     * 一条广播回调，原样转发。
     *
     * @property address 完整地址，只当键用，不上屏。
     * @property timestampNanos `ScanResult.timestampNanos`（elapsedRealtime 基准）。
     * @property data 过滤用的那个 UUID 下的服务数据（不含 UUID 本身）。
     * @property longRange 这条是在长距离（Coded PHY）主信道上收到的。
     */
    data class Advert(
        val address: String,
        val rssiDbm: Int,
        val timestampNanos: Long,
        val data: BleBytes,
        val longRange: Boolean,
    ) : BleServiceScan
}

/** 蓝牙的硬件信息。适配器名称要 `BLUETOOTH_CONNECT` 才能读，这里不读。 */
data class BluetoothInfo(override val name: String = "", override val vendor: String = "") : SourceInfo

/**
 * 蓝牙数据源：BLE 广播扫描（低延迟模式），每秒发一份设备表快照。
 *
 * - 只扫 BLE，不做经典蓝牙的发现（`startDiscovery`）：发现要十几秒、很耗电，还会让正连着的蓝牙耳机断续。
 *   所以表格里的设备都是 BLE，「可连接」看广播里的可连接标志。
 * - 设备名从广播包里读（`ScanRecord.deviceName`），不调 `BluetoothDevice.getName()`，所以不需要 `BLUETOOTH_CONNECT`。
 *   完整地址只在内部当键用，界面只显示末两段。
 * - 订阅时开始扫描，没有订阅者或 app 不在前台时立即停止（[shareWhileForeground]）。
 * - 开始扫描前先看 [ScanStartBudget]：30 秒内最多开始 5 次，到上限时状态是 [BleScanState.WAITING]，等够了再开。
 * - 每秒检查一次：蓝牙开关、权限、（Android 11 及以下）定位开关。蓝牙关掉时停扫描、清空设备表；打开后自动重新开始。
 * - 超过 10 秒没有广播的设备从表里去掉（[BleDeviceTable]）。
 * - 每条广播的原始内容（`ScanRecord.getBytes()`）当场拆开（[parseBleAdvertising]），设备表里合并保存，
 *   连同广播次数、估计的广播间隔一起放进 [BleDevice]。
 * - 本机支持时也收扩展广播（蓝牙 5，广播音频等只用它），只在 1M 主信道上收，见 [start]。
 *   系统回「功能不支持」时马上改用旧式扫描（[ExtendedScanChoice]），之后的订阅也直接用旧式扫描。
 *
 * 日志标签 `BluetoothScanSource` 打印每次开始和停止。
 */
class BluetoothScanSource(
    context: Context,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) : DataSource<BleScanSnapshot> {
    override val key: SourceKey = DataSourceId.BLUETOOTH.key
    override val id = DataSourceId.BLUETOOTH
    override val info: BluetoothInfo = BluetoothInfo()

    private val appContext = context.applicationContext
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val locationManager: LocationManager? = context.getSystemService(LocationManager::class.java)
    private val foregroundState = foreground

    /** 整个 app 共用一份：页面进出多少次，系统的「30 秒 5 次」都算在一起。 */
    private val budget = ScanStartBudget()

    /** [readings] 各次订阅共用一份：扩展扫描被系统拒过一次，之后每次订阅都直接用旧式扫描，不用再被拒一次。 */
    private val extendedChoice = ExtendedScanChoice(SCAN_EXTENDED)

    override val readings: SharedFlow<BleScanSnapshot> = flow {
        val session = Session()
        try {
            while (true) {
                emit(session.step())
                delay(TICK_MILLIS)
            }
        } finally {
            session.stop()
        }
    }.shareWhileForeground(foreground, scope)

    /** 一次订阅期间的扫描：设备表、扫描回调、是否在扫。[step] 和 [stop] 只在收集的协程里调用。 */
    private inner class Session {
        private val lock = Any()
        private val table = BleDeviceTable()
        private val failure = AtomicInteger(NO_FAILURE)
        private var scanner: BluetoothLeScanner? = null
        private var lastFailure: Int? = null
        private var failedAtMillis = 0L

        /** 正在进行的扫描收不收扩展广播。 */
        private var wide = false

        private val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = record(result)

            override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::record)

            override fun onScanFailed(errorCode: Int) {
                failure.set(errorCode)
            }

            private fun record(result: ScanResult) {
                val record = result.scanRecord
                val advert = BleAdvert(
                    address = result.device.address,
                    name = record?.deviceName,
                    rssiDbm = result.rssi,
                    connectable = result.isConnectable,
                    timestampNanos = result.timestampNanos,
                    txPowerDbm = result.txPower.takeIf { it != ScanResult.TX_POWER_NOT_PRESENT },
                    advertising = parseBleAdvertising(record?.bytes),
                    extended = !result.isLegacy,
                    periodicIntervalMillis = periodicIntervalMillis(result.periodicAdvertisingInterval),
                )
                synchronized(lock) { table.add(advert) }
            }
        }

        /** 检查一遍开关和权限，该开就开、该停就停，返回这一秒的快照。 */
        fun step(): BleScanSnapshot {
            val nowNanos = SystemClock.elapsedRealtimeNanos()
            val nowMillis = SystemClock.elapsedRealtime()
            val blocker = blocker()
            if (blocker != null) {
                stop()
                synchronized(lock) { table.clear() }
                return BleScanSnapshot(blocker, emptyList(), nowNanos)
            }

            val code = failure.getAndSet(NO_FAILURE)
            // 「已经在扫」不算失败：本来就在扫
            if (code != NO_FAILURE && code != ScanCallback.SCAN_FAILED_ALREADY_STARTED) {
                Log.w(TAG, "onScanFailed $code")
                scanner = null
                // 扩展扫描被回「功能不支持」：这一拍就改用旧式扫描（额度够的话），不当作出错等 10 秒
                if (!extendedChoice.onStartFailed(code == ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED, wide)) {
                    lastFailure = code
                    failedAtMillis = nowMillis
                }
            }
            if (scanner == null) {
                val failed = lastFailure
                if (failed != null && nowMillis - failedAtMillis < FAILURE_RETRY_MILLIS) {
                    return BleScanSnapshot(BleScanState.FAILED, emptyList(), nowNanos, failed)
                }
                if (budget.waitMillis(nowMillis) > 0L) {
                    return BleScanSnapshot(BleScanState.WAITING, emptyList(), nowNanos)
                }
                start(nowMillis)?.let { return BleScanSnapshot(it, emptyList(), nowNanos, lastFailure) }
            }
            val devices = synchronized(lock) {
                table.prune(nowNanos)
                table.snapshot(nowNanos)
            }
            return BleScanSnapshot(BleScanState.SCANNING, devices, nowNanos, extendedScan = extendedChoice.report(wide))
        }

        /**
         * 开始扫描。成功返回 null；失败返回该显示的状态。
         *
         * 系统默认只收旧式广播（`legacy = true`），扩展广播一条也不给，所以本机支持时关掉 legacy。
         * 只开 1M 主信道：Android 14 起系统会按设置的 PHY 真的分时去扫长距离（Coded PHY），写「全部」会分走扫描时间、
         * 普通设备发现变慢；1M 上收得到普通广播和绝大多数扩展广播。
         */
        @SuppressLint("MissingPermission") // step() 里已经查过权限，SecurityException 另外接住
        private fun start(nowMillis: Long): BleScanState? {
            // 蓝牙正在关的那一刻可能拿不到扫描器
            val le = adapter?.bluetoothLeScanner ?: return BleScanState.BLUETOOTH_OFF
            val extended = extendedChoice.wants(runCatching { adapter.isLeExtendedAdvertisingSupported }.getOrDefault(false))
            val builder = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            if (extended) builder.setLegacy(false).setPhy(BluetoothDevice.PHY_LE_1M)
            val settings = builder.build()
            return try {
                budget.record(nowMillis)
                le.startScan(null, settings, callback)
                scanner = le
                wide = extended
                lastFailure = null
                synchronized(lock) { table.clear() }
                Log.i(TAG, "startScan lowLatency extended=$extended")
                null
            } catch (e: SecurityException) {
                Log.w(TAG, "startScan 被拒绝", e)
                BleScanState.NO_PERMISSION
            } catch (e: IllegalStateException) {
                // 蓝牙在检查之后、开始之前被关掉
                Log.w(TAG, "startScan 时蓝牙不可用", e)
                BleScanState.BLUETOOTH_OFF
            }
        }

        @SuppressLint("MissingPermission")
        fun stop() {
            val le = scanner ?: return
            scanner = null
            try {
                le.stopScan(callback)
                Log.i(TAG, "stopScan")
            } catch (e: SecurityException) {
                Log.w(TAG, "stopScan 被拒绝", e)
            } catch (e: IllegalStateException) {
                // 蓝牙已经关了，系统自己停掉了扫描
                Log.i(TAG, "stopScan：蓝牙已关（${e.message}）")
            }
        }
    }

    /**
     * 只收服务数据 UUID 为 [uuid16]、数据以 [prefix] 开头的广播，每条回调原样发一份，不合并、不平滑。
     *
     * 和 [readings] 不同：那里按设备合并、每秒一份快照，同一个 UUID 下轮流发的几种内容只留得下最新一种；
     * 这里给每一条。另开一个带过滤器的扫描：回调只有符合条件的那几条；而且带过滤器的扫描开久了系统只是降档，
     * 不会像不带过滤器的那样被降成「别人扫时才有结果」。
     *
     * - 冷流：每个收集者一份扫描；app 不在前台时停止，回到前台再开始。
     * - 和 [readings] 共用「30 秒 5 次」的额度（[ScanStartBudget]），每秒检查一遍开关和权限，状态变了发一条 [BleServiceScan.State]。
     * - 本机支持时也收扩展广播，并且 1M 和长距离两种主信道都收（这里要的就是距离）。
     * - 连续扫了 [SCAN_RESTART_MILLIS] 就停下重开一次，免得被系统降级。
     * - 回调线程只 `trySend`；收集慢时丢最旧的。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun serviceAdverts(uuid16: Int, prefix: ByteArray): Flow<BleServiceScan> {
        val filterData = prefix.copyOf()
        return foregroundState
            .flatMapLatest { inForeground -> if (inForeground) serviceSession(uuid16, filterData) else emptyFlow() }
            .buffer(SERVICE_BUFFER, BufferOverflow.DROP_OLDEST)
    }

    /** 一次前台期间的过滤扫描。状态只在这个协程里读写。 */
    @SuppressLint("MissingPermission") // 每秒先查权限，SecurityException 另外接住
    private fun serviceSession(uuid16: Int, prefix: ByteArray): Flow<BleServiceScan> = callbackFlow {
        val uuid = ParcelUuid.fromString(bleUuid16(uuid16.toLong()))
        val failure = AtomicInteger(NO_FAILURE)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = forward(result)

            override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::forward)

            override fun onScanFailed(errorCode: Int) {
                failure.set(errorCode)
            }

            private fun forward(result: ScanResult) {
                val data = result.scanRecord?.getServiceData(uuid) ?: return
                trySend(
                    BleServiceScan.Advert(
                        address = result.device.address,
                        rssiDbm = result.rssi,
                        timestampNanos = result.timestampNanos,
                        data = BleBytes(data),
                        longRange = result.primaryPhy == BluetoothDevice.PHY_LE_CODED,
                    ),
                )
            }
        }
        // 带过滤器、长距离也收的扫描被拒的原因可能和 readings 的不同，各记各的
        val serviceChoice = ExtendedScanChoice(SCAN_EXTENDED)
        var scanner: BluetoothLeScanner? = null
        var wide = false
        var startedAtMillis = 0L
        var lastFailure: Int? = null
        var failedAtMillis = 0L
        var sent: BleServiceScan.State? = null

        fun report(state: BleServiceScan.State) {
            if (state != sent) {
                sent = state
                trySend(state)
            }
        }

        fun stop() {
            val le = scanner ?: return
            scanner = null
            try {
                le.stopScan(callback)
                Log.i(TAG, "stopScan service ${uuid16.toString(16)}")
            } catch (e: SecurityException) {
                Log.w(TAG, "stopScan 被拒绝", e)
            } catch (e: IllegalStateException) {
                Log.i(TAG, "stopScan：蓝牙已关（${e.message}）")
            }
        }

        /** 开始扫描。成功返回 null；失败返回该报的状态。 */
        fun start(nowMillis: Long): BleScanState? {
            val le = adapter?.bluetoothLeScanner ?: return BleScanState.BLUETOOTH_OFF
            val extended = serviceChoice.wants(runCatching { adapter.isLeExtendedAdvertisingSupported }.getOrDefault(false))
            val builder = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            if (extended) builder.setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
            val filter = ScanFilter.Builder().setServiceData(uuid, prefix).build()
            return try {
                budget.record(nowMillis)
                le.startScan(listOf(filter), builder.build(), callback)
                scanner = le
                wide = extended
                startedAtMillis = nowMillis
                lastFailure = null
                Log.i(TAG, "startScan service ${uuid16.toString(16)} extended=$extended")
                null
            } catch (e: SecurityException) {
                Log.w(TAG, "startScan 被拒绝", e)
                BleScanState.NO_PERMISSION
            } catch (e: IllegalStateException) {
                Log.w(TAG, "startScan 时蓝牙不可用", e)
                BleScanState.BLUETOOTH_OFF
            }
        }

        try {
            while (true) {
                val nowMillis = SystemClock.elapsedRealtime()
                val blocked = blocker()
                if (blocked != null) {
                    stop()
                    report(BleServiceScan.State(blocked))
                } else {
                    val code = failure.getAndSet(NO_FAILURE)
                    if (code != NO_FAILURE && code != ScanCallback.SCAN_FAILED_ALREADY_STARTED) {
                        Log.w(TAG, "service onScanFailed $code")
                        scanner = null
                        if (!serviceChoice.onStartFailed(code == ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED, wide)) {
                            lastFailure = code
                            failedAtMillis = nowMillis
                        }
                    }
                    // 扫久了停下重开一次；额度不够时先接着扫，下一秒再看
                    if (scanner != null && nowMillis - startedAtMillis >= SCAN_RESTART_MILLIS && budget.waitMillis(nowMillis) == 0L) {
                        stop()
                    }
                    val state = if (scanner != null) {
                        null
                    } else {
                        val failed = lastFailure
                        when {
                            failed != null && nowMillis - failedAtMillis < FAILURE_RETRY_MILLIS -> BleServiceScan.State(BleScanState.FAILED, failureCode = failed)
                            budget.waitMillis(nowMillis) > 0L -> BleServiceScan.State(BleScanState.WAITING)
                            else -> start(nowMillis)?.let { BleServiceScan.State(it, failureCode = lastFailure) }
                        }
                    }
                    report(state ?: BleServiceScan.State(BleScanState.SCANNING, longRange = wide && codedSupported()))
                }
                delay(TICK_MILLIS)
            }
        } finally {
            stop()
        }
    }

    /** 扫描被开关或权限挡住时返回原因；能扫为 null。 */
    private fun blocker(): BleScanState? = when {
        !hasPermission() -> BleScanState.NO_PERMISSION
        adapter?.isEnabled != true -> BleScanState.BLUETOOTH_OFF
        nearbyDevicesNeedLocation(Build.VERSION.SDK_INT) && !locationOn() -> BleScanState.LOCATION_OFF
        else -> null
    }

    private fun codedSupported(): Boolean = runCatching { adapter?.isLeCodedPhySupported == true }.getOrDefault(false)

    private fun hasPermission(): Boolean = nearbyDevicesPermissions(Build.VERSION.SDK_INT).all {
        ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun locationOn(): Boolean = locationManager?.let { LocationManagerCompat.isLocationEnabled(it) } == true

    private companion object {
        const val TAG = "BluetoothScanSource"

        /** 每秒一份快照，同时检查一遍开关。 */
        const val TICK_MILLIS = 1_000L

        /** 系统拒绝开始扫描后，隔这么久再试（还要过 [ScanStartBudget]）。 */
        const val FAILURE_RETRY_MILLIS = 10_000L

        const val NO_FAILURE = -1

        /** 也收扩展广播。真机上发现扫描变慢、设备变少时，在这一处改回 false。 */
        const val SCAN_EXTENDED = true

        /** [serviceAdverts] 连续扫这么久就重开一次：系统大约 10 分钟后会给长时间的扫描降级，留些余量。 */
        const val SCAN_RESTART_MILLIS = 8L * 60 * 1_000

        /** [serviceAdverts] 收集跟不上时最多攒这么多条，再多丢最旧的。 */
        const val SERVICE_BUFFER = 256
    }
}
