package dev.toolbox.feature.datasource

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.Routes
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.sharedCard

/** 厂商私有传感器清单入口（首页「厂商私有」那一格、设备本体分类页「背后的数据源」）。 */
@Composable
internal fun VendorSensorsRoute(nav: AppNavigator) {
    val vm = appViewModel(key = "vendor-sensors") { VendorSensorsViewModel(it.sources) }
    val live = vm.live.collectAsStateWhenSettled()
    VendorSensorsScreen(rows = vm.rows, live = { live.value }, onBack = nav::back, onSensor = nav::openDataSource)
}

/**
 * 厂商私有传感器的清单：一张白卡片，一行一个，左边名字，右边现在的读数（原始数组的第一个数）。
 * 点开是通用的传感器数据源页。只有一个也照样列出来，不直接跳过去。
 *
 * @param live 各行的读数。传函数：读数来了只重组变了的那几行数字。
 */
@Composable
fun VendorSensorsScreen(
    rows: List<VendorSensorRow>,
    live: () -> Map<SourceKey, Float>,
    onBack: () -> Unit,
    onSensor: (SourceKey) -> Unit,
) {
    SourcePage(
        title = stringResource(DataSourceId.VENDOR_SENSORS.shortTitle),
        onBack = onBack,
        category = DataSourceId.VENDOR_SENSORS.category,
        info = listOf(InfoSheetRow(stringResource(R.string.datasource_vendor_title), stringResource(R.string.source_vendor_list_note))),
        bottomBar = null,
    ) {
        if (rows.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.source_vendor_list_empty_title),
                message = stringResource(R.string.source_vendor_list_empty_message),
                icon = SourceIcons.Sensor,
            )
        } else {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(ToolboxTheme.shapes.tile)
                    .background(ToolboxTheme.colors.card)
                    .padding(vertical = 8.dp),
            ) {
                rows.forEach { row -> VendorSensorItem(row, live, onClick = { onSensor(row.key) }) }
            }
        }
    }
}

@Composable
private fun VendorSensorItem(row: VendorSensorRow, live: () -> Map<SourceKey, Float>, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sharedCard(Routes.dataSource(row.key), ToolboxTheme.shapes.row)
            .pressable(onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            row.name,
            Modifier.weight(1f),
            style = ToolboxTheme.typography.segment,
            color = ToolboxTheme.colors.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        VendorReading(row.key, live)
    }
}

@Composable
private fun VendorReading(key: SourceKey, live: () -> Map<SourceKey, Float>) {
    val current by rememberUpdatedState(live)
    val text by remember(key) { derivedStateOf { current()[key]?.let(DetailFormat::smart) } }
    NumericText(text ?: stringResource(R.string.value_missing), style = ToolboxTheme.typography.readingRow, color = ToolboxTheme.colors.ink)
}

// ── 预览 ──

private val previewRows = listOf("amd_lite", "ambientlight.raw", "back_lux", "pocket_detect", "tof", "a_very_long_vendor_sensor_name_that_never_ends", "free_fall")
    .mapIndexed { i, name -> VendorSensorRow(SourceKey.Sensor(65_571 + i, name, "Vendor", false), name, readable = name != "free_fall") }

private val previewLive = previewRows.filter { it.readable }.mapIndexed { i, row -> row.key to listOf(0f, 512f, 286f, 1f, 1.24f, -0.4182f)[i] }.toMap()

@Preview(name = "数据源 · 厂商私有传感器", widthDp = 390, heightDp = 844)
@Composable
private fun VendorSensorsPreview() {
    ToolboxTheme(reducedMotion = true) {
        VendorSensorsScreen(previewRows, live = { previewLive }, onBack = {}, onSensor = {})
    }
}

@Preview(name = "数据源 · 厂商私有传感器（窄屏大字）", widthDp = 360, heightDp = 900, fontScale = 1.3f)
@Composable
private fun VendorSensorsLargeFontPreview() {
    ToolboxTheme(reducedMotion = true) {
        VendorSensorsScreen(previewRows, live = { previewLive }, onBack = {}, onSensor = {})
    }
}

@Preview(name = "数据源 · 厂商私有传感器（没有）", widthDp = 390, heightDp = 700)
@Composable
private fun VendorSensorsEmptyPreview() {
    ToolboxTheme(reducedMotion = true) {
        VendorSensorsScreen(emptyList(), live = { emptyMap() }, onBack = {}, onSensor = {})
    }
}
