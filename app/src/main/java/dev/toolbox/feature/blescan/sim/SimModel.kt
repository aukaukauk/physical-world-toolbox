package dev.toolbox.feature.blescan.sim

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiseInterval
import dev.toolbox.core.bleperipheral.AdvertiseSpec
import dev.toolbox.core.bleperipheral.HostCharacteristic
import dev.toolbox.core.bleperipheral.HostKey
import dev.toolbox.core.bleperipheral.HostService
import dev.toolbox.core.bleperipheral.HostStats
import dev.toolbox.core.bleperipheral.packAdvertising
import dev.toolbox.core.fixed
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.feature.blescan.link.WriteCheck
import dev.toolbox.feature.blescan.link.parseHex
import java.util.UUID

/*
 * 手机模拟一台蓝牙设备的纯逻辑：几种现成的设备各有哪些服务、值怎么编成字节、广播里放什么，自定义的服务怎么存。
 * 不碰 Android 的类，单元测试覆盖。
 */

enum class SimKind { HEART, BATTERY, CLIMATE, CUSTOM }

/** 自定义的一个特征。服务的 UUID 写在特征上，同一个服务的几个特征写同一个。 */
data class SimCharacteristic(
    val service: UUID,
    val uuid: UUID,
    val read: Boolean = true,
    val write: Boolean = false,
    val notify: Boolean = false,
    val value: BleBytes = BleBytes(ByteArray(0)),
)

/** 照抄来的广播。[from] 是那台设备的名称，没有名称为 null。 */
data class CopiedAdvert(val from: String?, val data: BleAdData)

/**
 * 要模拟成什么样。
 *
 * @property temperature 温度，0.1 °C。
 * @property copied 广播内容照这一份发；为 null 时广播自己的服务 UUID。
 * @property withName 广播里带上手机的蓝牙名称。
 */
data class SimConfig(
    val kind: SimKind = SimKind.HEART,
    val heartRate: Int = 72,
    val battery: Int = 80,
    val temperature: Int = 235,
    val humidity: Int = 45,
    val custom: List<SimCharacteristic> = DEFAULT_CUSTOM,
    val copied: CopiedAdvert? = null,
    val withName: Boolean = false,
)

val HEART_RANGE = 30..240
val PERCENT_RANGE = 0..100
val TEMPERATURE_RANGE = -400..1250

/** 第一次用时给的一个特征，能读、能写、能订阅。 */
val DEFAULT_CUSTOM: List<SimCharacteristic> = listOf(
    SimCharacteristic(uuid16(0xFFF0), uuid16(0xFFF1), read = true, write = true, notify = true, value = BleBytes(byteArrayOf(0x01, 0x3F))),
)

private fun u16(value: Int) = BleBytes(byteArrayOf(value.toByte(), (value shr 8).toByte()))
private fun u8(value: Int) = BleBytes(byteArrayOf(value.toByte()))

/** 这份设置对应的服务和特征，值是现在的值。 */
fun simServices(config: SimConfig): List<HostService> = when (config.kind) {
    SimKind.HEART -> listOf(
        HostService(
            uuid16(0x180D),
            listOf(
                // 心率测量：标志字节 0 表示心率占一个字节、不带别的字段（Heart Rate Service 1.0 §3.1）
                HostCharacteristic(uuid16(0x2A37), read = false, write = false, notify = true, value = BleBytes(byteArrayOf(0, config.heartRate.toByte()))),
                // 佩戴部位：1 是胸口
                HostCharacteristic(uuid16(0x2A38), read = true, write = false, notify = false, value = u8(1)),
            ),
        ),
    )
    SimKind.BATTERY -> listOf(
        HostService(uuid16(0x180F), listOf(HostCharacteristic(uuid16(0x2A19), read = true, write = false, notify = true, value = u8(config.battery)))),
    )
    // 温度、湿度的单位都是 0.01
    SimKind.CLIMATE -> listOf(
        HostService(
            uuid16(0x181A),
            listOf(
                HostCharacteristic(uuid16(0x2A6E), read = true, write = false, notify = true, value = u16(config.temperature * 10)),
                HostCharacteristic(uuid16(0x2A6F), read = true, write = false, notify = true, value = u16(config.humidity * 100)),
            ),
        ),
    )
    SimKind.CUSTOM -> config.custom.groupBy { it.service }.map { (service, items) ->
        HostService(service, items.map { HostCharacteristic(it.uuid, it.read, it.write, it.notify, it.value) })
    }
}

/** 按服务首次出现的顺序分组，记录每个特征在 [simServices] 中的位置。改值不改变顺序。 */
internal fun customKeys(custom: List<SimCharacteristic>): List<HostKey> {
    if (custom.isEmpty()) return emptyList()
    val groups = HashMap<UUID, Int>()
    val counts = IntArray(custom.size)
    return custom.map { item ->
        val service = groups.getOrPut(item.service) { groups.size }
        HostKey(service, counts[service]++)
    }
}

/** 只有值不一样：不用重开，换值就行。 */
fun sameShape(a: List<HostService>, b: List<HostService>): Boolean {
    fun shape(list: List<HostService>) = list.map { s -> s.uuid to s.characteristics.map { it.copy(value = BleBytes(ByteArray(0))) } }
    return shape(a) == shape(b)
}

