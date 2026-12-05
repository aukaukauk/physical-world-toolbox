package dev.toolbox.feature.csranging

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.ranging.RangingCapabilities
import android.ranging.RangingData
import android.ranging.RangingDevice
import android.ranging.RangingManager
import android.ranging.RangingPreference
import android.ranging.RangingSession
import android.ranging.SessionConfig
import android.ranging.ble.cs.BleCsRangingParams
import android.ranging.raw.RawInitiatorRangingConfig
import android.ranging.raw.RawRangingDevice
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.toolbox.core.gatt.GattClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor

/**
 * Android 16 的测距服务（`android.ranging`）做 Channel Sounding 测距，加上测距前要的 GATT 连接和配对。
 * 整个应用只有这个类碰 API 36 的接口；ViewModel 只在系统版本够、有硬件特性时才建它。
 *
 * - 测距服务只在发起方角色下才建 Channel Sounding 的配置，蓝牙栈开测距前还要求和对端已经有一条 LE 连接、已经配对；
 *   所以发起方先用 [GattClient] 连上对端、`createBond()` 配好对，再开会话，连接一直留到停止。响应方不调这里。
 * - 调用方先取得 [dev.toolbox.core.permission.AppPermission.BLE_CS_RANGING]（扫描、连接、广播和测距四项）。
 * - 所有方法和回调都在主线程上，字段只在主线程上读写。每次开会话、注册能力回调都新建一个回调对象，
 *   停掉以后才到的旧回调对不上当前对象，直接丢掉。
 */
@RequiresApi(CS_MIN_SDK)
@SuppressLint("MissingPermission")
class CsRanger(context: Context) : CsPort {
    private val app = context.applicationContext
    private val main: Executor = app.mainExecutor
    private val manager: RangingManager? = app.getSystemService(RangingManager::class.java)

    private val mutableEvents = MutableSharedFlow<CsEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<CsEvent> = mutableEvents.asSharedFlow()

    private var capabilities: RangingManager.RangingCapabilitiesCallback? = null
    private var client: GattClient? = null
    private var session: RangingSession? = null
    private var sessionCallback: RangingSession.Callback? = null

    override fun watchAvailability() {
        if (capabilities != null) return
        val m = manager
        if (m == null) {
            mutableEvents.tryEmit(CsEvent.Availability(null))
            return
        }
        val callback = object : RangingManager.RangingCapabilitiesCallback {
            override fun onRangingCapabilities(capabilities: RangingCapabilities) {
                if (this@CsRanger.capabilities !== this) return
                mutableEvents.tryEmit(CsEvent.Availability(capabilities.technologyAvailability[RangingManager.BLE_CS]))
            }
        }
        capabilities = callback
        try {
            m.registerCapabilitiesCallback(main, callback)
        } catch (e: RuntimeException) {
            Log.w(TAG, "capabilities callback not registered", e)
            capabilities = null
            mutableEvents.tryEmit(CsEvent.Availability(CS_AVAILABILITY_ERROR))
        }
    }

    override fun unwatchAvailability() {
        val callback = capabilities ?: return
        capabilities = null
        try {
            manager?.unregisterCapabilitiesCallback(callback)
        } catch (e: RuntimeException) {
            Log.w(TAG, "capabilities callback not unregistered", e)
        }
    }

