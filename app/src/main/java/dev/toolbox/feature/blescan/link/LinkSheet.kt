package dev.toolbox.feature.blescan.link

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.gatt.GattBond
import dev.toolbox.core.gatt.GattPhy
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.feature.blescan.FactRow
import dev.toolbox.feature.blescan.MenuRow
import dev.toolbox.feature.blescan.RowsTile
import dev.toolbox.feature.blescan.SheetField
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.OptionLine
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.SheetButton
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 底部卡片的三种内容。 */
enum class LinkSheetPage { MORE, WRITE, LOG }

@Composable
internal fun LinkSheet(
    page: LinkSheetPage?,
    state: State<LinkUiState>,
    log: State<List<LogEntry>>,
    exportFailed: Boolean,
    actions: LinkActions,
    onPage: (LinkSheetPage?) -> Unit,
) {
    val shown = rememberLastNonNull(page) ?: LinkSheetPage.MORE
    ToolSheet(
        visible = page != null,
        onDismiss = { onPage(null) },
        accentColor = Category.WIRELESS.color.container,
        title = stringResource(
            when (shown) {
                LinkSheetPage.MORE -> R.string.blelink_more
                LinkSheetPage.WRITE -> R.string.blelink_write
                LinkSheetPage.LOG -> R.string.blelink_log
            },
        ),
        closeContentDescription = stringResource(R.string.blelink_close),
    ) {
        PanelSwap(target = shown, key = { it }, label = "blelink-sheet") { current ->
            when (current) {
                LinkSheetPage.MORE -> MorePage(state, actions, onPage)
                LinkSheetPage.WRITE -> WritePage(state.value) { key, bytes ->
                    actions.onWrite(key, bytes)
                    onPage(null)
                }
                LinkSheetPage.LOG -> LogPage(log, exportFailed, actions.onExportLog)
            }
        }
    }
}

// ── 更多 ──

@Composable
private fun MorePage(source: State<LinkUiState>, actions: LinkActions, onPage: (LinkSheetPage?) -> Unit) {
    // 这一页不写特征的值，值变了不用跟着重组
    val state by rememberStructure(source) { source.value.copy(chars = emptyMap()) }
    val info = state.selected?.let(state::info)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (state.connected) {
            RowsTile {
                val missing = stringResource(R.string.value_missing)
                FactRow(stringResource(R.string.blelink_signal), state.rssiDbm?.let { stringResource(R.string.blelink_dbm, signedText(it)) } ?: missing)
                FactRow(stringResource(R.string.blelink_mtu), state.mtu?.let { stringResource(R.string.blelink_bytes, it) } ?: missing)
                FactRow(
                    stringResource(R.string.blelink_bond),
                    stringResource(
                        when (state.bond) {
                            GattBond.NONE -> R.string.blelink_bond_none
                            GattBond.PAIRING -> R.string.blelink_bond_pairing
                            GattBond.PAIRED -> R.string.blelink_bond_paired
                        },
                    ),
                )
                // 能选时和上面几行在同一张卡片里：弹层是深色底，单独放出来标题看不清
                if (state.phyOptions.size < 2) {
                    FactRow(stringResource(R.string.blelink_phy), state.phy?.let { phyText(it) } ?: missing)
                } else {
                    OptionLine(
                        label = stringResource(R.string.blelink_phy),
                        labels = state.phyOptions.map { phyText(it) },
                        selectedIndex = state.phyOptions.indexOf(state.phy),
                        onSelect = { actions.onPhy(state.phyOptions[it]) },
                        modifier = Modifier.padding(start = 20.dp, end = 10.dp, bottom = 10.dp),
                    )
                }
            }
        }
        RowsTile {
            // 主按钮已经是写入时这里不重复
            if (state.connected && info != null && info.canAnyWrite && primaryOp(info) != OpKind.WRITE) {
                MenuRow(stringResource(R.string.blelink_write)) { onPage(LinkSheetPage.WRITE) }
            }
            if (state.connected && state.bond != GattBond.PAIRED) {
                MenuRow(stringResource(R.string.blelink_bond), enabled = state.bond == GattBond.NONE) {
                    actions.onPair()
                    onPage(null)
                }
            }
            MenuRow(stringResource(R.string.blelink_log)) { onPage(LinkSheetPage.LOG) }
            if (state.connected) {
                MenuRow(stringResource(R.string.blelink_disconnect)) {
                    actions.onDisconnect()
                    onPage(null)
                }
            }
        }
    }
}