/** 广播里放什么：照抄来的那一份，或者自己的服务 UUID。放不下的丢掉。 */
fun simAdvertisement(config: SimConfig): AdvertiseSpec {
    val copied = config.copied?.data?.takeIf { config.kind == SimKind.CUSTOM }
    val data = if (copied != null) {
        BleAdData(serviceUuids = copied.serviceUuids, serviceData = copied.serviceData, manufacturerData = copied.manufacturerData)
    } else {
        BleAdData(serviceUuids = simServices(config).map { it.uuid.toString() })
    }
    val packed = packAdvertising(data, connectable = true, includeName = config.withName)
    return AdvertiseSpec(
        data = packed.data,
        connectable = true,
        interval = AdvertiseInterval.FAST,
        response = packed.response,
        includeName = config.withName,
    )
}

/** 每秒都要发的：心率、温湿度。电量和自定义的只在变了时发。 */
fun sendsEverySecond(kind: SimKind): Boolean = kind == SimKind.HEART || kind == SimKind.CLIMATE

/** 主读数区的数字；自定义的由页面按选中的特征写。 */
fun simNumber(config: SimConfig): String = when (config.kind) {
    SimKind.HEART -> config.heartRate.toString()
    SimKind.BATTERY -> config.battery.toString()
    SimKind.CLIMATE -> temperatureText(config.temperature)
    SimKind.CUSTOM -> ""
}

fun simValue(config: SimConfig): Float? = when (config.kind) {
    SimKind.HEART -> config.heartRate.toFloat()
    SimKind.BATTERY -> config.battery.toFloat()
    SimKind.CLIMATE -> config.temperature / 10f
    SimKind.CUSTOM -> null
}

fun temperatureText(tenths: Int): String =
    (if (tenths < 0) "−" else "") + fixed(kotlin.math.abs(tenths) / 10.0, 1)

// ── 编辑 ──

/** 输入的 UUID：4 位短号（可带 0x），或者完整的 128 位；不对为 null。 */
fun parseUuid(text: String): UUID? {
    val clean = text.trim().removePrefix("0x").removePrefix("0X")
    if (Regex("[0-9A-Fa-f]{4}").matches(clean)) return uuid16(clean.toInt(16))
    val hex = clean.replace("-", "")
    if (!Regex("[0-9A-Fa-f]{32}").matches(hex)) return null
    return UUID.fromString(listOf(hex.substring(0, 8), hex.substring(8, 12), hex.substring(12, 16), hex.substring(16, 20), hex.substring(20)).joinToString("-"))
}

/** 新加的特征：跟着最后一个服务，短号往后数，不和已有的重复。 */
fun nextCharacteristic(custom: List<SimCharacteristic>): SimCharacteristic {
    val service = custom.lastOrNull()?.service ?: DEFAULT_CUSTOM.first().service
    val used = custom.map { it.uuid }.toSet()
    val uuid = (0xFFF1..0xFFFF).map(::uuid16).firstOrNull { it !in used } ?: UUID.randomUUID()
    return SimCharacteristic(service, uuid, value = BleBytes(byteArrayOf(0)))
}

/** 自定义最多这么多个特征。 */
const val MAX_CUSTOM = 16

/** 自定义的服务和一个字符串互转：一个特征一行，「服务 特征 rwn 值」。坏的行跳过。 */
object SimCodec {
    fun encode(items: List<SimCharacteristic>): String = items.joinToString("\n") { c ->
        val props = (if (c.read) "r" else "") + (if (c.write) "w" else "") + (if (c.notify) "n" else "") + "-"
        "${c.service} ${c.uuid} $props ${c.value.hex().replace(" ", "")}".trim()
    }

    fun decode(text: String): List<SimCharacteristic> = text.lines().mapNotNull { line ->
        val parts = line.trim().split(' ')
        val service = parts.getOrNull(0)?.let(::parseUuid) ?: return@mapNotNull null
        val uuid = parts.getOrNull(1)?.let(::parseUuid) ?: return@mapNotNull null
        val props = parts.getOrNull(2) ?: return@mapNotNull null
        val value = (parseHex(parts.getOrNull(3).orEmpty()) as? WriteCheck.Ok)?.bytes ?: BleBytes(ByteArray(0))
        SimCharacteristic(service, uuid, 'r' in props, 'w' in props, 'n' in props, value)
    }.take(MAX_CUSTOM)
}

// ── 页面状态 ──

enum class SimPhase { OFF, STARTING, ON }

/**
 * 模拟页的界面状态（纯数据，预览里直接构造）。
 *
 * @property failure 上一次没发出去的原因；重新开始时清掉。
 * @property trace 最近每秒的数值，画曲线用。
 * @property selected 自定义里选中的是第几个特征。
 */
data class SimUiState(
    val present: Boolean = true,
    val bluetoothOn: Boolean = true,
    val phase: SimPhase = SimPhase.OFF,
    val failure: AdvertiseFailure? = null,
    val config: SimConfig = SimConfig(),
    val stats: HostStats = HostStats(),
    val trace: List<Float> = emptyList(),
    val selected: Int = 0,
    val customReady: Boolean = true,
) {
    val hasServices: Boolean get() = config.kind != SimKind.CUSTOM || (customReady && config.custom.isNotEmpty())
    val running: Boolean get() = phase != SimPhase.OFF
    val selectedCharacteristic: SimCharacteristic? get() = config.custom.getOrNull(selected)
}
