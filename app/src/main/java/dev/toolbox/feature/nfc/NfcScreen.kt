package dev.toolbox.feature.nfc

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nfc.MifareClassicInfo
import dev.toolbox.core.nfc.NdefInfo
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.NfcReader
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.apdu.swHex
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.transit.MAX_TRANSACTIONS
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitCode
import dev.toolbox.core.nfc.transit.TransitCurrency
import dev.toolbox.core.nfc.transit.TransitFact
import dev.toolbox.core.nfc.transit.TransitFactKey
import dev.toolbox.core.nfc.transit.TransitFactValue
import dev.toolbox.core.nfc.transit.TransitField
import dev.toolbox.core.nfc.transit.TransitGap
import dev.toolbox.core.nfc.transit.TransitNotice
import dev.toolbox.core.nfc.transit.TransitPart
import dev.toolbox.core.nfc.transit.TransitScheme
import dev.toolbox.core.nfc.transit.TransitTransaction
import dev.toolbox.core.nfc.transit.TransitYearlessTime
import dev.toolbox.core.nfc.uriRecord
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.pingPong
import dev.toolbox.ui.theme.rememberLoopProgress
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * NFC 入口。签名固定，导航图直接调用。
 *
 * 读卡模式（reader mode）只在这一页处于前台、转场走完、NFC 已开时打开；离开页面、退到后台、
 * 用户暂停时关掉。可用性在进入页面、回到前台、系统 NFC 开关变化时重查。
 */
@Composable
fun NfcRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val reader = remember(activity) { activity?.let(::NfcReader) }
    // 第一帧就是真实状态，没有 NFC 的机器不会先闪一下「等待标签」。
    val vm = appViewModel { NfcViewModel(reader?.availability() ?: NfcAvailability.UNSUPPORTED) }
    val state by vm.state.collectAsStateWithLifecycle()

    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()

    LaunchedEffect(reader, resumed) {
        vm.setAvailability(reader?.availability() ?: NfcAvailability.UNSUPPORTED)
    }
    // 快捷设置里开关 NFC 不一定让页面暂停，所以也听系统广播。
    DisposableEffect(reader, context) {
        if (reader == null) return@DisposableEffect onDispose { }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = vm.setAvailability(reader.availability())
        }
        // 这个广播由 NFC 服务的进程发出，不是系统进程：不导出的接收器收不到。它是受保护的系统广播，别的应用发不了。
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }

    val readerOn = resumed && settled && !leaving && state.availability == NfcAvailability.READY && state.readerWanted
    // 交通卡页签只和交通卡对话（CPU 卡、FeliCa），用不到 NDEF，不让系统先做 NDEF 探测；换页签时按新的设置重开读卡模式。
    val skipNdefCheck = state.skipsNdefCheck
    DisposableEffect(reader, readerOn, skipNdefCheck) {
        if (reader != null && readerOn) reader.start(skipNdefCheck = skipNdefCheck) { tag -> vm.onTag(AndroidTagHandle(tag)) }
        onDispose { reader?.stop() }
    }

    NfcScreen(
        state = state,
        onBack = nav::back,
        onOpenSettings = {
            val intent = reader?.settingsIntent() ?: Intent(Settings.ACTION_WIRELESS_SETTINGS)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                context.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        },
        onSelectMode = vm::selectMode,
        onToggleListening = vm::toggleListening,
        onSelectWriteKind = vm::selectWriteKind,
        onWriteInput = vm::setWriteInput,
        onArmWrite = vm::armWrite,
        onCancelWrite = vm::cancelWrite,
    )
}

/** NFC 页面（无状态）：分类色读数区（状态、贴卡圆环、页签）+ 各页签的白卡片 + 底部主按钮。 */
@Composable
fun NfcScreen(
    state: NfcUiState,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onSelectMode: (NfcMode) -> Unit,
    onToggleListening: () -> Unit,
    onSelectWriteKind: (WriteKind) -> Unit,
    onWriteInput: (String) -> Unit,
    onArmWrite: () -> Unit,
    onCancelWrite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val ready = state.availability == NfcAvailability.READY
    // 一张卡处理完时的触感（规则见 NfcUiState.outcomeHaptic）
    TransitionHaptic(state.busy, origin = "nfc") { from, to -> if (from != null && to == null) state.outcomeHaptic(from) else null }
    ToolScaffold(
        title = stringResource(R.string.tool_nfc),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.nfc_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = when (state.availability) {
            NfcAvailability.UNSUPPORTED -> null
            NfcAvailability.DISABLED -> {
                { ToolActionRow(primary = { PrimaryActionButton(stringResource(R.string.nfc_open_settings), onOpenSettings, Modifier.fillMaxWidth()) }) }
            }
            NfcAvailability.READY -> {
                { NfcActionRow(state, onToggleListening, onArmWrite, onCancelWrite) }
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.nfc_info_title),
                closeContentDescription = stringResource(R.string.nfc_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.nfc_transit_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.nfc_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.nfc_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.nfc_info_failure)),
                ),
            )
        },
    ) {
        if (!ready) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val unsupported = state.availability == NfcAvailability.UNSUPPORTED
                StatusChip(stringResource(if (unsupported) R.string.nfc_status_unsupported else R.string.nfc_status_disabled))
                Text(
                    stringResource(if (unsupported) R.string.nfc_unsupported_text else R.string.nfc_disabled_text),
                    style = typography.bodyStrong,
                    color = colors.ink,
                )
            }
            NoteBar(text = stringResource(R.string.nfc_reference), label = stringResource(R.string.ui_note_reference))
            return@ToolScaffold
        }

        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusChip(statusText(state))
            TagRing(
                waiting = state.busy == null && state.readerWantedAndActive(),
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Text(
                hintText(state),
                style = typography.secondaryButton.headingLineBreak(),
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            SegmentedToggle(
                labels = stringArrayResource(R.array.nfc_modes).toList(),
                selectedIndex = state.mode.ordinal,
                onSelect = { onSelectMode(NfcMode.entries[it]) },
            )
        }
        // 切页签：旧的白卡片淡出、新的淡入，高度跟着过渡
        val swap = ToolboxTheme.motion
        AnimatedContent(targetState = state.mode, transitionSpec = { swap.contentSwap() }, label = "nfc-mode") { mode ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (mode) {
                    NfcMode.READ -> ReadSection(state.read)
                    NfcMode.WRITE -> WriteSection(state, onSelectWriteKind, onWriteInput)
                    NfcMode.TRANSIT -> TransitSection(state.transit)
                }
            }
        }
        NoteBar(text = stringResource(R.string.nfc_reference), label = stringResource(R.string.ui_note_reference))
    }
}

/** 读卡模式这一刻是否在等标签（写入页签要先点「写入标签」）。 */
private fun NfcUiState.readerWantedAndActive(): Boolean = when (mode) {
    NfcMode.WRITE -> writeArmed
    else -> listening
}

@Composable
private fun NfcActionRow(state: NfcUiState, onToggleListening: () -> Unit, onArmWrite: () -> Unit, onCancelWrite: () -> Unit) {
    val category = Category.WIRELESS.color
    ToolActionRow(
        primary = {
            if (state.mode == NfcMode.WRITE) {
                PrimaryActionButton(
                    text = stringResource(if (state.writeArmed) R.string.nfc_write_cancel else R.string.nfc_write_start),
                    onClick = if (state.writeArmed) onCancelWrite else onArmWrite,
                    modifier = Modifier.fillMaxWidth(),
                    active = state.writeArmed,
                    activeContainerColor = category.container,
                    activeContentColor = ToolboxTheme.colors.ink,
                    enabled = state.busy == null && (state.writeArmed || state.draft is WriteDraft.Ready),
                )
            } else {
                PrimaryActionButton(
                    text = stringResource(if (state.listening) R.string.nfc_stop else R.string.nfc_start),
                    onClick = onToggleListening,
                    modifier = Modifier.fillMaxWidth(),
                    active = state.listening,
                    activeContainerColor = category.container,
                    activeContentColor = ToolboxTheme.colors.ink,
                )
            }
        },
    )
}

