package dev.toolbox.feature.blescan.translate

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.COMPANY_APPLE
import dev.toolbox.core.source.bluetooth.bleUuid16
import dev.toolbox.core.tr

/*
 * 认查找网络的跟踪器（AirTag 一类）：哪个网络、自己报的是否已和主人分开、电量。蓝牙扫描页的广播翻译用。
 * 苹果、三星的格式是社区逆向出来的；防跟踪标准按 IETF 的草案；Find Hub 按 Google 快速配对规范里的扩展。
 */

enum class TrackerNetwork { APPLE_FIND_MY, GOOGLE_FIND_HUB, DULT, SAMSUNG_SMARTTAG, TILE, CHIPOLO, PEBBLEBEE }

/** 跟踪器自己报的状态。[UNKNOWN] 是广播里看不出，不等于在主人身边。 */
enum class TrackerState { SEPARATED, NEAR_OWNER, UNKNOWN }

/** 苹果查找网络里的设备类型（状态字节的 bit 4–5：0、1、2、3）。[DEVICE] 是离线的手机、平板、电脑。 */
enum class AppleKind { DEVICE, AIRTAG, ACCESSORY, AIRPODS }

/** 苹果状态字节 bit 6–7 的电量档（0 满 … 3 很低）。 */
enum class TrackerBattery { FULL, MEDIUM, LOW, CRITICAL }

/**
 * 一次认出的跟踪器。
 *
 * @property appleKind 只有苹果查找网络有。
 * @property battery 只有苹果查找网络有。
 * @property networkId 只有防跟踪标准有：广播里的网络编号，原样显示（草案里的登记表还是空的）。
 */
data class TrackerSighting(
    val network: TrackerNetwork,
    val state: TrackerState,
    val appleKind: AppleKind? = null,
    val battery: TrackerBattery? = null,
    val networkId: Int? = null,
)

/** 苹果 Continuity 里查找网络那一段的类型。 */
internal const val CONTINUITY_FIND_MY = 0x12

/** 离线查找的完整帧内容长度：带着公钥，是和主人分开以后才发的。 */
private const val FIND_MY_SEPARATED_LENGTH = 25

/** 和主人在一起时发的短帧内容长度。 */
private const val FIND_MY_NEAR_OWNER_LENGTH = 2

private val UUID_FIND_HUB = bleUuid16(0xFEAA)
private val UUID_DULT = bleUuid16(0xFCB2)
private val UUID_SMARTTAG = bleUuid16(0xFD5A)
private val UUID_TILE = bleUuid16(0xFEED)
private val UUID_CHIPOLO = bleUuid16(0xFE33)
private val UUID_PEBBLEBEE = bleUuid16(0xFA25)

/**
 * 广播是查找网络跟踪器的时候认出来，否则 null。按顺序判断，第一个命中的算：
 * 苹果查找网络、Find Hub、防跟踪标准、三星 SmartTag、只看服务 UUID 的 Tile / Chipolo / Pebblebee。
 * 坏数据不抛异常，当作不是。
 */
fun trackerOf(ad: BleAdData): TrackerSighting? = runCatching { findTracker(ad) }.getOrNull()

/** [trackerOf] 去掉兜底的那一层；每一步自己查长度，单元测试直接调它，确认坏数据不靠兜底也不抛。 */
internal fun findTracker(ad: BleAdData): TrackerSighting? {
    appleFindMy(ad)?.let { return it }
    serviceData(ad, UUID_FIND_HUB)?.let { d ->
        // 0x40、0x41 是 Find Hub 的帧；同一个 UUID 下的其他帧类型是 Eddystone 信标，不算
        when (if (d.isEmpty()) -1 else d[0]) {
            0x41 -> return TrackerSighting(TrackerNetwork.GOOGLE_FIND_HUB, TrackerState.SEPARATED)
            0x40 -> return TrackerSighting(TrackerNetwork.GOOGLE_FIND_HUB, TrackerState.UNKNOWN)
        }
    }
    serviceData(ad, UUID_DULT)?.takeIf { it.size >= 2 }?.let { d ->
        val state = if (d[1] and 0x01 == 1) TrackerState.NEAR_OWNER else TrackerState.SEPARATED
        return TrackerSighting(TrackerNetwork.DULT, state, networkId = d[0])
    }
    serviceData(ad, UUID_SMARTTAG)?.takeIf { it.size >= 1 }?.let { d ->
        val state = when (d[0] and 0x07) {
            2, 3 -> TrackerState.SEPARATED // 离线、长时间离线
            4, 5, 6 -> TrackerState.NEAR_OWNER
            else -> TrackerState.UNKNOWN // 1 是刚断开，其余没见过
        }
        return TrackerSighting(TrackerNetwork.SAMSUNG_SMARTTAG, state)
    }
    val uuids = ad.serviceUuids + ad.serviceData.map { it.uuid }
    return when {
        UUID_TILE in uuids -> TrackerSighting(TrackerNetwork.TILE, TrackerState.UNKNOWN)
        UUID_CHIPOLO in uuids -> TrackerSighting(TrackerNetwork.CHIPOLO, TrackerState.UNKNOWN)
        UUID_PEBBLEBEE in uuids -> TrackerSighting(TrackerNetwork.PEBBLEBEE, TrackerState.UNKNOWN)
        else -> null
    }
}

private fun appleFindMy(ad: BleAdData): TrackerSighting? {
    for (m in ad.manufacturerData) {
        if (m.companyId != COMPANY_APPLE) continue
        val content = continuityMessages(m.data).firstOrNull { it.first == CONTINUITY_FIND_MY }?.second ?: continue
        val state = when (content.size) {
            FIND_MY_SEPARATED_LENGTH -> TrackerState.SEPARATED
            FIND_MY_NEAR_OWNER_LENGTH -> TrackerState.NEAR_OWNER
            else -> TrackerState.UNKNOWN
        }
        val status = if (content.isEmpty()) null else content[0]
        return TrackerSighting(
            network = TrackerNetwork.APPLE_FIND_MY,
            state = state,
            appleKind = status?.let { AppleKind.entries[(it shr 4) and 0x03] },
            battery = status?.let { TrackerBattery.entries[(it shr 6) and 0x03] },
        )
    }
    return null
}

private fun serviceData(ad: BleAdData, uuid: String): BleBytes? =
    ad.serviceData.firstOrNull { it.uuid == uuid }?.data

/** 跟踪器的名称。 */
fun trackerTitle(s: TrackerSighting): String = when (s.network) {
    TrackerNetwork.APPLE_FIND_MY -> when (s.appleKind) {
        AppleKind.AIRTAG -> "AirTag"
        AppleKind.ACCESSORY -> tr("查找网络配件", "Find My accessory")
        AppleKind.AIRPODS -> "AirPods"
        AppleKind.DEVICE -> tr("离线的苹果设备", "Offline Apple device")
        null -> tr("查找网络设备", "Find My device")
    }
    TrackerNetwork.GOOGLE_FIND_HUB -> tr("Find Hub 跟踪器", "Find Hub tracker")
    TrackerNetwork.DULT -> tr("防跟踪标准跟踪器", "DULT tracker")
    TrackerNetwork.SAMSUNG_SMARTTAG -> tr("三星 SmartTag", "Samsung SmartTag")
    TrackerNetwork.TILE -> "Tile"
    TrackerNetwork.CHIPOLO -> "Chipolo"
    TrackerNetwork.PEBBLEBEE -> "Pebblebee"
}
