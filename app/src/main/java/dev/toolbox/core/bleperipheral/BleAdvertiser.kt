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
 * （[dev.toolbox.core.permission.AppPermission.BLUETOOTH_ADVERTISE] 或 `BLUETOOTH_PERIPHERAL`）。
 *
 * 用广播组接口而不是旧的 `startAdvertising`：只有它能原地换内容（[update]），旧接口只能停了重开，每次重开都换一个随机地址。
 * 参数里的传统广播、可扫描、可连接三项都显式设：`AdvertisingSetParameters.Builder` 的默认值和旧接口相反。
 * 广播里不带设备名（系统蓝牙名里常有人名），也不带发射功率。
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

    // 芯片为这一组实际选的发射功率，暂停后重新打开时沿用
    private var txPowerDbm = 0

    override fun start(spec: AdvertiseSpec) {
        release()
        val bt = adapter()
        if (bt == null || !bt.isEnabled) {
            mutableState.value = AdvertiserState.Failed(AdvertiseFailure.BLUETOOTH_OFF)
            return
        }
        val advertiser = try {
            bt.bluetoothLeAdvertiser
        } catch (_: SecurityException) {
            mutableState.value = AdvertiserState.Failed(AdvertiseFailure.NO_PERMISSION)
            return
        }
        if (advertiser == null) {
            mutableState.value = AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED)
            return
        }
        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(true)
            .setScannable(true)
            .setConnectable(spec.connectable)
            .setInterval(spec.interval.units)
            .setTxPowerLevel(spec.txPower.dbm)
        val cb = SetCallback()
        callback = cb
        mutableState.value = AdvertiserState.Starting
        val failure = guarded { advertiser.startAdvertisingSet(params.build(), spec.data.toAdvertiseData(), null, null, null, cb) }
        if (failure != null) {
            callback = null
            mutableState.value = AdvertiserState.Failed(failure)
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
        mutableState.value = AdvertiserState.Idle
    }

    override fun onBluetoothOff() {
        // 蓝牙关掉时系统已经收回了所有广播组；这里再停一次多半会抛 IllegalStateException，guarded 接住
        release()
        mutableState.value = AdvertiserState.Idle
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

    /** 停掉或换了一组以后旧回调仍可能到达：只认当前这一组的（[current]），所以停止时不用另记「是自己停的」。 */
    private inner class SetCallback : AdvertisingSetCallback() {
        private val current: Boolean get() = callback === this

        override fun onAdvertisingSetStarted(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) {
            if (!current) return
            if (status == ADVERTISE_SUCCESS && advertisingSet != null) {
                set = advertisingSet
                txPowerDbm = txPower
                mutableState.value = AdvertiserState.Advertising(clock(), txPower)
            } else {
                callback = null
                mutableState.value = AdvertiserState.Failed(advertiseFailureOf(status), status)
            }
        }

        override fun onAdvertisingEnabled(advertisingSet: AdvertisingSet?, enable: Boolean, status: Int) {
            if (!current || status != ADVERTISE_SUCCESS) return
            if (enable) {
                if (mutableState.value !is AdvertiserState.Advertising) {
                    mutableState.value = AdvertiserState.Advertising(clock(), txPowerDbm)
                }
            } else {
                // 本应用从不暂停广播组，收到「已关」就是系统停的
                mutableState.value = AdvertiserState.Paused
            }
        }

        override fun onAdvertisingSetStopped(advertisingSet: AdvertisingSet?) {
            if (!current) return
            callback = null
            set = null
            mutableState.value = AdvertiserState.Paused
        }
    }
}

/** 广播内容 → 系统的 [AdvertiseData]。只放服务 UUID、服务数据、厂商数据，不带设备名和发射功率。 */
private fun BleAdData.toAdvertiseData(): AdvertiseData {
    val builder = AdvertiseData.Builder()
        .setIncludeDeviceName(false)
        .setIncludeTxPowerLevel(false)
    for (uuid in serviceUuids) builder.addServiceUuid(ParcelUuid.fromString(uuid))
    for (s in serviceData) builder.addServiceData(ParcelUuid.fromString(s.uuid), s.data.toByteArray())
    for (m in manufacturerData) builder.addManufacturerData(m.companyId, m.data.toByteArray())
    return builder.build()
}