@Composable
private fun statusText(state: NfcUiState): String = stringResource(
    when {
        state.busy == NfcMode.WRITE -> R.string.nfc_status_writing
        state.busy != null -> R.string.nfc_status_reading
        state.mode == NfcMode.WRITE -> if (state.writeArmed) R.string.nfc_status_write_armed else R.string.nfc_status_write_idle
        state.listening -> R.string.nfc_status_waiting
        else -> R.string.nfc_status_paused
    },
)

@Composable
private fun hintText(state: NfcUiState): String {
    if (state.busy != null) return stringResource(R.string.nfc_hint_hold)
    return when (state.mode) {
        NfcMode.WRITE -> when {
            state.writeArmed -> stringResource(R.string.nfc_hint_place_write)
            state.unarmedTap -> stringResource(R.string.nfc_hint_unarmed_tap)
            else -> stringResource(R.string.nfc_hint_write_idle)
        }
        NfcMode.READ -> {
            val read = state.read
            when {
                !state.listening -> stringResource(R.string.nfc_hint_paused)
                read is ReadOutcome.Read -> stringResource(R.string.nfc_hint_read_done, read.facts.typeLabel)
                else -> stringResource(R.string.nfc_hint_place)
            }
        }
        NfcMode.TRANSIT ->
            stringResource(if (state.listening) R.string.nfc_hint_place_card else R.string.nfc_hint_paused)
    }
}

/** 贴卡圆环：等标签时轻轻起伏（「减少动态效果」时静止），只画图形，读屏忽略。 */
@Composable
internal fun TagRing(waiting: Boolean, modifier: Modifier = Modifier) {
    val ink = ToolboxTheme.colors.ink
    val progress = if (waiting) rememberLoopProgress(periodMillis = 1600) else null
    Canvas(
        modifier
            .size(120.dp)
            .graphicsLayer {
                val p = progress?.value
                val s = if (p == null) 1f else 1.02f + 0.1f * pingPong(p)
                scaleX = s
                scaleY = s
            },
    ) {
        val stroke = 6.dp.toPx()
        drawCircle(ink, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
        drawCircle(ink, radius = 26.dp.toPx(), center = Offset(size.width / 2, size.height / 2))
    }
}

// ── 读取 ──

/** 读取结果的种类：同一种之间（换了一张卡）直接换内容，换了种类（读到卡、没读成）才淡入淡出。 */
private enum class ReadKind { NONE, FAILED, READ }

@Composable
private fun ReadSection(read: ReadOutcome?) {
    val kind = when (read) {
        null -> ReadKind.NONE
        ReadOutcome.Failed -> ReadKind.FAILED
        is ReadOutcome.Read -> ReadKind.READ
    }
    // 读到的结果退出的过渡期间 read 已经换了，退出的那一份画最后一次读到的
    val lastRead = rememberLastNonNull(read as? ReadOutcome.Read)
    val swap = ToolboxTheme.motion
    AnimatedContent(targetState = kind, transitionSpec = { swap.contentSwap() }, label = "nfc-read") { shown ->
        SwapPane(ToolboxDimens.SectionGapCompact) {
            ReadContent(if (shown == ReadKind.READ) lastRead else if (shown == ReadKind.FAILED) ReadOutcome.Failed else null)
        }
    }
}

@Composable
private fun ReadContent(read: ReadOutcome?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val missing = stringResource(R.string.value_missing)
    when (read) {
        null -> ControlCard(title = stringResource(R.string.nfc_read_title)) {
            Text(stringResource(R.string.nfc_read_empty), style = typography.note, color = colors.inkSecondary)
        }
        ReadOutcome.Failed -> ControlCard(title = stringResource(R.string.nfc_read_title)) {
            Text(stringResource(R.string.nfc_read_failed), style = typography.note, color = colors.ink)
        }
        is ReadOutcome.Read -> {
            val f = read.facts
            val rows = buildList {
                add(stringResource(R.string.nfc_key_type) to f.typeLabel)
                add(stringResource(R.string.nfc_key_uid) to f.uid.ifEmpty { missing })
                add(stringResource(R.string.nfc_key_techs) to f.techs.joinToString("\u00A0· ").ifEmpty { missing })
                f.atqaSak?.let { add(stringResource(R.string.nfc_key_atqa_sak) to it) }
                f.classic?.let { add(stringResource(R.string.nfc_key_storage) to classicText(it)) }
                f.versionHex?.let { add(stringResource(R.string.nfc_key_version) to it) }
                f.maxTransceive?.let { add(stringResource(R.string.nfc_key_max_transceive) to stringResource(R.string.nfc_bytes, it)) }
                add(stringResource(R.string.nfc_key_ndef) to (f.ndefType ?: stringResource(R.string.nfc_ndef_none)))
                if (f.ndefType != null) {
                    add(stringResource(R.string.nfc_key_capacity) to (f.capacity?.let { stringResource(R.string.nfc_bytes, it) } ?: missing))
                    add(stringResource(R.string.nfc_key_used) to (f.usedBytes?.let { stringResource(R.string.nfc_bytes, it) } ?: missing))
                    f.writable?.let {
                        add(stringResource(R.string.nfc_key_writable) to stringResource(if (it) R.string.nfc_writable_yes else R.string.nfc_writable_no))
                    }
                    f.canLock?.let {
                        add(stringResource(R.string.nfc_key_lockable) to stringResource(if (it) R.string.nfc_yes else R.string.nfc_no))
                    }
                }
            }
            FieldCard(stringResource(R.string.nfc_read_title), rows)
            // 芯片体检比摘要晚到：做完后在记录卡片下面展开（块间距放在展开的那一块里）
            Column {
                RecordsCard(f)
                val chip = rememberLastNonNull(read.chip)
                AnimatedVisibility(visible = read.chip != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                    chip?.let { ChipCards(it, Modifier.padding(top = ToolboxDimens.SectionGapCompact)) }
                }
            }
            if (f.hasIsoDep) NoteBar(text = stringResource(R.string.nfc_isodep_hint), label = stringResource(R.string.ui_note_usage))
        }
    }
}

@Composable
private fun classicText(info: MifareClassicInfo): String =
    stringResource(R.string.nfc_storage_value, info.sectorCount, info.blockCount, info.sizeBytes)

@Composable
private fun RecordsCard(f: TagFacts) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val records = f.records
    val count = records?.size?.takeIf { it > 0 }
    val trailing: (@Composable () -> Unit)? = if (count == null) {
        null
    } else {
        { Text(stringResource(R.string.nfc_records_count, count), style = typography.label, color = colors.inkSecondary) }
    }
    ControlCard(title = stringResource(R.string.nfc_records_title), trailing = trailing) {
        when {
            f.ndefIncomplete -> Text(stringResource(R.string.nfc_records_incomplete), style = typography.note, color = colors.ink)
            records == null -> Text(stringResource(R.string.nfc_not_ndef_note), style = typography.note, color = colors.inkSecondary)
            records.isEmpty() -> Text(stringResource(R.string.nfc_records_empty), style = typography.note, color = colors.inkSecondary)
            else -> records.forEachIndexed { index, row ->
                if (index > 0) Separator()
                RecordItem(index + 1, row)
            }
        }
    }
}

