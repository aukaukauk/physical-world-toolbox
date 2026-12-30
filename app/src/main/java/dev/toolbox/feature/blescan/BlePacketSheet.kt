package dev.toolbox.feature.blescan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.signed
import dev.toolbox.core.source.bluetooth.BlePacket
import dev.toolbox.ui.color
import dev.toolbox.ui.components.MenuRow
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.SettingGroup
import dev.toolbox.ui.components.SheetButton
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxTheme
import java.util.Locale
import kotlinx.coroutines.delay

/** 一包在「收包记录」里怎么写。[gapMillis] 是和上一包隔了多久；[hex] 只在内容和上一包不一样时写。 */
internal data class PacketLine(val key: Long, val gapMillis: Long?, val rssiDbm: Int, val hex: String?)

/** 新的在上，最多 [limit] 行，别的包不看。[packets] 旧的在前。纯函数，单元测试覆盖。 */
internal fun packetLines(packets: List<BlePacket>, limit: Int): List<PacketLine> = packets.indices.reversed().take(limit).map { i ->
    val packet = packets[i]
    val before = packets.getOrNull(i - 1)
    PacketLine(
        key = packet.timeNanos,
        gapMillis = before?.let { (packet.timeNanos - it.timeNanos) / 1_000_000 },
        rssiDbm = packet.rssiDbm,
        hex = if (before?.data == packet.data) null else packet.data.hex(),
    )
}

/** 导出的表格：第一包算 0 秒。 */
internal fun packetCsv(packets: List<BlePacket>, header: String): String = buildString {
    append(header).append('\n')
    val start = packets.firstOrNull()?.timeNanos ?: 0
    for (p in packets) {
        append(String.format(Locale.ROOT, "%.3f,%d,%s\n", (p.timeNanos - start) / 1e9, p.rssiDbm, p.data.hex()))
    }
}

private enum class DeviceSheetPage { MENU, PACKETS }

/**
 * 设备详情的「更多」：蓝牙寻物、复制数据、收包记录、照着它模拟，能连接的设备还有扫描开关（主按钮让给了「连接」）。
 *
 * @param packets 取这台设备现在收到过的包。
 */
@Composable
internal fun DeviceSheet(
    visible: Boolean,
    detail: BleDetail?,
    running: Boolean,
    exportFailed: Boolean,
    packets: (String) -> List<BlePacket>,
    actions: BleScanActions,
    onDismiss: () -> Unit,
    initialPackets: Boolean = false,
) {
    var page by remember { mutableStateOf(if (initialPackets) DeviceSheetPage.PACKETS else DeviceSheetPage.MENU) }
    LaunchedEffect(visible) { if (visible && !initialPackets) page = DeviceSheetPage.MENU }
    ToolSheet(
        visible = visible,
        onDismiss = onDismiss,
        accentColor = Category.WIRELESS.color.container,
        title = stringResource(if (page == DeviceSheetPage.MENU) R.string.blescan_more else R.string.blescan_packets),
        closeContentDescription = stringResource(R.string.blelink_close),
    ) {
        if (detail == null) return@ToolSheet
        val device = detail.device
        val segments = remember(device.advertising) { detail.segments }
        PanelSwap(target = page, key = { it }, label = "ble-device-sheet") { shown ->
            when (shown) {
                DeviceSheetPage.MENU -> SettingGroup {
                    fun item(action: () -> Unit): () -> Unit = {
                        action()
                        onDismiss()
                    }
                    MenuRow(stringResource(R.string.blefinder_entry_button), onClick = item { actions.onOpenFinder(device.address) })
                    MenuRow(stringResource(R.string.blescan_packets)) { page = DeviceSheetPage.PACKETS }
                    MenuRow(stringResource(R.string.blescan_copy), enabled = segments.isNotEmpty(), onClick = item { actions.onCopy(segmentsText(segments)) })
                    MenuRow(stringResource(R.string.blescan_simulate), enabled = device.advertising != null, onClick = item { actions.onSimulate(device) })
                    if (device.connectable) {
                        MenuRow(stringResource(if (running) R.string.blescan_stop else R.string.blescan_resume), onClick = item(actions.onToggleRunning))
                    }
                }
                DeviceSheetPage.PACKETS -> PacketPage(device.address, packets, exportFailed) { actions.onExportPackets(device) }
            }
        }
    }
}

@Composable
private fun PacketPage(address: String, packets: (String) -> List<BlePacket>, exportFailed: Boolean, onExport: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    var list by remember(address) { mutableStateOf(packets(address)) }
    LaunchedEffect(address) {
        while (true) {
            delay(PACKET_REFRESH_MILLIS)
            list = packets(address)
        }
    }
    val lines = remember(list) { packetLines(list, PACKETS_SHOWN) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SheetButton(
            text = stringResource(if (exportFailed) R.string.blelink_export_failed else R.string.blelink_export),
            onClick = onExport,
            accentColor = Category.WIRELESS.color.container,
            primary = true,
            modifier = Modifier.fillMaxWidth(),
            enabled = list.isNotEmpty(),
        )
        Column(Modifier.whiteTile().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            lines.forEach { line ->
                key(line.key) {
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                line.gapMillis?.let { stringResource(R.string.blescan_packet_gap, it) } ?: stringResource(R.string.blescan_packet_first),
                                Modifier.weight(1f).alignByBaseline(),
                                style = typography.numericLabel,
                                color = colors.ink,
                            )
                            Text(signed(line.rssiDbm), Modifier.alignByBaseline(), style = typography.numericLabel, color = colors.ink)
                        }
                        if (line.hex != null) Text(line.hex, style = typography.numericCaption, color = colors.inkSecondary)
                    }
                }
            }
        }
    }
}

private const val PACKET_REFRESH_MILLIS = 1_000L

/** 卡片里最多列这么多行，导出的是全部。 */
private const val PACKETS_SHOWN = 60
