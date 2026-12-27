package dev.toolbox.feature.blescan

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SignalList
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay

/** 广播里的每一段一行：是什么、读得出的内容、数据的字节。什么也没发的设备只有一句话。 */
@Composable
internal fun SegmentCard(items: List<SegmentItem>) {
    SignalList {
        if (items.isEmpty()) {
            Text(
                stringResource(R.string.blescan_seg_none),
                style = ToolboxTheme.typography.cardTitle,
                color = ToolboxTheme.colors.ink,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }
        items.forEach { SegmentRow(it) }
    }
}

@Composable
private fun SegmentRow(item: SegmentItem) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(8.dp, 34.dp).clip(ToolboxTheme.shapes.pill).background(colors.track))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(stringResource(segmentRes(item.kind)), style = typography.cardTitle, color = colors.ink)
            if (item.note != null) Text(item.note, style = typography.label, color = colors.inkSecondary)
            // 会换行的 Text：NumericText 只有一行，长的后半段会看不到
            if (item.hex != null) Text(item.hex, style = typography.numericCaption, color = colors.inkSecondary)
        }
        if (item.type != null) NumericText(item.type, style = typography.numericLabel, color = colors.inkSecondary, autoShrink = false)
    }
}

/** 「复制数据」：把每一段的字节放进剪贴板，两秒内写「已复制」。什么也没发的设备不能点。 */
@Composable
internal fun CopySegmentsButton(items: List<SegmentItem>, onCopy: (String) -> Unit) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_MILLIS)
            copied = false
        }
    }
    SecondaryActionButton(
        text = stringResource(if (copied) R.string.blescan_copied else R.string.blescan_copy),
        onClick = {
            onCopy(segmentsText(items))
            copied = true
        },
        enabled = items.isNotEmpty(),
    )
}

/** 「已复制」留多久。 */
private const val COPIED_MILLIS = 2_000L

@StringRes
internal fun segmentRes(kind: SegmentKind): Int = when (kind) {
    SegmentKind.FLAGS -> R.string.blescan_seg_flags
    SegmentKind.SERVICES -> R.string.blescan_seg_services
    SegmentKind.NAME -> R.string.blescan_seg_name
    SegmentKind.TX_POWER -> R.string.blescan_seg_tx_power
    SegmentKind.DEVICE_CLASS -> R.string.blescan_seg_device_class
    SegmentKind.DEVICE_ID -> R.string.blescan_seg_device_id
    SegmentKind.CONNECTION_INTERVAL -> R.string.blescan_seg_connection_interval
    SegmentKind.WANTED_SERVICES -> R.string.blescan_seg_wanted_services
    SegmentKind.SERVICE_DATA -> R.string.blescan_seg_service_data
    SegmentKind.TARGET_ADDRESS -> R.string.blescan_seg_target_address
    SegmentKind.APPEARANCE -> R.string.blescan_seg_appearance
    SegmentKind.ADVERTISING_INTERVAL -> R.string.blescan_seg_advertising_interval
    SegmentKind.DEVICE_ADDRESS -> R.string.blescan_seg_device_address
    SegmentKind.ROLE -> R.string.blescan_seg_role
    SegmentKind.URI -> R.string.blescan_seg_uri
    SegmentKind.FEATURES -> R.string.blescan_seg_features
    SegmentKind.MESH -> R.string.blescan_seg_mesh
    SegmentKind.BROADCAST_INFO -> R.string.blescan_seg_broadcast_info
    SegmentKind.SET_ID -> R.string.blescan_seg_set_id
    SegmentKind.BROADCAST_NAME -> R.string.blescan_seg_broadcast_name
    SegmentKind.ENCRYPTED -> R.string.blescan_seg_encrypted
    SegmentKind.MANUFACTURER -> R.string.blescan_seg_manufacturer
    SegmentKind.BROKEN -> R.string.blescan_seg_broken
    SegmentKind.UNKNOWN -> R.string.blescan_seg_unknown
}