@Composable
private fun RecordItem(number: Int, row: RecordRow) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val kind = stringResource(
        when (row.kind) {
            RecordKind.TEXT -> R.string.nfc_record_text
            RecordKind.URI -> R.string.nfc_record_uri
            RecordKind.SMART_POSTER -> R.string.nfc_record_poster
            RecordKind.MIME -> R.string.nfc_record_mime
            RecordKind.ANDROID_APP -> R.string.nfc_record_app
            RecordKind.EXTERNAL -> R.string.nfc_record_external
            RecordKind.UNKNOWN -> R.string.nfc_record_unknown
            RecordKind.EMPTY -> R.string.nfc_record_empty
        },
    )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val title = stringResource(R.string.nfc_record_number, number, kind)
        Text(
            if (row.detail != null) "$title · ${row.detail}" else title,
            style = typography.label,
            color = colors.inkSecondary,
        )
        if (row.body.isNotEmpty() || row.kind != RecordKind.EMPTY) {
            Text(
                row.body.ifEmpty { stringResource(R.string.value_missing) },
                style = if (row.hex) typography.numericCaption else typography.bodyStrong,
                color = colors.ink,
            )
        }
    }
}

/** 白卡片里的「项目名 … 值」列表（设计稿里上次读取的标签、交通卡的字段）。值长了换行，不截断。 */
@Composable
internal fun FieldCard(title: String, rows: List<Pair<String, String>>, top: (@Composable () -> Unit)? = null) {
    ControlCard(title = title) {
        top?.invoke()
        rows.forEachIndexed { index, (k, v) ->
            if (index > 0 || top != null) Separator()
            FieldRow(k, v)
        }
    }
}

@Composable
internal fun FieldRow(label: String, value: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = typography.sectionLabel, color = colors.inkSecondary)
        Text(
            value,
            style = typography.numericLabel.headingLineBreak(),
            color = colors.ink,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 行间的 2 dp 底色条（设计稿的分隔）。 */
@Composable
internal fun Separator() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(ToolboxTheme.colors.background),
    )
}

// ── 写入 ──

@Composable
private fun WriteSection(state: NfcUiState, onSelectWriteKind: (WriteKind) -> Unit, onWriteInput: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    Column {
        ControlCard(title = stringResource(R.string.nfc_write_title)) {
            OptionGroup(
                labels = stringArrayResource(R.array.nfc_write_kinds).toList(),
                selectedIndex = state.writeKind.ordinal,
                onSelect = { onSelectWriteKind(WriteKind.entries[it]) },
            )
            key(state.writeKind) {
                WriteField(
                    kind = state.writeKind,
                    initial = if (state.writeKind == WriteKind.TEXT) state.textInput else state.uriInput,
                    onText = onWriteInput,
                )
            }
            val draft = state.draft
            val line = when (draft) {
                WriteDraft.Empty -> stringResource(R.string.nfc_write_empty)
                WriteDraft.InvalidUri -> stringResource(R.string.nfc_write_invalid_uri)
                is WriteDraft.Ready -> {
                    val size = stringResource(R.string.nfc_write_size, draft.sizeBytes)
                    if (state.writeKind == WriteKind.URI) size + "\n" + stringResource(R.string.nfc_write_uri_target, draft.normalized) else size
                }
            }
            val capacity = state.lastCapacity
            val over = draft is WriteDraft.Ready && capacity != null && draft.sizeBytes > capacity
            // 「超出上次那张卡的容量」随输入展开、收起；和上一行的间距放在展开的那一块里，收起到最后不跳
            Column {
                Text(line, style = typography.note, color = if (draft is WriteDraft.InvalidUri) colors.alert else colors.inkSecondary)
                val shownCapacity = rememberLastNonNull(capacity.takeIf { over })
                AnimatedVisibility(visible = over, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                    Text(
                        stringResource(R.string.nfc_write_over_capacity, shownCapacity ?: 0),
                        style = typography.note,
                        color = colors.alert,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }
        }
        // 写入结果：写完一次后在写入卡片下面展开出来（块间距放在展开的那一块里）
        val shownWrite = rememberLastNonNull(state.write)
        AnimatedVisibility(visible = state.write != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            Box(Modifier.padding(top = ToolboxDimens.SectionGapCompact)) { shownWrite?.let { WriteResultCard(it) } }
        }
    }
    NoteBar(text = stringResource(R.string.nfc_write_overwrite), label = stringResource(R.string.ui_note_caution))
}

@Composable
private fun WriteResultCard(outcome: WriteOutcome) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val text = when (val r = outcome.result) {
        NdefWriteResult.Written -> stringResource(
            when (outcome.verified) {
                true -> R.string.nfc_write_ok
                false -> R.string.nfc_write_ok_mismatch
                null -> R.string.nfc_write_ok_unverified
            },
        )
        NdefWriteResult.ReadOnly -> stringResource(R.string.nfc_write_readonly)
        is NdefWriteResult.TooLarge -> stringResource(R.string.nfc_write_too_large, r.needed, r.capacity)
        NdefWriteResult.NotNdef -> stringResource(R.string.nfc_write_not_ndef)
        is NdefWriteResult.Failed -> stringResource(R.string.nfc_write_failed, r.reason)
    }
    ControlCard(title = stringResource(R.string.nfc_write_result_title)) {
        Text(text, style = typography.bodyStrong, color = colors.ink)
    }
}

/** 写入内容的输入框：文本可以多行，网址单行、网址键盘。 */
@Composable
private fun WriteField(kind: WriteKind, initial: String, onText: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(initial)
    val update by rememberUpdatedState(onText)
    val focus = LocalFocusManager.current
    val uri = kind == WriteKind.URI
    val description = stringResource(if (uri) R.string.nfc_write_uri_field else R.string.nfc_write_text_field)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(colors.track)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (field.text.isEmpty()) {
            Text(
                stringResource(if (uri) R.string.nfc_write_uri_hint else R.string.nfc_write_text_hint),
                style = typography.cardTitle,
                color = colors.inkSecondary,
            )
        }
        BasicTextField(
            state = field,
            textStyle = typography.cardTitle.copy(color = colors.ink),
            lineLimits = if (uri) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = if (uri) {
                KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done)
            } else {
                KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Default)
            },
            onKeyboardAction = if (uri) KeyboardActionHandler { focus.clearFocus() } else null,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        )
    }
}

// ── 交通卡 ──

@Composable
private fun TransitSection(transit: TransitOutcome?) {
    val colors = ToolboxTheme.colors
    val cards = transit?.listedCards()
    if (transit != null && cards != null) {
        // 几个应用时顶上加一句：有读成的是一条用法说明；一个都没读成的是读卡结果，和只认出一个、没读成时放法一样
        transit.listNote()?.let { note ->
            val text = stringResource(note.text, cards.size)
            if (note.failure) {
                TransitMessage(text, colors.ink)
            } else {
                NoteBar(text = text, label = stringResource(R.string.ui_note_usage))
            }
        }
        cards.forEach { TransitCardView(it) }
    } else {
        val known = stringResource(R.string.nfc_transit_known)
        val message = when (transit) {
            null -> stringResource(R.string.nfc_transit_waiting, known)
            TransitOutcome.NotTransit -> stringResource(R.string.nfc_transit_not_recognized, known)
            TransitOutcome.NoTech -> stringResource(R.string.nfc_transit_no_tech)
            TransitOutcome.ConnectFailed -> stringResource(R.string.nfc_transit_connect_failed)
            is TransitOutcome.Interrupted -> stringResource(R.string.nfc_transit_interrupted)
            is TransitOutcome.Failed -> if (transit.gap.cardRecognised()) {
                stringResource(
                    R.string.nfc_transit_failed_at,
                    schemeName(transit.scheme),
                    partName(transit.gap.part, transit.scheme),
                    causeText(transit.gap),
                )
            } else {
                stringResource(R.string.nfc_transit_failed_select, schemeName(transit.scheme), causeText(transit.gap))
            }
            is TransitOutcome.Cards, is TransitOutcome.Unread -> ""
        }
        TransitMessage(message, if (transit == null) colors.inkSecondary else colors.ink)
    }
    NoteBar(text = stringResource(R.string.nfc_transit_limit), label = stringResource(R.string.ui_note_limit))
}

