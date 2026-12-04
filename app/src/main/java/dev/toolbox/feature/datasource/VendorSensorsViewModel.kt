package dev.toolbox.feature.datasource

import androidx.lifecycle.ViewModel
import dev.toolbox.core.source.HardwareInventory

/**
 * 厂商私有传感器组页面。清单是启动时探测好的静态信息（[HardwareInventory.vendorSensors]），
 * 这里只排好顺序；不订阅任何传感器，点开某一个才由传感器数据源页订阅。
 */
class VendorSensorsViewModel(hardware: HardwareInventory) : ViewModel() {
    val rows: List<VendorSensorRow> = vendorSensorRows(hardware.vendorSensors)
}
