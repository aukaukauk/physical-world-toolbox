package dev.toolbox.feature.datasource

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.ui.color
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.SourcePill
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 厂商私有传感器组里的一项。 */
data class VendorSensorItem(val key: SourceKey, val name: String)

/**
 * 这一版没有详情页的数据源（GNSS、电池、Wi-Fi、蜂窝、蓝牙、GNSS 原始观测量）和「厂商私有传感器」这一组。
 *
 * @property vendorSensors 厂商私有传感器组的成员（只有 [DataSourceId.VENDOR_SENSORS] 用），点进去是各自的数据源页。
 */
data class PendingSourceUiState(
    val id: DataSourceId,
    val tools: List<ToolChip> = emptyList(),
    val vendorSensors: List<VendorSensorItem> = emptyList(),
)

/** 内容都是静态的，构造时定好。 */
class PendingSourceViewModel(id: DataSourceId, catalog: ToolCatalog, hardware: HardwareInventory) : ViewModel() {
    val state = PendingSourceUiState(
        id = id,
        tools = toolChips(catalog.usingSource(id)) { hardware.supports(it) },
        vendorSensors = if (id == DataSourceId.VENDOR_SENSORS) {
            hardware.vendorSensors.map { VendorSensorItem(it.key, it.name) }
        } else {
            emptyList()
        },
    )
}

@Composable
internal fun PendingSourceRoute(id: DataSourceId, nav: AppNavigator) {
    val vm = appViewModel(key = "pending:" + id.name) { PendingSourceViewModel(id, it.catalog, it.hardware) }
    PendingSourceScreen(vm.state, onBack = nav::back, onTool = nav::openTool, onSensor = nav::openDataSource)
}

/**
 * 没有详情页的数据源：名称、说明（这一版还没接入）、参照、用到它的工具。不订阅、不申请权限，没有曲线和按钮。
 * 「厂商私有传感器」这一组列出本机的每一个，点进去是它自己的数据源页（DataVendor 稿）。
 */
@Composable
fun PendingSourceScreen(
    state: PendingSourceUiState,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    onSensor: (SourceKey) -> Unit,
) {
    ToolScaffold(
        title = stringResource(state.id.title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        sectionGap = ToolboxDimens.SectionGapCompact,
    ) {
        if (state.id == DataSourceId.VENDOR_SENSORS) {
            VendorGroup(state.vendorSensors, onSensor)
        } else {
            StatusPanel(stringResource(R.string.datasource_blocked_title), stringResource(R.string.datasource_pending))
        }
        state.id.reference?.let { NoteBar(stringResource(it), label = stringResource(R.string.ui_note_reference)) }
        UsedByRow(state.tools, onTool)
    }
}

@Composable
private fun VendorGroup(sensors: List<VendorSensorItem>, onSensor: (SourceKey) -> Unit) {
    if (sensors.isEmpty()) {
        StatusPanel(
            stringResource(R.string.datasource_vendor_group_label),
            stringResource(R.string.datasource_vendor_group_empty),
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.datasource_vendor_group_label),
            style = ToolboxTheme.typography.sectionLabel,
            color = ToolboxTheme.colors.inkSecondary,
        )
        PillRow {
            val dot = DataSourceId.VENDOR_SENSORS.category.color.container
            sensors.forEach { s -> SourcePill(s.name, onClick = { onSensor(s.key) }, dotColor = dot) }
        }
    }
}

// ── 预览 ──

@Preview(name = "数据源 · 待接入（Wi-Fi）", widthDp = 390, heightDp = 700)
@Composable
private fun PendingWifiPreview() {
    ToolboxTheme(reducedMotion = true) {
        PendingSourceScreen(
            PendingSourceUiState(DataSourceId.WIFI, toolChips(ToolCatalog.usingSource(DataSourceId.WIFI)) { true }),
            onBack = {},
            onTool = {},
            onSensor = {},
        )
    }
}

@Preview(name = "数据源 · 厂商私有传感器组", widthDp = 390, heightDp = 800)
@Composable
private fun VendorGroupPreview() {
    ToolboxTheme(reducedMotion = true) {
        PendingSourceScreen(
            PendingSourceUiState(
                DataSourceId.VENDOR_SENSORS,
                vendorSensors = listOf(
                    VendorSensorItem(SourceKey.Sensor(33_171_027, "xiaomi.sensor.ambientlight.factory", "xiaomi", false), "xiaomi.sensor.ambientlight.factory"),
                    VendorSensorItem(SourceKey.Sensor(65_537, "Hall Effect Sensor", "AKM", false), "Hall Effect Sensor"),
                    VendorSensorItem(SourceKey.Sensor(65_550, "Device Aware Light", "Google", false), "Device Aware Light"),
                ),
            ),
            onBack = {},
            onTool = {},
            onSensor = {},
        )
    }
}
