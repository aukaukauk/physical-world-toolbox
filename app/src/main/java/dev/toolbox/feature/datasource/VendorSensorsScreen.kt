package dev.toolbox.feature.datasource

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.Routes
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.ui.color
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TitleFit
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.sharedCard

/** 厂商私有传感器组页面入口（首页「厂商私有 · N 个」、设备本体分类页「背后的数据源」）。 */
@Composable
internal fun VendorSensorsRoute(nav: AppNavigator) {
    val vm = appViewModel(key = "vendor-sensors") { VendorSensorsViewModel(it.hardware) }
    VendorSensorsScreen(rows = vm.rows, onBack = nav::back, onSensor = nav::openDataSource)
}

/**
 * 厂商私有传感器组页面：参照说明、「本机的厂商私有传感器 · N 个」，下面每个传感器一行（名称、「字符串类型 · 厂商」、
 * 最高采样率或上报方式），行的样式和首页「全部传感器」一样。点开是通用的传感器数据源页（原始数组）。
 *
 * 只有一个也照样列出来，不直接跳过去。本机一个都没有时首页和分类页都不给入口，这里只防万一写一句空状态。
 * 列表是静态信息，不订阅、不轮询，所以没有录制 / 导出，也没有「用到它的工具」（没有工具读厂商私有传感器）。
 */
@Composable
fun VendorSensorsScreen(
    rows: List<VendorSensorRow>,
    onBack: () -> Unit,
    onSensor: (SourceKey) -> Unit,
) {
    ToolScaffold(
        title = stringResource(DataSourceId.VENDOR_SENSORS.title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        sectionGap = ToolboxDimens.SectionGapCompact,
    ) {
        if (rows.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.source_vendor_list_empty_title),
                message = stringResource(R.string.source_vendor_list_empty_message),
                icon = SourceIcons.Sensor,
            )
        } else {
            NoteBar(stringResource(R.string.source_vendor_list_note), label = stringResource(R.string.ui_note_reference))
            Column(verticalArrangement = Arrangement.spacedBy(RowGap)) {
                Text(
                    text = stringResource(R.string.source_vendor_list_header, rows.size),
                    style = ToolboxTheme.typography.secondaryButton,
                    color = ToolboxTheme.colors.ink,
                    modifier = Modifier.semantics { heading() },
                )
                rows.forEach { row -> VendorSensorRowItem(row, onClick = { onSensor(row.key) }) }
            }
        }
    }
}

/** 行间距 8，和首页列表一样。 */
private val RowGap = 8.dp

/**
 * 一行：和首页「全部传感器」的行同一个样式（白底圆角行、分类色圆点图标、名称、次要文字的副标题、小标签）。
 * 厂商传感器的名字常是一长串不带空格的 `xxx.sensor.yyy`，在「.」「_」后面断行（[TitleFit.breakable]）。
 */
@Composable
private fun VendorSensorRowItem(row: VendorSensorRow, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val type = row.stringType ?: stringResource(R.string.source_vendor_list_type_number, row.type)
    val subtitle = if (row.vendor.isEmpty()) type else stringResource(R.string.source_vendor_list_subtitle, type, row.vendor)
    val rate = when (val r = row.rate) {
        is VendorRate.Max -> stringResource(R.string.source_vendor_list_rate_max, DetailFormat.rate(r.hz).orEmpty())
        is VendorRate.Mode -> stringResource(r.mode.label)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sharedCard(Routes.dataSource(row.key), ToolboxTheme.shapes.row)
            .pressable(onClick = onClick)
            .clip(ToolboxTheme.shapes.row)
            .background(colors.card)
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 28 dp 分类色圆里一个 18 dp 图标，装饰，读屏跳过
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(Category.DEVICE.color.container),
            contentAlignment = Alignment.Center,
        ) {
            Icon(SourceIcons.Sensor, contentDescription = null, tint = colors.ink, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(TitleFit.breakable(row.name.ifEmpty { type }), style = typography.segment, color = colors.ink)
            Text(TitleFit.breakable(subtitle), style = typography.label, color = colors.inkSecondary)
            Tag(rate, modifier = Modifier.padding(top = 2.dp), compact = true)
        }
    }
}

// ── 预览 ──

private val previewRows = listOf(
    VendorSensorRow(
        SourceKey.Sensor(65_571, "qti.sensor.amd_lite Wakeup Significant Motion Detector", "Qualcomm", false),
        "qti.sensor.amd_lite Wakeup Significant Motion Detector", "Qualcomm", 65_571, "qti.sensor.amd_lite",
        VendorRate.Mode(ReportingMode.ON_CHANGE),
    ),
    VendorSensorRow(
        SourceKey.Sensor(33_171_027, "xiaomi.sensor.aod.ambient_light_and_proximity_fusion", "Xiaomi", false),
        "xiaomi.sensor.aod.ambient_light_and_proximity_fusion", "Xiaomi", 33_171_027, "xiaomi.sensor.aod",
        VendorRate.Max(100f),
    ),
    VendorSensorRow(
        SourceKey.Sensor(65_600, "Pickup Gesture", "", false),
        "Pickup Gesture", "", 65_600, null,
        VendorRate.Mode(ReportingMode.ONE_SHOT),
    ),
)

@Preview(name = "数据源 · 厂商私有传感器", widthDp = 390, heightDp = 844)
@Composable
private fun VendorSensorsPreview() {
    ToolboxTheme(reducedMotion = true) {
        VendorSensorsScreen(previewRows, onBack = {}, onSensor = {})
    }
}

@Preview(name = "数据源 · 厂商私有传感器（窄屏大字）", widthDp = 360, heightDp = 1200, fontScale = 1.5f)
@Composable
private fun VendorSensorsLargeFontPreview() {
    ToolboxTheme(reducedMotion = true) {
        VendorSensorsScreen(previewRows.take(2), onBack = {}, onSensor = {})
    }
}

@Preview(name = "数据源 · 厂商私有传感器（没有）", widthDp = 390, heightDp = 700)
@Composable
private fun VendorSensorsEmptyPreview() {
    ToolboxTheme(reducedMotion = true) {
        VendorSensorsScreen(emptyList(), onBack = {}, onSensor = {})
    }
}
