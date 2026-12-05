package dev.toolbox.feature.blescan.translate

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleManufacturerData
import dev.toolbox.core.source.bluetooth.BleServiceData
import dev.toolbox.core.source.bluetooth.bleUuid16

/** 测试里写字节向量用：`bytes(0x07, 0x19, …)`。 */
internal fun bytes(vararg v: Int): BleBytes = BleBytes(ByteArray(v.size) { v[it].toByte() })

/** [n] 个 0 字节接在后面。 */
internal fun zeros(n: Int): IntArray = IntArray(n)

internal fun appleAd(vararg v: Int): BleAdData = BleAdData(manufacturerData = listOf(BleManufacturerData(0x004C, bytes(*v))))

internal fun serviceAd(uuid16: Int, vararg v: Int): BleAdData =
    BleAdData(serviceData = listOf(BleServiceData(bleUuid16(uuid16.toLong()), bytes(*v))))