/** 标题为「交通卡」、只有一句话的卡片：等着贴卡、没认出、没读成，还有几个应用都没读成时各卡上面那句。 */
@Composable
private fun TransitMessage(message: String, color: Color) {
    ControlCard(title = stringResource(R.string.nfc_transit_title)) {
        Text(message, style = ToolboxTheme.typography.note, color = color)
    }
}

@Composable
private fun schemeName(scheme: TransitScheme): String = stringResource(
    when (scheme) {
        TransitScheme.T_UNION -> R.string.nfc_scheme_tunion
        TransitScheme.CITY_UNION -> R.string.nfc_transit_scheme_city_union
        TransitScheme.SHENZHEN -> R.string.nfc_transit_scheme_shenzhen
        TransitScheme.WUHAN -> R.string.nfc_transit_scheme_wuhan
        TransitScheme.LINGNAN -> R.string.nfc_transit_scheme_lingnan
        TransitScheme.JAPAN_IC -> R.string.nfc_transit_scheme_japan_ic
        TransitScheme.OCTOPUS -> R.string.nfc_transit_scheme_octopus
        TransitScheme.TMONEY -> R.string.nfc_transit_scheme_tmoney
        TransitScheme.CASHBEE -> R.string.nfc_transit_scheme_cashbee
        TransitScheme.EZ_LINK -> R.string.nfc_transit_scheme_ez_link
        TransitScheme.NETS_FLASHPAY -> R.string.nfc_transit_scheme_nets_flashpay
        TransitScheme.CEPAS_OTHER -> R.string.nfc_transit_scheme_cepas_other
        TransitScheme.OPAL -> R.string.nfc_transit_scheme_opal
        TransitScheme.CLIPPER -> R.string.nfc_transit_scheme_clipper
    },
)

@Composable
private fun unitName(currency: TransitCurrency): String = stringResource(
    when (currency) {
        TransitCurrency.CNY -> R.string.nfc_transit_unit_cny
        TransitCurrency.JPY -> R.string.nfc_transit_unit_jpy
        TransitCurrency.HKD -> R.string.nfc_transit_unit_hkd
        TransitCurrency.KRW -> R.string.nfc_transit_unit_krw
        TransitCurrency.SGD -> R.string.nfc_transit_unit_sgd
        TransitCurrency.AUD -> R.string.nfc_transit_unit_aud
        TransitCurrency.USD -> R.string.nfc_transit_unit_usd
    },
)

/** 哪一部分没读成；卡信息那一部分怎么说见 [transitPartLabel]。 */
@Composable
private fun partName(part: TransitPart, scheme: TransitScheme, card: TransitCard? = null): String =
    stringResource(transitPartLabel(part, scheme, card))

@Composable
private fun factName(key: TransitFactKey): String = stringResource(
    when (key) {
        TransitFactKey.CITY_CODE -> R.string.nfc_transit_fact_city_code
        TransitFactKey.SERIAL_RAW -> R.string.nfc_transit_fact_serial_raw
        TransitFactKey.LAST_TAP -> R.string.nfc_transit_fact_last_tap
        TransitFactKey.LAST_MODE -> R.string.nfc_transit_fact_last_mode
        TransitFactKey.WEEKLY_TRIPS -> R.string.nfc_transit_fact_weekly_trips
        TransitFactKey.AUTO_TOP_UP -> R.string.nfc_transit_fact_auto_top_up
        TransitFactKey.BLOCKED -> R.string.nfc_transit_fact_blocked
    },
)

/** 特有的一行的值，写法见 [text]。 */
@Composable
private fun factText(fact: TransitFact): String = when (val text = fact.text()) {
    is TransitFactText.Raw -> text.text
    is TransitFactText.Res -> if (text.count != null) stringResource(text.id, text.count) else stringResource(text.id)
    is TransitFactText.ArrayItem -> text.pick(stringArrayResource(text.id))
}

/** 有效期一行的值，写法见 [validityText]；两个日期都没有时为 null。 */
@Composable
private fun validityValue(card: TransitCard): String? = when (val text = card.validityText()) {
    is TransitValidityText.Range -> stringResource(R.string.nfc_valid_range, text.from, text.until)
    is TransitValidityText.Since -> stringResource(R.string.nfc_transit_valid_from, text.from)
    is TransitValidityText.Until -> text.until
    null -> null
}

@Composable
private fun noticeText(notice: TransitNotice): String = stringResource(
    when (notice) {
        TransitNotice.CITY_UNION_SERIAL -> R.string.nfc_transit_notice_city_union
        TransitNotice.LINGNAN_NO_YEAR -> R.string.nfc_transit_notice_lingnan
        TransitNotice.JAPAN_IC -> R.string.nfc_transit_notice_japan
        TransitNotice.OCTOPUS_OFFSET -> R.string.nfc_transit_notice_octopus
        TransitNotice.KSX_NOT_PREPAID -> R.string.nfc_transit_notice_ksx_not_prepaid
        TransitNotice.OPAL_NO_HISTORY -> R.string.nfc_transit_notice_opal
        TransitNotice.CEPAS_ACCOUNT_BASED -> R.string.nfc_transit_notice_cepas
        TransitNotice.CLIPPER_MAY_BE_STALE -> R.string.nfc_transit_notice_clipper
    },
)

@Composable
private fun causeText(gap: TransitGap): String = when (gap.cause) {
    TransitGap.Cause.LOST -> stringResource(R.string.nfc_transit_cause_lost)
    TransitGap.Cause.REFUSED ->
        stringResource(R.string.nfc_transit_cause_refused, gap.sw?.let(::swHex) ?: stringResource(R.string.value_missing))
    TransitGap.Cause.MALFORMED -> stringResource(R.string.nfc_transit_cause_malformed)
    TransitGap.Cause.OUT_OF_TIME -> stringResource(R.string.nfc_transit_cause_out_of_time)
    TransitGap.Cause.IMPLAUSIBLE -> stringResource(R.string.nfc_transit_cause_implausible)
}