    override suspend fun connectAndBond(address: String, onConnected: () -> Unit): BondResult {
        releaseLink()
        val link = GattClient(app, address)
        client = link
        var result = BondResult.FAILED
        try {
            try {
                link.connect()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                Log.w(TAG, "connect: permission revoked", e)
                result = BondResult.NO_PERMISSION
                return result
            } catch (e: Exception) {
                Log.w(TAG, "connect failed", e)
                result = BondResult.CONNECT_FAILED
                return result
            }
            onConnected()
            val device = try {
                app.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address)
            } catch (_: IllegalArgumentException) {
                null
            } ?: return result
            result = try {
                bond(device)
            } catch (_: SecurityException) {
                BondResult.NO_PERMISSION
            } catch (e: IllegalStateException) {
                Log.w(TAG, "bond failed", e)
                BondResult.FAILED
            }
            return result
        } finally {
            // 没配成（或被取消）就把连接一起放掉；配成了连接留给测距，停止时再断
            if (result != BondResult.BONDED && client === link) releaseLink()
        }
    }

    /** 配对：已经配过就直接过；否则发起配对，等这台变成已配对，被拒或 30 秒没结果就算失败。 */
    private suspend fun bond(device: BluetoothDevice): BondResult {
        if (device.bondState == BluetoothDevice.BOND_BONDED) return BondResult.BONDED
        val outcome = CompletableDeferred<BondResult>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val changed = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                if (changed?.address != device.address) return
                val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                val previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR)
                when {
                    state == BluetoothDevice.BOND_BONDED -> outcome.complete(BondResult.BONDED)
                    state == BluetoothDevice.BOND_NONE && previous == BluetoothDevice.BOND_BONDING -> outcome.complete(BondResult.REJECTED)
                }
            }
        }
        ContextCompat.registerReceiver(
            app, receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        try {
            val started = device.createBond()
            if (!started && device.bondState == BluetoothDevice.BOND_NONE) return BondResult.FAILED
            return withTimeoutOrNull(CS_BOND_TIMEOUT_MILLIS) { awaitBond(device, outcome) } ?: BondResult.TIMEOUT
        } finally {
            try {
                app.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // 已经注销过
            }
        }
    }

    /** 等配对结果；广播里的地址万一换成了身份地址对不上，每秒再直接查一次这台的配对状态。 */
    private suspend fun awaitBond(device: BluetoothDevice, outcome: CompletableDeferred<BondResult>): BondResult {
        while (true) {
            if (device.bondState == BluetoothDevice.BOND_BONDED) return BondResult.BONDED
            withTimeoutOrNull(BOND_POLL_MILLIS) { outcome.await() }?.let { return it }
        }
    }

    override fun startRanging(address: String): Boolean {
        val m = manager ?: return false
        closeSession()
        val callback = SessionCallback()
        sessionCallback = callback
        val opened = try {
            m.createRangingSession(main, callback)
        } catch (e: RuntimeException) {
            Log.w(TAG, "session not created", e)
            null
        }
        if (opened == null) {
            sessionCallback = null
            return false
        }
        session = opened
        return try {
            val params = BleCsRangingParams.Builder(address)
                .setRangingUpdateRate(RawRangingDevice.UPDATE_RATE_NORMAL)
                .build()
            val peer = RawRangingDevice.Builder()
                .setRangingDevice(RangingDevice.Builder().build())
                .setCsRangingParams(params)
                .build()
            val config = RawInitiatorRangingConfig.Builder().addRawRangingDevice(peer).build()
            val preference = RangingPreference.Builder(RangingPreference.DEVICE_ROLE_INITIATOR, config)
                .setSessionConfig(SessionConfig.Builder().build())
                .build()
            opened.start(preference)
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "session not started", e)
            closeSession()
            false
        }
    }

    override fun stop() {
        closeSession()
        releaseLink()
    }

    private fun closeSession() {
        val current = session
        session = null
        sessionCallback = null
        if (current == null) return
        try {
            current.stop()
        } catch (e: RuntimeException) {
            Log.w(TAG, "session stop", e)
        }
        try {
            current.close()
        } catch (e: RuntimeException) {
            Log.w(TAG, "session close", e)
        }
    }

    private fun releaseLink() {
        val link = client ?: return
        client = null
        link.close()
    }

    /** 当前会话的回调；不是当前会话的（停掉以后才到的）一律不转。 */
    private inner class SessionCallback : RangingSession.Callback {
        private fun emit(event: CsEvent) {
            if (sessionCallback === this) mutableEvents.tryEmit(event)
        }

        override fun onOpened() = emit(CsEvent.Opened)

        override fun onOpenFailed(reason: Int) = emit(CsEvent.OpenFailed(reason))

        override fun onStarted(peer: RangingDevice, technology: Int) = emit(CsEvent.Started)

        override fun onResults(peer: RangingDevice, data: RangingData) {
            val distance = data.distance
            emit(
                CsEvent.Result(
                    CsReading(
                        meters = distance?.measurement?.takeIf { it.isFinite() },
                        confidence = distance?.confidence,
                        receivedNanos = SystemClock.elapsedRealtimeNanos(),
                    ),
                ),
            )
        }

        override fun onStopped(peer: RangingDevice, technology: Int) = emit(CsEvent.Stopped)

        override fun onClosed(reason: Int) = emit(CsEvent.Closed(reason))
    }

    private companion object {
        const val TAG = "CsRanging"
        const val BOND_POLL_MILLIS = 1_000L
    }
}