@Composable
private fun phyText(phy: GattPhy): String = stringResource(
    when (phy) {
        GattPhy.LE_1M -> R.string.blelink_phy_1m
        GattPhy.LE_2M -> R.string.blelink_phy_2m
        GattPhy.CODED -> R.string.blelink_phy_coded
    },
)

private fun signedText(value: Int): String = displayNumber(value.toString())

// ── 写入 ──

/** 选格式、填内容，下面一行是真正发出的字节或者哪里不对；点「写入」才发。 */
@Composable
private fun WritePage(state: LinkUiState, onWrite: (CharKey, BleBytes) -> Unit) {
    val target = state.selected ?: return
    val info = state.info(target) ?: return
    val current = state.charState(target).value
    val input = remember(target) { ValueInput(BleBytes(ByteArray(0))) }
    val check = checkWrite(input.field.text.toString(), input.format, current?.size, writeLimit(info, state.mtu ?: DEFAULT_MTU))
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ControlCard { ValueEditor(input, check, current?.size) }
        SheetButton(
            text = stringResource(R.string.blelink_write),
            onClick = { (check as? WriteCheck.Ok)?.let { onWrite(target, it.bytes) } },
            accentColor = Category.WIRELESS.color.container,
            primary = true,
            modifier = Modifier.fillMaxWidth(),
            enabled = state.connected && check is WriteCheck.Ok,
        )
    }
}

private const val DEFAULT_MTU = 23

/** 正在填的一个值：格式和输入框里的字。 */
internal class ValueInput(initial: BleBytes) {
    var format by mutableStateOf(WriteFormat.HEX)
        private set
    val field = TextFieldState(initial.hex())

    /** 换格式时把已经填对的内容换个写法；换不了（不是文字的字节）就清空。 */
    fun switchTo(next: WriteFormat, currentSize: Int?) {
        if (next == format) return
        val bytes = (checkWrite(field.text.toString(), format, currentSize, MAX_ATTRIBUTE_BYTES) as? WriteCheck.Ok)?.bytes
        format = next
        field.setTextAndPlaceCursorAtEnd(bytes?.let { formatBytes(it, next) }.orEmpty())
    }
}

/** 格式三选一、输入框和一行说明，说明的位置一直留着。模拟里编辑特征的值也用它。 */
@Composable
internal fun ValueEditor(input: ValueInput, check: WriteCheck, currentSize: Int?) {
    val format = input.format
    OptionGroup(
        labels = listOf(
            stringResource(R.string.blelink_format_hex),
            stringResource(R.string.blelink_format_text),
            stringResource(R.string.blelink_format_number),
        ),
        selectedIndex = format.ordinal,
        onSelect = { input.switchTo(WriteFormat.entries[it], currentSize) },
        modifier = Modifier.fillMaxWidth(),
    )
    SheetField(
        field = input.field,
        name = stringResource(R.string.blelink_value),
        hint = stringResource(
            when (format) {
                WriteFormat.HEX -> R.string.blelink_hint_hex
                WriteFormat.TEXT -> R.string.blelink_hint_text
                WriteFormat.NUMBER -> R.string.blelink_hint_number
            },
        ),
        keyboardType = when (format) {
            WriteFormat.HEX -> KeyboardType.Ascii
            WriteFormat.TEXT -> KeyboardType.Text
            WriteFormat.NUMBER -> KeyboardType.Number
        },
    )
    val line = when (check) {
        WriteCheck.Empty -> ""
        WriteCheck.BadInput -> stringResource(if (format == WriteFormat.NUMBER) R.string.blelink_write_bad_number else R.string.blelink_write_bad_hex)
        WriteCheck.OddDigits -> stringResource(R.string.blelink_write_odd)
        is WriteCheck.TooLong -> stringResource(R.string.blelink_write_long, check.limit)
        // 填的就是十六进制时不重复一遍
        is WriteCheck.Ok -> if (format == WriteFormat.HEX) "" else stringResource(R.string.blelink_write_preview, check.bytes.hex())
    }
    Text(
        line,
        style = ToolboxTheme.typography.label,
        color = ToolboxTheme.colors.inkSecondary,
        maxLines = 2,
        modifier = Modifier.padding(horizontal = 2.dp),
    )
}

// ── 日志 ──