@Composable
private fun TransitCardView(card: TransitCard) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val fields = card.scheme.fields
    val currency = card.scheme.currency
    val rows = buildList {
        add(stringResource(R.string.nfc_key_scheme) to schemeName(card.scheme))
        card.fieldRows().forEach { row ->
            when (row) {
                TransitRow.CardNumber ->
                    add(stringResource(R.string.nfc_key_card_number) to (formatCardNumber(card.cardNumber) ?: missing))
                is TransitRow.Fact -> add(factName(row.fact.key) to factText(row.fact))
                TransitRow.Validity -> add(stringResource(R.string.nfc_key_valid) to (validityValue(card) ?: missing))
            }
        }
    }
    // 余额和卡信息的缺口写在字段卡底部；记录的缺口写在记录卡里
    val fieldGaps = card.gaps.filter { it.part != TransitPart.TRANSACTIONS }
    val balanceLabel = stringResource(R.string.nfc_transit_balance)
    val unit = unitName(currency)
    val balance = card.balanceMinor?.let { formatMoney(it, currency) }
    val balanceDescription = if (balance != null) "$balanceLabel $balance $unit" else stringResource(R.string.nfc_transit_balance_missing)
    ControlCard(title = stringResource(R.string.nfc_transit_title)) {
        Column(Modifier.semantics(mergeDescendants = true) { contentDescription = balanceDescription }) {
            Text(balanceLabel, style = typography.label, color = colors.inkSecondary)
            // 没读到时写「—」，版面和读到时一样大
            HeroReading(value = balance ?: missing, unit = unit, style = typography.readingLarge, unitStyle = typography.unitMedium)
        }
        rows.forEach { (k, v) ->
            Separator()
            FieldRow(k, v)
        }
        if (fieldGaps.isNotEmpty()) {
            Separator()
            Text(
                fieldGaps.map { stringResource(R.string.nfc_transit_gap_field, partName(it.part, card.scheme, card), causeText(it)) }
                    .joinToString(""),
                style = typography.note,
                color = colors.ink,
            )
        }
    }
    // 这种卡必须写明的限制：多条合成一段，每条一句
    if (card.notices.isNotEmpty()) {
        NoteBar(text = card.notices.map { noticeText(it) }.joinToString(""), label = stringResource(R.string.ui_note_caution))
    }
    if (TransitField.TRANSACTIONS !in fields) return
    ControlCard(title = stringResource(R.string.nfc_transit_tx_title)) {
        val txGap = card.gaps.firstOrNull { it.part == TransitPart.TRANSACTIONS }
        if (txGap != null) {
            Text(
                when (card.transactionsNote()) {
                    TransitTxNote.SKIPPED -> stringResource(R.string.nfc_transit_gap_tx_skipped)
                    TransitTxNote.UNREAD ->
                        stringResource(R.string.nfc_transit_gap_field, partName(txGap.part, card.scheme, card), causeText(txGap))
                    TransitTxNote.PARTIAL, null ->
                        stringResource(R.string.nfc_transit_gap_tx, causeText(txGap), card.transactions.size)
                },
                style = typography.note,
                color = colors.ink,
            )
            if (card.transactions.isNotEmpty()) Separator()
        } else if (card.transactions.isEmpty()) {
            Text(stringResource(R.string.nfc_transit_tx_empty), style = typography.note, color = colors.inkSecondary)
        }
        card.transactions.forEachIndexed { index, tx ->
            if (index > 0) Separator()
            TransactionRow(tx, currency)
        }
    }
}

@Composable
private fun TransactionRow(tx: TransitTransaction, currency: TransitCurrency) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val detail = buildList {
        add(
            stringResource(
                when (tx.kind) {
                    TransitTransaction.Kind.PURCHASE -> R.string.nfc_tx_purchase
                    TransitTransaction.Kind.RECHARGE -> R.string.nfc_tx_recharge
                    TransitTransaction.Kind.OTHER -> R.string.nfc_tx_other
                },
            ),
        )
        tx.terminal?.let { add(stringResource(R.string.nfc_tx_terminal, it)) }
        addAll(codeTexts(tx.codes))
        // 卡里原样存的文字，不解释
        tx.note?.let { add(it) }
        tx.balanceAfterMinor?.let { add(stringResource(R.string.nfc_transit_tx_balance_after, formatMoney(it, currency))) }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(transitWhen(tx) ?: missing, style = typography.numericLabel, color = colors.ink)
            Text(detail.joinToString("\u00A0· "), style = typography.label, color = colors.inkSecondary)
        }
        Text(formatTransactionAmount(tx, currency) ?: missing, style = typography.readingInline, color = colors.ink)
    }
}

/** 记录里的原始代码：机构、进出站（有进有出时合成一段）、线路，按这个顺序。 */
@Composable
private fun codeTexts(codes: List<TransitCode>): List<String> {
    fun first(kind: TransitCode.Kind) = codes.firstOrNull { it.kind == kind }?.hex
    val from = first(TransitCode.Kind.FROM)
    val to = first(TransitCode.Kind.TO)
    return buildList {
        first(TransitCode.Kind.AGENCY)?.let { add(stringResource(R.string.nfc_transit_code_agency, it)) }
        when {
            from != null && to != null -> add(stringResource(R.string.nfc_transit_code_from_to, from, to))
            from != null -> add(stringResource(R.string.nfc_transit_code_from, from))
            to != null -> add(stringResource(R.string.nfc_transit_code_to, to))
        }
        first(TransitCode.Kind.LINE)?.let { add(stringResource(R.string.nfc_transit_code_line, it)) }
    }
}

// ── 预览 ──

@Composable
private fun NfcPreviewFrame(state: NfcUiState) {
    ToolboxTheme(reducedMotion = true) {
        NfcScreen(
            state, onBack = {}, onOpenSettings = {}, onSelectMode = {}, onToggleListening = {},
            onSelectWriteKind = {}, onWriteInput = {}, onArmWrite = {}, onCancelWrite = {},
        )
    }
}

private val previewTag = NfcTagSummary(
    uidHex = "04:A2:3F:1A:6C:80:00",
    techs = listOf("NfcA", "MifareUltralight", "Ndef"),
    typeLabel = "NTAG215",
    atqaHex = "4400",
    sakHex = "00",
    maxTransceiveLength = 253,
    mifareClassic = null,
    ultralight = null,
    ndef = NdefInfo(
        type = "org.nfcforum.ndef.type2",
        maxSize = 492,
        isWritable = true,
        canMakeReadOnly = true,
        message = listOf(uriRecord("https://example.com"), textRecord("会议室 3 号门")),
    ),
)

@Preview(name = "就绪 · 等待贴卡", widthDp = 390, heightDp = 844)
@Composable
private fun NfcWaitingPreview() = NfcPreviewFrame(NfcUiState())

@Preview(name = "读到标签", widthDp = 390, heightDp = 1100)
@Composable
private fun NfcReadPreview() = NfcPreviewFrame(NfcUiState(read = ReadOutcome.Read(tagFacts(previewTag))))

@Preview(name = "读取中移开 · 360 dp 大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun NfcIncompletePreview() = NfcPreviewFrame(
    NfcUiState(read = ReadOutcome.Read(tagFacts(previewTag.copy(ndef = previewTag.ndef?.copy(message = null))))),
)

@Preview(name = "读到标签 · 芯片体检", widthDp = 390, heightDp = 2000)
@Composable
private fun NfcChipCheckPreview() = NfcPreviewFrame(
    NfcUiState(read = ReadOutcome.Read(tagFacts(previewTag.copy(typeLabel = "NTAG213")), chipFacts(previewNtag213Inspection()))),
)

@Preview(name = "芯片体检 · 有读保护 · 360 dp 大字", widthDp = 360, heightDp = 2000, fontScale = 1.3f)
@Composable
private fun NfcChipProtectedPreview() = NfcPreviewFrame(
    NfcUiState(
        read = ReadOutcome.Read(tagFacts(previewTag.copy(typeLabel = "NTAG213")), chipFacts(previewNtag213Inspection(protectedFrom = 0x10))),
    ),
)

