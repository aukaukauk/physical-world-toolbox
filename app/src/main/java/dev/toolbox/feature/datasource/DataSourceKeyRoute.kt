package dev.toolbox.feature.datasource

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.datasource.radio.BluetoothDetailRoute
import dev.toolbox.feature.datasource.radio.CellularDetailRoute
import dev.toolbox.feature.datasource.radio.GnssMeasurementsDetailRoute
import dev.toolbox.feature.datasource.radio.WifiDetailRoute

/**
 * 数据源页入口（导航图调用这一个）。签名固定。
 *
 * - 麦克风 → [MicDetailRoute]。
 * - 电池 → [BatteryDetailRoute]。
 * - 厂商私有这一组 → [VendorSensorsRoute]（列表；组里每一个用 [SourceKey.Sensor] 打开传感器页）。
 * - Wi-Fi → [WifiDetailRoute]；蜂窝小区 → [CellularDetailRoute]。
 * - 传感器（九种的默认实例、计步，以及系统传感器列表里的其余每一个，含厂商私有）→ [SensorDetailRoute]，
 *   版式按 [SensorLayouts.of] 选。
 * - 蓝牙 → [BluetoothDetailRoute]；GNSS 原始观测量 → [GnssMeasurementsDetailRoute]（`radio` 包）。
 * - 这一版没有详情页的（GNSS）→ [PendingSourceRoute]。
 */
@Composable
fun DataSourceRoute(key: SourceKey, nav: AppNavigator) {
    when {
        key.builtinId == DataSourceId.MICROPHONE -> MicDetailRoute(nav)
        key.builtinId == DataSourceId.BATTERY -> BatteryDetailRoute(nav)
        key.builtinId == DataSourceId.VENDOR_SENSORS -> VendorSensorsRoute(nav)
        key.builtinId == DataSourceId.WIFI -> WifiDetailRoute(nav)
        key.builtinId == DataSourceId.CELLULAR -> CellularDetailRoute(nav)
        key.builtinId == DataSourceId.BLUETOOTH -> BluetoothDetailRoute(nav)
        key.builtinId == DataSourceId.GNSS_MEASUREMENTS -> GnssMeasurementsDetailRoute(nav)
        key is SourceKey.Builtin && SensorTypes.typeOf(key.id) == null -> PendingSourceRoute(key.id, nav)
        else -> SensorDetailRoute(key, nav)
    }
}

/** v0.0.1 的写法，等同于 `DataSourceRoute(source.key, nav)`。 */
@Composable
fun DataSourceRoute(source: DataSourceId, nav: AppNavigator) = DataSourceRoute(source.key, nav)
