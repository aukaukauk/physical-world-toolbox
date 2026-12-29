package dev.toolbox.core.source.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Display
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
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
 * @property paused 状态是 [BleScanState.SCANNING]，但是熄着屏，系统把扫描停了（亮屏自己恢复）：一台也没有不等于周围没有设备。
 */
data class BleScanSnapshot(
    val state: BleScanState,
    val devices: List<BleDevice>,
    override val timestampNanos: Long,
    val failureCode: Int? = null,
    val extendedScan: Boolean? = null,
    val paused: Boolean = false,
) : Reading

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
 * - 连着扫够 3 分钟就停一下再开（[ScanStartBudget.shouldRenew]），赶在系统悄悄把它降级之前。设备表留着，看不出停过。
 * - 每秒检查一次：蓝牙开关、权限、（Android 11 及以下）定位开关。蓝牙关掉时停扫描、清空设备表；打开后自动重新开始。
 * - 超过 10 秒没有广播的设备从表里去掉（[BleDeviceTable]）。
 * - 每条广播的原始内容（`ScanRecord.getBytes()`）拆开（[BleAdContents]），设备表里合并保存，
 *   连同广播次数、估计的广播间隔一起放进 [BleDevice]。扫描回调在主线程，一秒可能几百条，那里只收下，
 *   拆包和进表留到每秒取快照时在后台一起做（[Session.drain]）。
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

    // 用到再取：数据源在应用启动时建，取适配器要和系统的蓝牙服务打一次交道
    private val adapter: BluetoothAdapter? by lazy { appContext.getSystemService(BluetoothManager::class.java)?.adapter }
    private val locationManager: LocationManager? by lazy { appContext.getSystemService(LocationManager::class.java) }
    private val screens: DisplayManager? by lazy { appContext.getSystemService(DisplayManager::class.java) }

    /** 整个 app 共用一份：页面进出多少次，系统的「30 秒 5 次」都算在一起。 */
    private val budget = ScanStartBudget()

    /** [readings] 各次订阅共用一份：扩展扫描被系统拒过一次，之后每次订阅都直接用旧式扫描，不用再被拒一次。 */
    private val extendedChoice = ExtendedScanChoice(SCAN_EXTENDED)

    override val readings: SharedFlow<BleScanSnapshot> = flow {
        val session = Session()
        latest = session
        try {
            while (true) {
                emit(session.step())
                delay(TICK_MILLIS)
            }
        } finally {
            session.close()
        }
    }.shareWhileForeground(foreground, scope)

    /** 最近一次订阅的扫描。停下以后也留着，还能看它收到过的包。 */
    @Volatile
    private var latest: Session? = null

    /** 这台设备最近收到的包，旧的在前，最多 [BLE_PACKETS_KEPT] 包。 */
    fun packets(address: String): List<BlePacket> = latest?.packets(address).orEmpty()

    /** 一次订阅期间的扫描：设备表、扫描回调、是否在扫。[step]、[stop] 和 [close] 只在收集的协程里调用。 */
    private inner class Session {
        /** 管设备表和拆过的内容。 */
        private val lock = Any()
        private val table = BleDeviceTable()
        private val contents = BleAdContents()

        /** 管 [inbox]。和 [lock] 分开：主线程上的回调只等别人把清单拿走，不等后台拆包。两把都要时先拿 [lock]。 */
        private val inboxLock = Any()

        /** 收到了、还没进表的，按到达的先后。 */
        private var inbox = ArrayList<ScanResult>()
        private val failure = AtomicInteger(NO_FAILURE)
        private var scanner: BluetoothLeScanner? = null

        /** 正在进行的扫描是什么时候开始的。 */
        private var startedAtMillis = 0L
        private var lastFailure: Int? = null
        private var failedAtMillis = 0L

        /** 正在进行的扫描收不收扩展广播。 */
        private var wide = false
        private val screenOff = ScreenOffPause()

        private val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = record(result)

            override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::record)

            override fun onScanFailed(errorCode: Int) {
                failure.set(errorCode)
            }

            private fun record(result: ScanResult) {
                synchronized(inboxLock) { inbox.add(result) }
            }
        }

        fun packets(address: String): List<BlePacket> = synchronized(lock) {
            drain()
            table.packets(address)
        }

        /** 把收到的广播按先后拆开、并进设备表。要拿着 [lock] 调。 */
        private fun drain() {
            val arrived = synchronized(inboxLock) { inbox.also { inbox = ArrayList() } }
            for (result in arrived) table.add(advert(result))
        }

        private fun advert(result: ScanResult): BleAdvert {
            val record = result.scanRecord
            val content = record?.bytes?.let { contents.of(it) }
            return BleAdvert(
                address = result.device.address,
                name = record?.deviceName,
                rssiDbm = result.rssi,
                connectable = result.isConnectable,
                timestampNanos = result.timestampNanos,
                txPowerDbm = result.txPower.takeIf { it != ScanResult.TX_POWER_NOT_PRESENT },
                advertising = content?.data,
                extended = !result.isLegacy,
                periodicIntervalMillis = periodicIntervalMillis(result.periodicAdvertisingInterval),
                raw = content?.bytes,
            )
        }

        /** 从头开始：设备表和还没进表的都不要了。 */
        private fun clear() = synchronized(lock) {
            synchronized(inboxLock) { inbox = ArrayList() }
            table.clear()
            contents.clear()
        }

        /** 检查一遍开关和权限，该开就开、该停就停，返回这一秒的快照。 */
        fun step(): BleScanSnapshot {
            val nowNanos = SystemClock.elapsedRealtimeNanos()
            val nowMillis = SystemClock.elapsedRealtime()
            val blocker = blocker()
            if (blocker != null) {
                stop()
                clear()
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
            // 次数到了上限就先接着扫，下一拍再看
            val renew = scanner != null && budget.shouldRenew(startedAtMillis, nowMillis)
            if (renew) stop()
            if (scanner == null) {
                val failed = lastFailure
                if (failed != null && nowMillis - failedAtMillis < FAILURE_RETRY_MILLIS) {
                    return BleScanSnapshot(BleScanState.FAILED, emptyList(), nowNanos, failed)
                }
                if (budget.waitMillis(nowMillis) > 0L) {
                    return BleScanSnapshot(BleScanState.WAITING, emptyList(), nowNanos)
                }
                start(nowMillis, keepDevices = renew)?.let { return BleScanSnapshot(it, emptyList(), nowNanos, lastFailure) }
            }
            val devices = synchronized(lock) {
                drain()
                table.prune(nowNanos)
                table.snapshot(nowNanos)
            }
            // 录着的时候熄屏也接着收
            val paused = screenOff.paused(nowNanos, heard = devices.any { nowNanos - it.lastSeenNanos < SILENT_NANOS }) { noScreenOn() }
            return BleScanSnapshot(BleScanState.SCANNING, devices, nowNanos, extendedScan = extendedChoice.report(wide), paused = paused)
        }

        /**
         * 开始扫描。成功返回 null；失败返回该显示的状态。
         *
         * 系统默认只收旧式广播（`legacy = true`），扩展广播一条也不给，所以本机支持时关掉 legacy。
         * 只开 1M 主信道：Android 14 起系统会按设置的 PHY 真的分时去扫长距离（Coded PHY），写「全部」会分走扫描时间、
         * 普通设备发现变慢；1M 上收得到普通广播和绝大多数扩展广播。
         *
         * @param keepDevices 接着上一次扫：已有的设备表留着。
         */
        @SuppressLint("MissingPermission") // step() 里已经查过权限，SecurityException 另外接住
        private fun start(nowMillis: Long, keepDevices: Boolean): BleScanState? {
            val bt = adapter
            // 蓝牙正在关的那一刻可能拿不到扫描器
            val le = bt?.bluetoothLeScanner ?: return BleScanState.BLUETOOTH_OFF
            val extended = extendedChoice.wants(runCatching { bt.isLeExtendedAdvertisingSupported }.getOrDefault(false))
            val builder = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            if (extended) builder.setLegacy(false).setPhy(BluetoothDevice.PHY_LE_1M)
            val settings = builder.build()
            return try {
                budget.record(nowMillis)
                le.startScan(null, settings, callback)
                scanner = le
                startedAtMillis = nowMillis
                wide = extended
                lastFailure = null
                if (!keepDevices) clear()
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

        /** 这次订阅结束。设备表留着（还能看收到过的包），拆包时记的内容不用再留。 */
        fun close() {
            stop()
            synchronized(lock) {
                drain()
                contents.clear()
            }
        }
    }

    /** 现在蓝牙是不是关着。页面第一帧用它定版式，等第一份扫描结果来了再换的话整页会跳一下。 */
    fun offNow(): Boolean = adapter?.isEnabled == false

    /** 扫描被开关或权限挡住时返回原因；能扫为 null。 */
    private fun blocker(): BleScanState? = when {
        !hasPermission() -> BleScanState.NO_PERMISSION
        adapter?.isEnabled != true -> BleScanState.BLUETOOTH_OFF
        nearbyDevicesNeedLocation(Build.VERSION.SDK_INT) && !locationOn() -> BleScanState.LOCATION_OFF
        else -> null
    }

    private fun hasPermission(): Boolean = nearbyDevicesPermissions(Build.VERSION.SDK_INT).all {
        ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 没有一块屏亮着：系统就是这么看的。不用 `PowerManager.isInteractive`，打电话贴着耳朵时屏是灭的，它还说可以操作。
     */
    private fun noScreenOn(): Boolean = screens?.displays?.none { it.state == Display.STATE_ON } == true

    private fun locationOn(): Boolean = locationManager?.let { LocationManagerCompat.isLocationEnabled(it) } == true

    private companion object {
        const val TAG = "BluetoothScanSource"

        /** 每秒一份快照，同时检查一遍开关。 */
        const val TICK_MILLIS = 1_000L

        /** 这么久一条广播都没有，就算收不到了（[ScreenOffPause]）。 */
        const val SILENT_NANOS = 2_000_000_000L

        /** 系统拒绝开始扫描后，隔这么久再试（还要过 [ScanStartBudget]）。 */
        const val FAILURE_RETRY_MILLIS = 10_000L

        const val NO_FAILURE = -1

        /** 也收扩展广播。真机上发现扫描变慢、设备变少时，在这一处改回 false。 */
        const val SCAN_EXTENDED = true
    }
}