@Preview(name = "写入 · 等待标签", widthDp = 390, heightDp = 900)
@Composable
private fun NfcWriteArmedPreview() = NfcPreviewFrame(
    NfcUiState(
        mode = NfcMode.WRITE,
        writeKind = WriteKind.URI,
        uriInput = "example.com",
        draft = writeDraft(WriteKind.URI, "example.com"),
        writeArmed = true,
    ),
)

@Preview(name = "写入 · 容量不够", widthDp = 390, heightDp = 900)
@Composable
private fun NfcWriteTooLargePreview() = NfcPreviewFrame(
    NfcUiState(
        mode = NfcMode.WRITE,
        textInput = "一段很长的文字",
        draft = writeDraft(WriteKind.TEXT, "一段很长的文字"),
        write = WriteOutcome(NdefWriteResult.TooLarge(needed = 180, capacity = 137)),
    ),
)

private val previewTransitCard = TransitCard(
    scheme = TransitScheme.T_UNION,
    cardNumber = "3100000000000000001",
    balanceMinor = 2350,
    validFrom = LocalDate.of(2024, 2, 29),
    validUntil = LocalDate.of(2034, 2, 28),
    transactions = listOf(
        TransitTransaction(LocalDateTime.of(2024, 12, 29, 14, 17), 200, TransitTransaction.Kind.PURCHASE, "000000000001"),
        TransitTransaction(LocalDateTime.of(2024, 12, 1, 9, 30), 5000, TransitTransaction.Kind.RECHARGE, null),
    ),
)

private fun transitPreviewState(transit: TransitOutcome) = NfcUiState(mode = NfcMode.TRANSIT, transit = transit)

@Preview(name = "交通卡", widthDp = 390, heightDp = 1200)
@Composable
private fun NfcTransitPreview() = NfcPreviewFrame(transitPreviewState(TransitOutcome.Cards(listOf(previewTransitCard))))

@Preview(name = "交通卡 · 记录没读全 · 360 dp 大字", widthDp = 360, heightDp = 1200, fontScale = 1.3f)
@Composable
private fun NfcTransitIncompletePreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                previewTransitCard.copy(
                    balanceMinor = 0,
                    validFrom = null,
                    transactions = previewTransitCard.transactions.take(1),
                    gaps = listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6A82, read = 1)),
                ),
            ),
        ),
    ),
)

@Preview(name = "交通卡 · 余额没读到 · 卡号有", widthDp = 390, heightDp = 1200)
@Composable
private fun NfcTransitNoBalancePreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                previewTransitCard.copy(
                    balanceMinor = null,
                    gaps = listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)),
                ),
            ),
        ),
    ),
)

@Preview(name = "交通卡 · 读到两个应用", widthDp = 390, heightDp = 2000)
@Composable
private fun NfcTransitTwoCardsPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                previewTransitCard,
                previewTransitCard.copy(
                    cardNumber = null,
                    balanceMinor = -125,
                    validFrom = null,
                    validUntil = null,
                    transactions = listOf(
                        TransitTransaction(
                            time = null,
                            amountMinor = 300,
                            kind = TransitTransaction.Kind.PURCHASE,
                            terminal = null,
                            date = LocalDate.of(2024, 11, 30),
                            balanceAfterMinor = 2050,
                            codes = listOf(
                                TransitCode(TransitCode.Kind.AGENCY, "0004"),
                                TransitCode(TransitCode.Kind.FROM, "0008"),
                                TransitCode(TransitCode.Kind.TO, "000E"),
                            ),
                        ),
                        TransitTransaction(null, null, TransitTransaction.Kind.OTHER, null),
                    ),
                    gaps = listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST)),
                ),
            ),
        ),
    ),
)

@Preview(name = "交通卡 · 两个应用都没读成", widthDp = 390, heightDp = 2000)
@Composable
private fun NfcTransitTwoUnreadPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Unread(
            listOf(
                TransitCard(
                    scheme = TransitScheme.T_UNION,
                    cardNumber = null,
                    balanceMinor = null,
                    validFrom = null,
                    validUntil = null,
                    transactions = emptyList(),
                    gaps = listOf(
                        TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985),
                        TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6985, skipped = true),
                    ),
                ),
                TransitCard(
                    scheme = TransitScheme.SHENZHEN,
                    cardNumber = null,
                    balanceMinor = null,
                    validFrom = null,
                    validUntil = null,
                    transactions = emptyList(),
                    gaps = listOf(
                        TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                        TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST),
                        TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, skipped = true),
                    ),
                ),
            ),
        ),
    ),
)

@Preview(name = "交通卡 · 深圳通", widthDp = 390, heightDp = 1200)
@Composable
private fun NfcTransitShenzhenPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                TransitCard(
                    scheme = TransitScheme.SHENZHEN,
                    cardNumber = "123456789",
                    balanceMinor = 1760,
                    validFrom = LocalDate.of(2020, 1, 1),
                    validUntil = LocalDate.of(2030, 12, 31),
                    transactions = listOf(
                        TransitTransaction(LocalDateTime.of(2024, 12, 5, 8, 42), 400, TransitTransaction.Kind.PURCHASE, "000060123401"),
                        TransitTransaction(LocalDateTime.of(2024, 12, 1, 19, 5), 5000, TransitTransaction.Kind.RECHARGE, null),
                    ),
                ),
            ),
        ),
    ),
)

@Preview(name = "交通卡 · 住建部互联互通卡", widthDp = 390, heightDp = 1500)
@Composable
private fun NfcTransitCityUnionPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                TransitCard(
                    scheme = TransitScheme.CITY_UNION,
                    cardNumber = null,
                    balanceMinor = 1400,
                    validFrom = LocalDate.of(2021, 11, 10),
                    validUntil = LocalDate.of(2099, 12, 30),
                    transactions = listOf(
                        TransitTransaction(LocalDateTime.of(2024, 12, 5, 8, 42), 200, TransitTransaction.Kind.PURCHASE, "7100A0123401"),
                        TransitTransaction(LocalDateTime.of(2024, 12, 3, 18, 10), 150, TransitTransaction.Kind.PURCHASE, "310020203040"),
                        TransitTransaction(LocalDateTime.of(2024, 11, 30, 12, 0), 5000, TransitTransaction.Kind.RECHARGE, "710010203040"),
                    ),
                    facts = listOf(
                        TransitFact(TransitFactKey.CITY_CODE, TransitFactValue.Code("7100")),
                        TransitFact(TransitFactKey.SERIAL_RAW, TransitFactValue.Code("7100000100123456")),
                    ),
                    notices = listOf(TransitNotice.CITY_UNION_SERIAL),
                ),
            ),
        ),
    ),
)

@Preview(name = "交通卡 · 武汉通", widthDp = 390, heightDp = 1200)
@Composable
private fun NfcTransitWuhanPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                TransitCard(
                    scheme = TransitScheme.WUHAN,
                    cardNumber = null,
                    balanceMinor = 3120,
                    validFrom = LocalDate.of(2019, 6, 1),
                    validUntil = LocalDate.of(2029, 5, 31),
                    transactions = listOf(
                        TransitTransaction(LocalDateTime.of(2024, 12, 5, 8, 42), 200, TransitTransaction.Kind.PURCHASE, "4300A0123401"),
                        TransitTransaction(LocalDateTime.of(2024, 12, 2, 19, 5), 5000, TransitTransaction.Kind.RECHARGE, null),
                    ),
                ),
            ),
        ),
    ),
)

@Preview(name = "交通卡 · 武汉通 · 有效期不成对", widthDp = 390, heightDp = 1200)
@Composable
private fun NfcTransitWuhanNoDatesPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                TransitCard(
                    scheme = TransitScheme.WUHAN,
                    cardNumber = null,
                    balanceMinor = 3120,
                    validFrom = null,
                    validUntil = null,
                    transactions = emptyList(),
                    gaps = listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)),
                ),
            ),
        ),
    ),
)