/** 日志里每一种写什么。 */
internal class LogWords(val kinds: Map<LogKind, String>, val failures: Map<String, String>, val drops: Map<String, String>)

@Composable
internal fun rememberLogText(): LogWords {
    val resources = LocalResources.current
    return remember(resources) {
        LogWords(
            kinds = LogKind.entries.associateWith { resources.getString(logRes(it)) },
            failures = OpFailure.entries.associate { it.name to errorText(OpError(it), resources) },
            drops = DropKind.entries.associate { it.name to dropText(LinkDrop(it), resources) },
        )
    }
}

@StringRes
private fun logRes(kind: LogKind): Int = when (kind) {
    LogKind.CONNECTING -> R.string.blelink_log_connecting
    LogKind.CONNECTED -> R.string.blelink_log_connected
    LogKind.READ -> R.string.blelink_log_read
    LogKind.WRITTEN -> R.string.blelink_log_written
    LogKind.NOTIFIED -> R.string.blelink_log_notified
    LogKind.SUBSCRIBED -> R.string.blelink_log_subscribed
    LogKind.UNSUBSCRIBED -> R.string.blelink_log_unsubscribed
    LogKind.FAILED -> R.string.blelink_log_failed
    LogKind.MTU -> R.string.blelink_log_mtu
    LogKind.PHY -> R.string.blelink_log_phy
    LogKind.PAIRED -> R.string.blelink_log_paired
    LogKind.DROPPED -> R.string.blelink_log_dropped
}

/** 一条日志的左半边（发生了什么、哪个特征）和右半边（值）。纯函数。 */
internal fun logParts(entry: LogEntry, words: LogWords): Pair<String, String> {
    val word = words.kinds.getValue(entry.kind)
    if (entry.kind == LogKind.FAILED || entry.kind == LogKind.DROPPED) {
        val reasons = if (entry.kind == LogKind.FAILED) words.failures else words.drops
        // 原因和这一条的名字一样时（「失败」「已断开」）不重复
        val reason = reasons[entry.detail]?.takeIf { it != word }
        val code = entry.code?.let { "0x%02X".format(Locale.ROOT, it) }
        return listOfNotNull(entry.who, word).joinToString(" · ") to listOfNotNull(reason, code).joinToString("  ")
    }
    return if ("%1\$s" in word) {
        word.replace("%1\$s", entry.detail.orEmpty()) to ""
    } else {
        listOfNotNull(entry.who, word).joinToString(" · ") to entry.detail.orEmpty()
    }
}

private val logTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)

internal fun logClock(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String = logTime.format(Instant.ofEpochMilli(millis).atZone(zone))

/** 导出的文本：一条一行，时间在前。 */
internal fun logText(log: List<LogEntry>, words: LogWords, zone: ZoneId = ZoneId.systemDefault()): String =
    log.joinToString("\n", postfix = "\n") { entry ->
        val (what, detail) = logParts(entry, words)
        listOf(logClock(entry.atMillis, zone), what, detail).filter { it.isNotEmpty() }.joinToString("  ")
    }

/** 最近的 [LOG_SHOWN] 条，新的在上；导出的是全部。 */
@Composable
private fun LogPage(source: State<List<LogEntry>>, exportFailed: Boolean, onExport: () -> Unit) {
    val log = source.value
    val words = rememberLogText()
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SheetButton(
            text = stringResource(if (exportFailed) R.string.blelink_export_failed else R.string.blelink_export),
            onClick = onExport,
            accentColor = Category.WIRELESS.color.container,
            primary = true,
            modifier = Modifier.fillMaxWidth(),
            enabled = log.isNotEmpty(),
        )
        Column(Modifier.whiteTile().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            log.takeLast(LOG_SHOWN).asReversed().forEach { entry -> key(entry.id) { LogRow(entry, words) } }
        }
    }
}

/** 日志的一条。单独成一个函数：来了新的一条，已经写着的几十条不用再写一遍。 */
@Composable
private fun LogRow(entry: LogEntry, words: LogWords) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val (what, detail) = logParts(entry, words)
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(what, Modifier.weight(1f).alignByBaseline(), style = typography.bodyStrong, color = colors.ink)
            Text(logClock(entry.atMillis), Modifier.alignByBaseline(), style = typography.numericCaption, color = colors.inkSecondary)
        }
        if (detail.isNotEmpty()) Text(detail, style = typography.numericCaption, color = colors.inkSecondary)
    }
}

private const val LOG_SHOWN = 60
