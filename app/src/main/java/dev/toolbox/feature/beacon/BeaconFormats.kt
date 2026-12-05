package dev.toolbox.feature.beacon

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleManufacturerData
import dev.toolbox.core.source.bluetooth.BleServiceData
import dev.toolbox.core.source.bluetooth.COMPANY_APPLE
import dev.toolbox.core.source.bluetooth.EDDYSTONE_UUID

/*
 * 信标的三种格式怎么编成广播内容，以及哪些公司编号不发。纯函数，单元测试覆盖；
 * 和 core/source/bluetooth 里的解码函数（iBeaconOf、eddystoneFrameOf）互为反方向。
 */

/** 1 米处标定功率的范围（dBm）。 */
const val MEASURED_POWER_MIN = -100
const val MEASURED_POWER_MAX = -20
const val MEASURED_POWER_DEFAULT = -59

/** 自定义厂商数据最多几个字节：传统广播 31 字节，减去长度、类型、公司编号 4 字节。 */
const val CUSTOM_PAYLOAD_MAX_BYTES = 27

/** 蓝牙组织留给测试用的公司编号。 */
const val COMPANY_TEST = 0xFFFF

/**
 * 十六进制串 → 字节。忽略空白和连字符；位数为奇数或有别的字符时返回 null。
 */
fun parseHex(text: String): ByteArray? {
    val clean = text.filterNot { it.isWhitespace() || it == '-' }
    if (clean.length % 2 != 0 || clean.any { it.digitToIntOrNull(16) == null }) return null
    return ByteArray(clean.length / 2) { clean.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}

/** 固定字节数的十六进制字段（UUID、命名空间、实例）。位数不对时返回 null。 */
fun parseHexExact(text: String, bytes: Int): ByteArray? = parseHex(text)?.takeIf { it.size == bytes }

/**
 * iBeacon 的厂商数据：苹果的公司编号，数据 23 字节 = `02 15` + UUID 16 字节（大端，和写出来的顺序一样）
 * + Major、Minor 各 2 字节大端 + 1 米处标定功率 1 字节（有符号）。
 *
 * @param uuid 32 位十六进制，可带连字符，大小写都行。
 */
fun iBeaconData(uuid: String, major: Int, minor: Int, measuredPowerDbm: Int): BleManufacturerData {
    val id = requireNotNull(parseHexExact(uuid, 16)) { "UUID 要 32 位十六进制" }
    require(major in 0..0xFFFF && minor in 0..0xFFFF)
    val data = byteArrayOf(0x02, 0x15) + id +
        byteArrayOf((major shr 8).toByte(), major.toByte(), (minor shr 8).toByte(), minor.toByte(), measuredPowerDbm.toByte())
    return BleManufacturerData(COMPANY_APPLE, BleBytes(data))
}

/** iBeacon 的完整广播内容：只有这一条厂商数据。 */
fun iBeaconAd(uuid: String, major: Int, minor: Int, measuredPowerDbm: Int): BleAdData =
    BleAdData(manufacturerData = listOf(iBeaconData(uuid, major, minor, measuredPowerDbm)))

/**
 * Eddystone 帧里的发射功率：规范要的是「0 米处」的值，按惯例取 1 米处标定功率 + 41，夹在 −100…20。
 */
fun eddystoneTxPower(measuredPowerDbm: Int): Int = (measuredPowerDbm + 41).coerceIn(-100, 20)

/**
 * Eddystone-UID 帧（服务数据，UUID 0xFEAA），20 字节 = 帧类型 `00` + 发射功率 1 字节 + 命名空间 10 字节
 * + 实例 6 字节 + 保留 `00 00`。
 *
 * @param namespace 20 位十六进制。
 * @param instance 12 位十六进制。
 */
fun eddystoneUid(namespace: String, instance: String, measuredPowerDbm: Int): BleServiceData {
    val ns = requireNotNull(parseHexExact(namespace, 10)) { "命名空间要 20 位十六进制" }
    val inst = requireNotNull(parseHexExact(instance, 6)) { "实例要 12 位十六进制" }
    val data = byteArrayOf(0x00, eddystoneTxPower(measuredPowerDbm).toByte()) + ns + inst + byteArrayOf(0x00, 0x00)
    return BleServiceData(EDDYSTONE_UUID, BleBytes(data))
}

/** Eddystone 的完整广播内容：服务 UUID 表里放 0xFEAA，再加 UID 帧的服务数据。 */
fun eddystoneAd(namespace: String, instance: String, measuredPowerDbm: Int): BleAdData =
    BleAdData(serviceUuids = listOf(EDDYSTONE_UUID), serviceData = listOf(eddystoneUid(namespace, instance, measuredPowerDbm)))

/** 自定义：一条厂商数据。 */
fun customAd(companyId: Int, payload: ByteArray): BleAdData =
    BleAdData(manufacturerData = listOf(BleManufacturerData(companyId, BleBytes(payload))))

/**
 * 自定义页签不发的公司编号。这几家的手机会对自家格式的广播弹配对窗口或别的提示，
 * 发出去等于冒充别人的设备；iBeacon 走自己的页签。
 */
object BeaconGuard {
    private val BLOCKED = setOf(
        COMPANY_APPLE, // 苹果：iBeacon 以外的格式会触发靠近配对、查找网络
        0x0006, // 微软：Swift Pair
        0x0075, // 三星
        0x00E0, // 谷歌
        0x038F, // 小米
    )

    fun blocked(companyId: Int): Boolean = companyId in BLOCKED
}
