package dev.toolbox.feature.blesensor

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiseInterval
import dev.toolbox.core.bleperipheral.AdvertiseSpec
import dev.toolbox.core.bleperipheral.AdvertiseTxPower
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleServiceData
import dev.toolbox.core.source.bluetooth.bleUuid16
import dev.toolbox.core.source.bluetooth.macTail
import java.util.Locale
import kotlin.math.roundToLong

/*
 * BLE 传感器页的状态和纯计算：要发的广播、页面状态、读数区放什么、几处格式化。单元测试覆盖。
 */

/** 一条带时间戳的读数（`SystemClock.elapsedRealtimeNanos()` 基准，同数据源）。 */
data class SensorSample(val value: Float, val timestampNanos: Long)

/**
 * 要发的广播：BTHome 服务数据，服务端开起来时再带上环境传感服务的 UUID 并做成可连接的。
 * 可连接的广播系统才加 Flags（BlueZ 这类接收端要靠它），合计 3 + 4 + (4 + 13) = 24 字节，不超 31。
 */
fun sensorAdvertisement(serviceData: ByteArray, connectable: Boolean): AdvertiseSpec {
    val data = BleAdData(
        serviceUuids = if (connectable) listOf(bleUuid16(SensorGattIds.ENVIRONMENTAL_SENSING.toLong())) else emptyList(),
        serviceData = listOf(BleServiceData(bleUuid16(BTHOME_SERVICE_UUID16.toLong()), BleBytes(serviceData))),
    )
    return AdvertiseSpec(data, connectable, AdvertiseInterval.NORMAL, AdvertiseTxPower.MEDIUM)
}

/** 页面的全部状态。 */
data class BleSensorUiState(
    /** 本机有低功耗蓝牙。 */
    val bluetoothLe: Boolean,
    val hasPressure: Boolean,
    val hasLight: Boolean,
    val bluetoothOn: Boolean,
    /** 点了「开始」、还没停：服务端和广播这一轮还算数。 */
    val running: Boolean = false,
    val advertiser: AdvertiserState = AdvertiserState.Idle,
    val server: ServerState = ServerState.Closed,
    /** 这一秒的平均气压（hPa）。 */
    val pressureHpa: Double? = null,
    val lux: Double? = null,
    val batteryPercent: Int? = null,
    /** 这一轮广播的包序号；没在发时为 null。 */
    val packetId: Int? = null,
    /** 这一轮开始以后广播内容换了几次。 */
    val updates: Int = 0,
    /** 这一轮最近发出的服务数据；没在发时为 null。 */
    val sentPayload: BleBytes? = null,
    /** 这一轮的广播可连接（服务端开起来了）。 */
    val connectable: Boolean = false,
) {
    /** 有低功耗蓝牙，而且气压计、光线传感器至少有一个。 */
    val present: Boolean get() = bluetoothLe && (hasPressure || hasLight)

    val advertising: Boolean get() = running && advertiser is AdvertiserState.Advertising

    val paused: Boolean get() = running && advertiser is AdvertiserState.Paused

    /** 点了「开始」、还没开始发（服务端在加服务或广播已交给系统）。 */
    val starting: Boolean
        get() = running && (advertiser is AdvertiserState.Starting || (advertiser is AdvertiserState.Idle && server !is ServerState.Failed))

    /** 芯片不能当外设发广播：主读数区换成说明，主按钮禁用。 */
    val advertiserUnsupported: Boolean
        get() = (advertiser as? AdvertiserState.Failed)?.reason == AdvertiseFailure.UNSUPPORTED

    /** 读过或订阅过的设备。 */
    val readers: List<String> get() = (server as? ServerState.Open)?.readers.orEmpty()

    /** 服务端这一轮没开起来，只发广播。 */
    val serverFailed: Boolean get() = server is ServerState.Failed

    /** 主读数：有气压计时是气压，没有就是照度。 */
    val heroIsPressure: Boolean get() = hasPressure

    /** 广播里的服务数据：在发时是发出去的那一份，否则按当前读数预演一份（包序号 0）。 */
    val payload: BleBytes
        get() = sentPayload ?: BleBytes(encodeBtHome(BtHomeReadings(0, batteryPercent, pressureHpa, lux)))

    val canStart: Boolean get() = present && bluetoothOn && !advertiserUnsupported
}

/** 主读数区放什么，按顺序排查。 */
enum class BleSensorPanel {
    /** 本机没有低功耗蓝牙，或者气压计、光线传感器一个也没有。 */
    ABSENT,

    /** 还没有「附近设备」权限。 */
    PROMPT,
    BLUETOOTH_OFF,

    /** 芯片不能当外设发广播（系统回了「不支持」）。 */
    NO_ADVERTISER,
    MAIN,
}

/** @param permissionReady 权限闸门放行了（Android 11 及以下恒为真）。 */
fun bleSensorPanel(state: BleSensorUiState, permissionReady: Boolean): BleSensorPanel = when {
    !state.present -> BleSensorPanel.ABSENT
    !permissionReady -> BleSensorPanel.PROMPT
    !state.bluetoothOn -> BleSensorPanel.BLUETOOTH_OFF
    state.advertiserUnsupported -> BleSensorPanel.NO_ADVERTISER
    else -> BleSensorPanel.MAIN
}

/** 主按钮能不能点：进行中总能点「停止」；否则要权限和开关都齐。 */
fun bleSensorToggleEnabled(state: BleSensorUiState, permissionReady: Boolean): Boolean =
    state.running || (permissionReady && state.canStart)

/** 状态标签的种类。 */
enum class BleSensorChip { IDLE, STARTING, ADVERTISING, PAUSED, FAILED }

fun bleSensorChip(state: BleSensorUiState): BleSensorChip = when {
    state.advertiser is AdvertiserState.Failed -> BleSensorChip.FAILED
    !state.running -> BleSensorChip.IDLE
    state.advertising -> BleSensorChip.ADVERTISING
    state.paused -> BleSensorChip.PAUSED
    else -> BleSensorChip.STARTING
}

/** 读数区那句说明里设成读屏活动区域、一变就念的部分。 */
enum class BleSensorStatusLive {
    /** 整句：说的是状态本身或没发出去的原因。 */
    WHOLE,

    /**
     * 只有「几台设备连着」那半句。前半句的更新次数读数一变就加一，设了读屏几乎每秒重念一遍，不设；
     * 设备数难得变一次，有的手机连上后照旧广播、状态标签不变，靠它念出有设备连上或断开。
     */
    READERS,
}

fun bleSensorStatusLive(chip: BleSensorChip): BleSensorStatusLive =
    if (chip == BleSensorChip.ADVERTISING) BleSensorStatusLive.READERS else BleSensorStatusLive.WHOLE

/** 气压：一位小数。 */
fun formatPressure(hpa: Double?): String? =
    hpa?.takeIf { it.isFinite() }?.let { String.format(Locale.ROOT, "%.1f", it) }

/** 照度：整数。 */
fun formatLux(lux: Double?): String? = lux?.takeIf { it.isFinite() }?.roundToLong()?.toString()

/**
 * 读数设备的列表文字：每台只取地址末两段（完整地址不上屏），交给 [label] 套上前缀，用 [separator] 连起来。
 */
fun formatReaders(addresses: List<String>, separator: String, label: (String) -> String): String =
    addresses.joinToString(separator) { label(macTail(it)) }