@Preview(name = "交通卡 · 岭南通 · 360 dp 大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun NfcTransitLingnanPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                TransitCard(
                    scheme = TransitScheme.LINGNAN,
                    cardNumber = "5100001234",
                    balanceMinor = 2000,
                    validFrom = null,
                    validUntil = LocalDate.of(2030, 12, 31),
                    transactions = listOf(
                        TransitTransaction(
                            time = null,
                            amountMinor = 200,
                            kind = TransitTransaction.Kind.PURCHASE,
                            terminal = "010203040506",
                            yearless = TransitYearlessTime(12, 5, 14, 17),
                        ),
                        TransitTransaction(
                            time = null,
                            amountMinor = 5000,
                            kind = TransitTransaction.Kind.RECHARGE,
                            terminal = "010203040507",
                            yearless = TransitYearlessTime(11, 30, 9, 2),
                        ),
                        // 月日时分不合法的记录：时间写「—」
                        TransitTransaction(null, 300, TransitTransaction.Kind.PURCHASE, "010203040506"),
                    ),
                    notices = listOf(TransitNotice.LINGNAN_NO_YEAR),
                ),
            ),
        ),
    ),
)

@Preview(name = "交通卡 · 岭南通 · 钱包应用没选中", widthDp = 390, heightDp = 1200)
@Composable
private fun NfcTransitLingnanNoWalletPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                TransitCard(
                    scheme = TransitScheme.LINGNAN,
                    cardNumber = "5100001234",
                    balanceMinor = null,
                    validFrom = null,
                    validUntil = LocalDate.of(2030, 12, 31),
                    transactions = emptyList(),
                    gaps = listOf(
                        TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6A82),
                        TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6A82, skipped = true),
                    ),
                ),
            ),
        ),
    ),
)

/** 日本交通 IC 卡：记录写满 20 条，新的在前。乘车只到日、带进出站代码，买东西带时分，公交带线路，最旧一条没有金额。 */
private val previewJapanIcCard = TransitCard(
    scheme = TransitScheme.JAPAN_IC,
    cardNumber = null,
    balanceMinor = 10674,
    validFrom = null,
    validUntil = null,
    transactions = buildList {
        var balance = 10_674L
        for (i in 0 until MAX_TRANSACTIONS) {
            val date = LocalDate.of(2024, 12, 24).minusDays(i.toLong())
            val recharge = i % 6 == 2
            val shopping = i % 6 == 4
            val amount = when {
                recharge -> 3000L
                shopping -> 150L
                else -> 290L
            }
            val codes = when (i % 6) {
                2 -> listOf(TransitCode(TransitCode.Kind.FROM, "D952"))
                4 -> emptyList()
                5 -> listOf(TransitCode(TransitCode.Kind.LINE, "1234"))
                else -> listOf(TransitCode(TransitCode.Kind.FROM, "8F43"), TransitCode(TransitCode.Kind.TO, "D952"))
            }
            add(
                TransitTransaction(
                    time = if (shopping) date.atTime(11, 36, 8) else null,
                    amountMinor = amount.takeIf { i < MAX_TRANSACTIONS - 1 },
                    kind = if (recharge) TransitTransaction.Kind.RECHARGE else TransitTransaction.Kind.PURCHASE,
                    terminal = null,
                    date = date,
                    balanceAfterMinor = balance,
                    codes = codes,
                ),
            )
            balance += if (recharge) -amount else amount
        }
    },
    notices = listOf(TransitNotice.JAPAN_IC),
)

@Preview(name = "交通卡 · 日本交通 IC 卡 · 360 dp 大字", widthDp = 360, heightDp = 3200, fontScale = 1.3f)
@Composable
private fun NfcTransitJapanIcPreview() = NfcPreviewFrame(transitPreviewState(TransitOutcome.Cards(listOf(previewJapanIcCard))))

/** 八达通：只有余额（0.1 港元记账，显示一位小数），没有卡号、有效期和记录。 */
private val previewOctopusCard = TransitCard(
    scheme = TransitScheme.OCTOPUS,
    cardNumber = null,
    balanceMinor = 4500,
    validFrom = null,
    validUntil = null,
    transactions = emptyList(),
    notices = listOf(TransitNotice.OCTOPUS_OFFSET),
)

@Preview(name = "交通卡 · 八达通", widthDp = 390, heightDp = 1000)
@Composable
private fun NfcTransitOctopusPreview() = NfcPreviewFrame(transitPreviewState(TransitOutcome.Cards(listOf(previewOctopusCard))))

@Preview(name = "交通卡 · 八达通欠款 · 360 dp 大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun NfcTransitOctopusOwingPreview() = NfcPreviewFrame(
    transitPreviewState(TransitOutcome.Cards(listOf(previewOctopusCard.copy(balanceMinor = -150)))),
)

/** T-money：卡号 16 位，记录带交易后余额，一条记录的时间组不成合法日期（写「—」）。 */
private val previewTmoneyCard = TransitCard(
    scheme = TransitScheme.TMONEY,
    cardNumber = "1234567890123456",
    balanceMinor = 1590,
    validFrom = LocalDate.of(2024, 4, 18),
    validUntil = LocalDate.of(2029, 4, 17),
    transactions = listOf(
        TransitTransaction(LocalDateTime.of(2026, 12, 1, 8, 30, 15), 1250, TransitTransaction.Kind.PURCHASE, null, balanceAfterMinor = 1590),
        TransitTransaction(LocalDateTime.of(2026, 11, 30, 19, 15), 2000, TransitTransaction.Kind.RECHARGE, null, balanceAfterMinor = 2840),
        TransitTransaction(null, 1400, TransitTransaction.Kind.PURCHASE, null, balanceAfterMinor = 840),
    ),
)

@Preview(name = "交通卡 · T-money", widthDp = 390, heightDp = 1200)
@Composable
private fun NfcTransitTmoneyPreview() = NfcPreviewFrame(transitPreviewState(TransitOutcome.Cards(listOf(previewTmoneyCard))))

@Preview(name = "交通卡 · Cashbee · 不是储值卡 · 卡号没读到 · 360 dp 大字", widthDp = 360, heightDp = 1400, fontScale = 1.3f)
@Composable
private fun NfcTransitCashbeePreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                previewTmoneyCard.copy(
                    scheme = TransitScheme.CASHBEE,
                    cardNumber = null,
                    balanceMinor = 0,
                    gaps = listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)),
                    notices = listOf(TransitNotice.KSX_NOT_PREPAID),
                ),
            ),
        ),
    ),
)

/** Opal：没有有效期和记录卡；卡号下面是最后一次刷卡的情况、那一周的计费行程、自动充值和卡状态。 */
private val previewOpalCard = TransitCard(
    scheme = TransitScheme.OPAL,
    cardNumber = "3085220123456783",
    balanceMinor = 1250,
    validFrom = null,
    validUntil = null,
    transactions = emptyList(),
    facts = listOf(
        TransitFact(TransitFactKey.LAST_TAP, TransitFactValue.Moment(LocalDateTime.of(2026, 12, 1, 8, 30))),
        TransitFact(TransitFactKey.LAST_MODE, TransitFactValue.Choice(2)),
        TransitFact(TransitFactKey.WEEKLY_TRIPS, TransitFactValue.Count(5)),
        TransitFact(TransitFactKey.AUTO_TOP_UP, TransitFactValue.Flag(true)),
        TransitFact(TransitFactKey.BLOCKED, TransitFactValue.Flag(false)),
    ),
    notices = listOf(TransitNotice.OPAL_NO_HISTORY),
)

