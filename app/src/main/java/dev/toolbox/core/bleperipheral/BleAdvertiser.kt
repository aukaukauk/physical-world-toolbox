package dev.toolbox.core.bleperipheral

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.os.ParcelUuid
import android.os.SystemClock
import dev.toolbox.core.source.bluetooth.BleAdData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 用 `BluetoothLeAdvertiser.startAdvertisingSet` 发一组传统广播。调用方先过权限闸门
 * （[dev.toolbox.core.permission.AppPermission.BLUETOOTH_PERIPHERAL]）。
 *
 * 用广播组接口而不是旧的 `startAdvertising`：只有它能原地换内容（[update]），旧接口只能停了重开，每次重开都换一个随机地址。
 * 参数里的传统广播、可扫描、可连接三项都显式设：`AdvertisingSetParameters.Builder` 的默认值和旧接口相反。
 * 只有 [AdvertiseSpec.includeName] 为真时才带设备名（系统蓝牙名里常有人名），放在扫描响应里；不带发射功率。
 *
 * 所有方法在主线程上调；不传 Handler 时系统也在主线程上回调，所以字段只在主线程上读写。
 * 蓝牙中途被关掉系统不回调，由页面查开关后调 [onBluetoothOff]。
 */
@SuppressLint("MissingPermission")
class BleAdvertiser(
    private val adapter: () -> BluetoothAdapter?,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : PeripheralAdvertiser {
    private val mutableState = MutableStateFlow<AdvertiserState>(AdvertiserState.Idle)
    override val state: StateFlow<AdvertiserState> = mutableState.asStateFlow()

    // 当前这一组的回调和广播组；回调每次开始都新建一个（同一个实例交给系统两次会抛异常）
    private var callback: AdvertisingSetCallback? = null
    private var set: AdvertisingSet? = null

    // 回调 → 状态的归约（代号、实际功率）在纯类里，这里只转发
    private var track = AdvertiseTrack()

    override fun start(spec: AdvertiseSpec) {
        release()
        val bt = adapter()
        if (bt == null || !bt.isEnabled) {
            finish(AdvertiserState.Failed(AdvertiseFailure.BLUETOOTH_OFF))
            return
        }
        val advertiser = try {
            bt.bluetoothLeAdvertiser
        } catch (_: SecurityException) {
            finish(AdvertiserState.Failed(AdvertiseFailure.NO_PERMISSION))
            return
        }
        if (advertiser == null) {
            finish(AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED))
            return
        }
        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(true)
            .setScannable(true)
            .setConnectable(spec.connectable)
            .setInterval(spec.interval.units)
            .setTxPowerLevel(spec.txPower.dbm)
        track = track.begin()
        mutableState.value = track.state
        val cb = SetCallback(track.generation)
        callback = cb
        val response = if (spec.includeName || !spec.response.isEmpty) spec.response.toAdvertiseData(spec.includeName) else null
        val failure = guarded { advertiser.startAdvertisingSet(params.build(), spec.data.toAdvertiseData(), response, null, null, cb) }
        if (failure != null) {
            callback = null
            finish(AdvertiserState.Failed(failure))
        }
    }

    override fun update(data: BleAdData) {
        val current = set ?: return
        guarded { current.setAdvertisingData(data.toAdvertiseData()) }
    }

    override fun resume() {
        val current = set ?: return
        guarded { current.enableAdvertising(true, 0, 0) }
    }

    override fun stop() {
        release()
        finish(AdvertiserState.Idle)
    }

    override fun onBluetoothOff() {
        // 蓝牙关掉时系统已经收回了所有广播组；这里再停一次多半会抛 IllegalStateException，guarded 接住
        release()
        finish(AdvertiserState.Idle)
    }

    /** 这一组结束：旧回调从此作废。 */
    private fun finish(state: AdvertiserState) {
        track = track.end(state)
        mutableState.value = track.state
    }

    /** 把一个回调交给归约；是当前这一组的才算数，返回是否算数。 */
    private fun deliver(event: AdvertiseEvent): Boolean {
        if (!track.isCurrent(event)) return false
        track = track.on(event, clock())
        mutableState.value = track.state
        return true
    }

    private fun release() {
        val cb = callback ?: return
        callback = null
        set = null
        val advertiser = try {
            adapter()?.bluetoothLeAdvertiser
        } catch (_: SecurityException) {
            null
        }
        if (advertiser != null) guarded { advertiser.stopAdvertisingSet(cb) }
    }

    /** 跑一次系统调用，接住它会抛的几种异常并换成失败原因；没出错返回 null。 */
    private inline fun guarded(block: () -> Unit): AdvertiseFailure? = try {
        block()
        null
    } catch (_: SecurityException) {
        AdvertiseFailure.NO_PERMISSION
    } catch (_: IllegalStateException) {
        AdvertiseFailure.BLUETOOTH_OFF
    } catch (_: IllegalArgumentException) {
        AdvertiseFailure.TOO_LARGE
    }

    /** 带着发起时的代号把回调转给 [deliver]；停掉或换了一组以后到达的旧回调在那里被丢掉。 */
    private inner class SetCallback(private val generation: Int) : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) {
            val ok = status == ADVERTISE_SUCCESS && advertisingSet != null
            // 回了成功却没给广播组，当系统内部出错
            val reported = if (ok || status != ADVERTISE_SUCCESS) status else ADVERTISE_FAILED_INTERNAL_ERROR
            if (!deliver(AdvertiseEvent.Started(generation, reported, txPower))) return
            if (ok) {
                set = advertisingSet
            } else {
                callback = null
                set = null
            }
        }

        override fun onAdvertisingEnabled(advertisingSet: AdvertisingSet?, enable: Boolean, status: Int) {
            deliver(AdvertiseEvent.Enabled(generation, enable, status))
        }

        override fun onAdvertisingSetStopped(advertisingSet: AdvertisingSet?) {
            if (!deliver(AdvertiseEvent.Stopped(generation))) return
            callback = null
            set = null
        }
    }
}

/** 广播内容 → 系统的 [AdvertiseData]。只放服务 UUID、服务数据、厂商数据，不带发射功率；设备名只在 [withName] 时带。 */
private fun BleAdData.toAdvertiseData(withName: Boolean = false): AdvertiseData {
    val builder = AdvertiseData.Builder()
        .setIncludeDeviceName(withName)
        .setIncludeTxPowerLevel(false)
    for (uuid in serviceUuids) builder.addServiceUuid(ParcelUuid.fromString(uuid))
    for (s in serviceData) builder.addServiceData(ParcelUuid.fromString(s.uuid), s.data.toByteArray())
    for (m in manufacturerData) builder.addManufacturerData(m.companyId, m.data.toByteArray())
    return builder.build()
}