@Preview(name = "交通卡 · Opal", widthDp = 390, heightDp = 1100)
@Composable
private fun NfcTransitOpalPreview() = NfcPreviewFrame(transitPreviewState(TransitOutcome.Cards(listOf(previewOpalCard))))

@Preview(name = "交通卡 · Opal · 欠费 · 卡号不合常理 · 已冻结 · 360 dp 大字", widthDp = 360, heightDp = 1200, fontScale = 1.3f)
@Composable
private fun NfcTransitOpalBlockedPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                previewOpalCard.copy(
                    cardNumber = null,
                    balanceMinor = -182,
                    gaps = listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.IMPLAUSIBLE)),
                    // 交通方式是保留值时没有「上次乘坐」一行；计费行程到 15 写「15 次或更多」
                    facts = listOf(
                        TransitFact(TransitFactKey.LAST_TAP, TransitFactValue.Moment(LocalDateTime.of(2026, 11, 28, 23, 59))),
                        TransitFact(TransitFactKey.WEEKLY_TRIPS, TransitFactValue.Count(15)),
                        TransitFact(TransitFactKey.AUTO_TOP_UP, TransitFactValue.Flag(false)),
                        TransitFact(TransitFactKey.BLOCKED, TransitFactValue.Flag(true)),
                    ),
                ),
            ),
        ),
    ),
)

/** 新加坡 EZ-Link：余额只有到期日，记录第二行接卡里原样存的 8 个字符（有才接）。 */
private val previewEzLinkCard = TransitCard(
    scheme = TransitScheme.EZ_LINK,
    cardNumber = "1009876543210123",
    balanceMinor = 838,
    validFrom = null,
    validUntil = LocalDate.of(2029, 12, 8),
    transactions = listOf(
        TransitTransaction(LocalDateTime.of(2024, 3, 2, 19, 5), 2000, TransitTransaction.Kind.RECHARGE, null),
        TransitTransaction(LocalDateTime.of(2024, 3, 1, 18, 12), 92, TransitTransaction.Kind.PURCHASE, null, note = "BUS 174"),
        TransitTransaction(LocalDateTime.of(2024, 3, 1, 8, 30), 187, TransitTransaction.Kind.PURCHASE, null, note = "AAA-BBB"),
    ),
    notices = listOf(TransitNotice.CEPAS_ACCOUNT_BASED),
)

@Preview(name = "交通卡 · EZ-Link", widthDp = 390, heightDp = 1400)
@Composable
private fun NfcTransitEzLinkPreview() = NfcPreviewFrame(transitPreviewState(TransitOutcome.Cards(listOf(previewEzLinkCard))))

@Preview(name = "交通卡 · 新加坡 CEPAS 卡 · 卡号没读到 · 记录被拒 · 360 dp 大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun NfcTransitCepasRefusedPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                // 记录命令被拒：只剩钱包里自带的最近一笔
                previewEzLinkCard.copy(
                    scheme = TransitScheme.CEPAS_OTHER,
                    cardNumber = null,
                    balanceMinor = -150,
                    transactions = previewEzLinkCard.transactions.takeLast(1),
                    gaps = listOf(
                        TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED),
                        TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6700),
                    ),
                ),
            ),
        ),
    ),
)

/**
 * Clipper：卡号是不补零的十进制，有效期只有到期日。行程带机构和进出站代码，充值带充值点代码，按时间混排；
 * 一条行程的票价最高位是 1，不显示金额。每张卡都带提示条。
 */
private val previewClipperCard = TransitCard(
    scheme = TransitScheme.CLIPPER,
    cardNumber = "1000234567",
    balanceMinor = 1450,
    validFrom = null,
    validUntil = LocalDate.of(2030, 1, 1),
    transactions = listOf(
        TransitTransaction(
            LocalDateTime.of(2025, 6, 1, 10, 30),
            300,
            TransitTransaction.Kind.PURCHASE,
            null,
            codes = listOf(
                TransitCode(TransitCode.Kind.AGENCY, "0004"),
                TransitCode(TransitCode.Kind.FROM, "0008"),
                TransitCode(TransitCode.Kind.TO, "000E"),
            ),
        ),
        TransitTransaction(
            LocalDateTime.of(2025, 5, 31, 18, 5),
            250,
            TransitTransaction.Kind.PURCHASE,
            null,
            codes = listOf(TransitCode(TransitCode.Kind.AGENCY, "0012"), TransitCode(TransitCode.Kind.FROM, "0031")),
        ),
        TransitTransaction(
            LocalDateTime.of(2025, 5, 20, 9, 0),
            2000,
            TransitTransaction.Kind.RECHARGE,
            null,
            codes = listOf(TransitCode(TransitCode.Kind.AGENCY, "01BC")),
        ),
        TransitTransaction(
            LocalDateTime.of(2025, 5, 19, 7, 42),
            null,
            TransitTransaction.Kind.PURCHASE,
            null,
            codes = listOf(TransitCode(TransitCode.Kind.AGENCY, "0006"), TransitCode(TransitCode.Kind.FROM, "0003")),
        ),
    ),
    notices = listOf(TransitNotice.CLIPPER_MAY_BE_STALE),
)

@Preview(name = "交通卡 · Clipper", widthDp = 390, heightDp = 1500)
@Composable
private fun NfcTransitClipperPreview() = NfcPreviewFrame(transitPreviewState(TransitOutcome.Cards(listOf(previewClipperCard))))

@Preview(name = "交通卡 · Clipper · 余额被拒 · 没有有效期 · 360 dp 大字", widthDp = 360, heightDp = 1700, fontScale = 1.3f)
@Composable
private fun NfcTransitClipperRefusedPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Cards(
            listOf(
                // 余额文件要认证：余额写「—」，提示条照样有；有效期那个文件读不到只是不显示，不算缺口
                previewClipperCard.copy(
                    balanceMinor = null,
                    validUntil = null,
                    gaps = listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x91AE)),
                ),
            ),
        ),
    ),
)

@Preview(name = "交通卡 · 读到一半被拿开", widthDp = 390, heightDp = 844)
@Composable
private fun NfcTransitInterruptedPreview() = NfcPreviewFrame(transitPreviewState(TransitOutcome.Interrupted(TransitScheme.T_UNION)))

@Preview(name = "交通卡 · 认出但被拒绝 · 360 dp 大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun NfcTransitRefusedPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985)),
    ),
)

@Preview(name = "交通卡 · 选应用被拒绝", widthDp = 390, heightDp = 844)
@Composable
private fun NfcTransitSelectRefusedPreview() = NfcPreviewFrame(
    transitPreviewState(
        TransitOutcome.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, sw = 0x6985)),
    ),
)

@Preview(name = "不是交通卡", widthDp = 390, heightDp = 844)
@Composable
private fun NfcNotTransitPreview() = NfcPreviewFrame(transitPreviewState(TransitOutcome.NotTransit))

@Preview(name = "NFC 未开启", widthDp = 390, heightDp = 844)
@Composable
private fun NfcDisabledPreview() = NfcPreviewFrame(NfcUiState(availability = NfcAvailability.DISABLED))

@Preview(name = "本机没有 NFC", widthDp = 390, heightDp = 844)
@Composable
private fun NfcUnsupportedPreview() = NfcPreviewFrame(NfcUiState(availability = NfcAvailability.UNSUPPORTED))
