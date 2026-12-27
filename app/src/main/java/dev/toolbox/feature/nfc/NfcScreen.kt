package dev.toolbox.feature.nfc

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.provider.Settings
import androidx.annotation.StringRes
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SegmentedToggle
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

/** NFC 页面（无状态）：分类色读数区（贴卡圆环、这次的结果）+ 页签 + 各页签的读数卡和白卡片 + 底部主按钮。 */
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
                rows = nfcInfoRows(state.transit),
            )
        },
    ) {
        // 本机没有 NFC、NFC 没开和读数区在同一个位置切换；只按可用状态换，读到的内容变了不触发过渡
        PanelSwap(target = state, key = { it.availability }, label = "nfc-panel") { shown ->
            if (shown.availability == NfcAvailability.READY) {
                ResultPanel(shown)
            } else {
                val unsupported = shown.availability == NfcAvailability.UNSUPPORTED
                InstrumentPanel(containerColor = category.container) {
                    Text(
                        stringResource(if (unsupported) R.string.nfc_status_unsupported else R.string.nfc_status_disabled),
                        style = ToolboxTheme.typography.cardTitle,
                        color = ToolboxTheme.colors.ink,
                    )
                }
            }
        }
        if (state.availability != NfcAvailability.READY) return@ToolScaffold

        SegmentedToggle(
            labels = stringArrayResource(R.array.nfc_modes).toList(),
            selectedIndex = state.mode.ordinal,
            onSelect = { onSelectMode(NfcMode.entries[it]) },
        )
        // 切页签：旧的一组淡出、新的淡入，高度跟着过渡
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
    }
}

/**
 * 说明卡的各行。原来写在页面上的参照、限制、用法都在这里；
 * 这次读到的交通卡有必须写明的限制时（八达通的固定差值、账户制的卡……），按卡种接在最后。
 */
@Composable
private fun nfcInfoRows(transit: TransitOutcome?): List<InfoSheetRow> = buildList {
    add(InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.nfc_transit_info_measures)))
    add(InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.nfc_info_range)))
    add(InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.nfc_info_usage)))
    add(InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.nfc_transit_known)))
    add(InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.nfc_info_caution)))
    add(InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.nfc_chip_info_limit)))
    add(InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.nfc_info_failure)))
    transit?.listedCards().orEmpty().filter { it.notices.isNotEmpty() }.distinctBy { it.scheme }.forEach { card ->
        add(InfoSheetRow(schemeName(card.scheme), card.notices.map { noticeText(it) }.joinToString("")))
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

// ── 读数区 ──

/** 圆环下面那一行：几个字（标签类型、正在读、没读成）、一个数（交通卡余额），或者什么都没有（「—」）。 */
private sealed interface PanelLine {
    data object None : PanelLine

    /** 卡上读到的原文（标签类型）。 */
    data class Raw(val text: String) : PanelLine

    data class Words(@StringRes val id: Int, val count: Int? = null) : PanelLine

    /** 余额；[minor] 为 null 是认出了卡但余额没读到，写「—」带单位。 */
    data class Money(val minor: Long?, val currency: TransitCurrency) : PanelLine
}

/** 正在处理一张卡时不看页签，都写正在读 / 写；否则写当前页签上一次的结果。 */
private fun panelLine(state: NfcUiState): PanelLine = when {
    state.busy == NfcMode.WRITE -> PanelLine.Words(R.string.nfc_line_writing)
    state.busy != null -> PanelLine.Words(R.string.nfc_line_reading)
    else -> when (state.mode) {
        NfcMode.READ -> when (val read = state.read) {
            null -> PanelLine.None
            ReadOutcome.Failed -> PanelLine.Words(R.string.nfc_line_read_failed)
            is ReadOutcome.Read -> PanelLine.Raw(read.facts.typeLabel)
        }
        NfcMode.WRITE -> when {
            state.writeArmed -> PanelLine.None
            state.unarmedTap -> PanelLine.Words(R.string.nfc_line_unarmed)
            else -> state.write?.let { PanelLine.Words(writeLine(it)) } ?: PanelLine.None
        }
        NfcMode.TRANSIT -> when (val transit = state.transit) {
            null -> PanelLine.None
            // 只有一个应用时余额写在这里；几个应用是不是同一个钱包没有定论，只说认出几个，余额各写各的
            is TransitOutcome.Cards -> transit.cards.singleOrNull()?.let { PanelLine.Money(it.balanceMinor, it.scheme.currency) }
                ?: PanelLine.Words(R.string.nfc_transit_line_apps, transit.cards.size)
            is TransitOutcome.Unread, is TransitOutcome.Failed -> PanelLine.Words(R.string.nfc_transit_line_failed)
            TransitOutcome.NotTransit -> PanelLine.Words(R.string.nfc_transit_line_unknown)
            TransitOutcome.NoTech -> PanelLine.Words(R.string.nfc_transit_line_no_tech)
            TransitOutcome.ConnectFailed -> PanelLine.Words(R.string.nfc_transit_line_no_connection)
            is TransitOutcome.Interrupted -> PanelLine.Words(R.string.nfc_transit_line_lost)
        }
    }
}

/** 写入结果用几个字怎么说；写进去但读回来不一致不算写成。 */
@StringRes
private fun writeLine(outcome: WriteOutcome): Int = when (outcome.result) {
    NdefWriteResult.Written -> if (outcome.verified == false) R.string.nfc_line_mismatch else R.string.nfc_line_written
    NdefWriteResult.ReadOnly -> R.string.nfc_line_readonly
    is NdefWriteResult.TooLarge -> R.string.nfc_line_too_large
    NdefWriteResult.NotNdef -> R.string.nfc_line_not_ndef
    is NdefWriteResult.Failed -> R.string.nfc_line_write_failed
}

/** 分类色读数区：贴卡圆环在上，这次的结果在下。 */
@Composable
private fun ResultPanel(state: NfcUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = Category.WIRELESS.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TagRing(
            waiting = state.busy == null && state.readerWantedAndActive(),
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (state.mode == NfcMode.TRANSIT) {
                // 交通卡页签这一行按余额的字号留出高度：等卡、没读成时和读到余额时一样高。只占位置，不画、不念
                NumericText(
                    text = "0",
                    style = typography.readingLarge,
                    modifier = Modifier
                        .alpha(0f)
                        .clearAndSetSemantics { },
                )
            }
            when (val line = panelLine(state)) {
                is PanelLine.Money -> {
                    val unit = unitName(line.currency)
                    val value = line.minor?.let { formatMoney(it, line.currency) }
                    val description = if (value != null) {
                        stringResource(R.string.nfc_transit_balance) + " $value $unit"
                    } else {
                        stringResource(R.string.nfc_transit_balance_missing)
                    }
                    HeroReading(
                        value = value ?: stringResource(R.string.value_missing),
                        unit = unit,
                        style = typography.readingLarge,
                        unitStyle = typography.unitMedium,
                        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
                    )
                }
                else -> Text(
                    text = when (line) {
                        is PanelLine.Raw -> line.text
                        is PanelLine.Words -> if (line.count != null) stringResource(line.id, line.count) else stringResource(line.id)
                        else -> stringResource(R.string.value_missing)
                    },
                    style = typography.cardTitle.headingLineBreak(),
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                )
            }
        }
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

/** 一格读数卡的内容。 */
internal data class ReadingCell(val label: String, val value: String, val caption: String? = null, val numeric: Boolean = true)

/** 几格读数卡排成几排（每排几格见 [cellRowSizes]），排与排的间距和页面的块间距一样。 */
@Composable
internal fun ReadingCellRows(cells: List<ReadingCell>, perRow: Int, modifier: Modifier = Modifier) {
    if (cells.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
        var start = 0
        cellRowSizes(cells.size, perRow).forEach { count ->
            val row = cells.subList(start, start + count)
            start += count
            ReadingCardRow {
                row.forEach { ReadingCard(it.label, it.value, size = ReadingCardSize.Small, numeric = it.numeric, caption = it.caption) }
            }
        }
    }
}

// ── 读取 ──

/** 三格读数卡一直在（没读到时写「—」）；读到标签后，UID、记录和芯片体检在下面展开。 */
@Composable
private fun ReadSection(read: ReadOutcome?) {
    val current = read as? ReadOutcome.Read
    val facts = current?.facts
    val missing = stringResource(R.string.value_missing)
    Column {
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.nfc_key_capacity),
                (facts?.capacity ?: facts?.classic?.sizeBytes)?.let { stringResource(R.string.nfc_bytes, it) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.nfc_key_used),
                facts?.usedBytes?.let { stringResource(R.string.nfc_bytes, it) } ?: missing,
                size = ReadingCardSize.Small,
            )
            val writable = facts?.writable
            ReadingCard(
                stringResource(R.string.nfc_key_writable),
                if (writable == null) missing else stringResource(if (writable) R.string.nfc_writable_yes else R.string.nfc_writable_no),
                size = ReadingCardSize.Small,
                numeric = writable == null,
            )
        }
        // 收起的过渡期间 read 已经换了，画最后一次读到的
        val shown = rememberLastNonNull(current)
        ExpandingBelow(visible = current != null, gap = ToolboxDimens.SectionGapCompact) {
            shown?.let { ReadDetails(it) }
        }
    }
}

/** 读到的标签：UID 和技术、NDEF 记录、没读完的提示，芯片体检做完后接在最后。 */
@Composable
private fun ReadDetails(read: ReadOutcome.Read) {
    val f = read.facts
    val missing = stringResource(R.string.value_missing)
    Column {
        Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
            val rows = buildList {
                add(stringResource(R.string.nfc_key_uid) to f.uid.ifEmpty { missing })
                add(stringResource(R.string.nfc_key_techs) to f.techs.joinToString("\u00A0· ").ifEmpty { missing })
                f.atqaSak?.let { add(stringResource(R.string.nfc_key_atqa_sak) to it) }
                f.classic?.let { add(stringResource(R.string.nfc_key_storage) to classicText(it)) }
                add(stringResource(R.string.nfc_key_ndef) to (f.ndefType ?: stringResource(R.string.nfc_ndef_none)))
            }
            FieldCard(title = null, rows = rows, description = stringResource(R.string.nfc_read_title))
            RecordsCard(f)
            if (f.ndefIncomplete) NoteBar(text = stringResource(R.string.nfc_records_incomplete), tone = NoteTone.Caution)
        }
        // 芯片体检比摘要晚到：做完后在下面展开（块间距放在展开的那一块里）
        val chip = rememberLastNonNull(read.chip)
        ExpandingBelow(visible = read.chip != null, gap = ToolboxDimens.SectionGapCompact) {
            chip?.let { ChipCards(it) }
        }
    }
}

@Composable
private fun classicText(info: MifareClassicInfo): String =
    stringResource(R.string.nfc_storage_value, info.sectorCount, info.blockCount, info.sizeBytes)

/** NDEF 记录：一条一段，行头是「记录 1 · 网址」。标签上没有记录时整张卡不画。 */
@Composable
private fun RecordsCard(f: TagFacts) {
    val records = f.records
    if (records.isNullOrEmpty()) return
    ControlCard(description = stringResource(R.string.nfc_records_title)) {
        records.forEachIndexed { index, row ->
            if (index > 0) Separator()
            RecordItem(index + 1, row)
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

/**
 * 白卡片里的「项目名 … 值」列表（标签的 UID 和技术、交通卡的卡号）。值长了换行，不截断。
 * [title] 为 null 时没有标题，这时把这张卡是什么传给 [description]，只念给读屏。
 */
@Composable
internal fun FieldCard(
    title: String?,
    rows: List<Pair<String, String>>,
    top: (@Composable () -> Unit)? = null,
    description: String? = null,
) {
    ControlCard(title = title, description = description) {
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

/** 内容大小、上次读到的标签容量两格读数卡 + 内容卡片；没写成的原因在卡片下面展开。 */
@Composable
private fun WriteSection(state: NfcUiState, onSelectWriteKind: (WriteKind) -> Unit, onWriteInput: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val missing = stringResource(R.string.value_missing)
    val draft = state.draft
    val capacity = state.lastCapacity
    ReadingCardRow {
        ReadingCard(
            stringResource(R.string.nfc_write_size_label),
            (draft as? WriteDraft.Ready)?.let { stringResource(R.string.nfc_bytes, it.sizeBytes) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            stringResource(R.string.nfc_write_capacity_label),
            capacity?.let { stringResource(R.string.nfc_bytes, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
    Column {
        ControlCard(description = stringResource(R.string.nfc_write_title)) {
            OptionGroup(
                labels = stringArrayResource(R.array.nfc_write_kinds).toList(),
                selectedIndex = state.writeKind.ordinal,
                onSelect = { onSelectWriteKind(WriteKind.entries[it]) },
            )
            // 网址补全后的写法、格式不对、比上次那张标签大：随输入展开、收起；和输入框的间距放在展开的那一块里，收起到最后不跳
            Column {
                key(state.writeKind) {
                    WriteField(
                        kind = state.writeKind,
                        initial = if (state.writeKind == WriteKind.TEXT) state.textInput else state.uriInput,
                        onText = onWriteInput,
                    )
                }
                val target = (draft as? WriteDraft.Ready)?.takeIf { state.writeKind == WriteKind.URI }?.normalized
                val shownTarget = rememberLastNonNull(target)
                AnimatedVisibility(visible = target != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                    Text(
                        stringResource(R.string.nfc_write_uri_target, shownTarget.orEmpty()),
                        style = typography.note,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
                val over = draft is WriteDraft.Ready && capacity != null && draft.sizeBytes > capacity
                val problem = when {
                    draft is WriteDraft.InvalidUri -> stringResource(R.string.nfc_write_invalid_uri)
                    over -> stringResource(R.string.nfc_write_over_capacity)
                    else -> null
                }
                val shownProblem = rememberLastNonNull(problem)
                AnimatedVisibility(visible = problem != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                    Text(shownProblem.orEmpty(), style = typography.note, color = colors.alert, modifier = Modifier.padding(top = 10.dp))
                }
            }
        }
        // 没写成、没能确认时的原因：写完一次后在卡片下面展开（块间距放在展开的那一块里）；读数区那几个字已经说清的不再重复
        val note = state.write?.let { writeNote(it) }
        val shownNote = rememberLastNonNull(note)
        ExpandingBelow(visible = note != null, gap = ToolboxDimens.SectionGapCompact) {
            NoteBar(text = shownNote.orEmpty(), tone = NoteTone.Caution)
        }
    }
}

/** 写入结果要多说一句的情况；读数区那几个字已经说清的为 null。 */
@Composable
private fun writeNote(outcome: WriteOutcome): String? = when (val r = outcome.result) {
    NdefWriteResult.Written -> when (outcome.verified) {
        true -> null
        false -> stringResource(R.string.nfc_write_ok_mismatch)
        null -> stringResource(R.string.nfc_write_ok_unverified)
    }
    is NdefWriteResult.TooLarge -> stringResource(R.string.nfc_write_too_large, r.needed, r.capacity)
    is NdefWriteResult.Failed -> r.reason.takeIf { it.isNotBlank() }
    NdefWriteResult.ReadOnly, NdefWriteResult.NotNdef -> null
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

/** 等卡、没认出、没连上时读数区那几个字已经说清，下面不画东西；认出了但没读成时写原因；读到的卡逐张画。 */
@Composable
private fun TransitSection(transit: TransitOutcome?) {
    val cards = transit?.listedCards()
    if (cards != null) {
        // 只有一个应用时余额在读数区；几个应用时各写各的
        cards.forEach { TransitCardView(it, showBalance = cards.size > 1) }
    } else if (transit is TransitOutcome.Failed) {
        val text = if (transit.gap.cardRecognised()) {
            stringResource(
                R.string.nfc_transit_failed_at,
                schemeName(transit.scheme),
                partName(transit.gap.part, transit.scheme),
                causeText(transit.gap),
            )
        } else {
            stringResource(R.string.nfc_transit_failed_select, schemeName(transit.scheme), causeText(transit.gap))
        }
        NoteBar(text = text, tone = NoteTone.Caution)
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

/** 值短、放得进一格读数卡的特有行；长的（序列号、带日期的时刻）留在字段卡里按行排。 */
private fun TransitFactKey.fitsCell(): Boolean = when (this) {
    TransitFactKey.CITY_CODE, TransitFactKey.LAST_MODE, TransitFactKey.WEEKLY_TRIPS, TransitFactKey.AUTO_TOP_UP, TransitFactKey.BLOCKED -> true
    TransitFactKey.SERIAL_RAW, TransitFactKey.LAST_TAP -> false
}

/** 值是数字或代码（走数字字体）的特有行。 */
private fun TransitFactKey.numericCell(): Boolean = this == TransitFactKey.CITY_CODE || this == TransitFactKey.WEEKLY_TRIPS

/**
 * 一张卡（一个应用）：行头是卡种的字段卡（卡号、有效期这些长的值）、短的特有行排成读数卡、记录卡，没读到的部分在最后写明原因。
 * [showBalance] 为 true 时余额写在字段卡第一行（几个应用时）；只有一个应用时余额在读数区。
 */
@Composable
private fun TransitCardView(card: TransitCard, showBalance: Boolean) {
    val missing = stringResource(R.string.value_missing)
    val fields = card.scheme.fields
    val currency = card.scheme.currency
    // 短的特有行有两格以上才排成读数卡；只有一格时留在字段卡里，不单独占一排
    val cellFacts = card.facts.filter { it.key.fitsCell() }.takeIf { it.size >= 2 }.orEmpty()
    val rows = buildList {
        if (showBalance) {
            val balance = card.balanceMinor?.let { stringResource(R.string.nfc_transit_money, formatMoney(it, currency), unitName(currency)) }
            add(stringResource(R.string.nfc_transit_balance) to (balance ?: missing))
        }
        card.fieldRows().forEach { row ->
            when (row) {
                TransitRow.CardNumber ->
                    add(stringResource(R.string.nfc_key_card_number) to (formatCardNumber(card.cardNumber) ?: missing))
                is TransitRow.Fact -> if (row.fact !in cellFacts) add(factName(row.fact.key) to factText(row.fact))
                TransitRow.Validity -> add(stringResource(R.string.nfc_key_valid) to (validityValue(card) ?: missing))
            }
        }
    }
    FieldCard(title = schemeName(card.scheme), rows = rows)
    ReadingCellRows(cellFacts.map { ReadingCell(factName(it.key), factText(it), numeric = it.key.numericCell()) }, perRow = 2)
    val hasTransactions = TransitField.TRANSACTIONS in fields
    if (hasTransactions && card.transactions.isNotEmpty()) {
        ControlCard(description = stringResource(R.string.nfc_transit_tx_title)) {
            card.transactions.forEachIndexed { index, tx ->
                if (index > 0) Separator()
                TransactionRow(tx, currency)
            }
        }
    }
    // 没读到的部分和原因：每个缺口一句，合成一段
    val gapTexts = buildList {
        card.gaps.filter { it.part != TransitPart.TRANSACTIONS }.forEach {
            add(stringResource(R.string.nfc_transit_gap_field, partName(it.part, card.scheme, card), causeText(it)))
        }
        val txGap = card.gaps.firstOrNull { it.part == TransitPart.TRANSACTIONS }
        if (hasTransactions && txGap != null) {
            add(
                when (card.transactionsNote()) {
                    TransitTxNote.SKIPPED -> stringResource(R.string.nfc_transit_gap_tx_skipped)
                    TransitTxNote.UNREAD ->
                        stringResource(R.string.nfc_transit_gap_field, partName(txGap.part, card.scheme, card), causeText(txGap))
                    TransitTxNote.PARTIAL, null ->
                        stringResource(R.string.nfc_transit_gap_tx, causeText(txGap), card.transactions.size)
                },
            )
        }
    }
    if (gapTexts.isNotEmpty()) NoteBar(text = gapTexts.joinToString(""), tone = NoteTone.Caution)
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

@Preview(name = "读取失败", widthDp = 390, heightDp = 844)
@Composable
private fun NfcReadFailedPreview() = NfcPreviewFrame(NfcUiState(read = ReadOutcome.Failed))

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
        lastCapacity = 137,
    ),
)

@Preview(name = "写入 · 已写入", widthDp = 390, heightDp = 900)
@Composable
private fun NfcWriteDonePreview() = NfcPreviewFrame(
    NfcUiState(
        mode = NfcMode.WRITE,
        textInput = "会议室 3 号门",
        draft = writeDraft(WriteKind.TEXT, "会议室 3 号门"),
        write = WriteOutcome(NdefWriteResult.Written, verified = true),
        lastCapacity = 492,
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

private fun transitPreviewState(transit: TransitOutcome?) = NfcUiState(mode = NfcMode.TRANSIT, transit = transit)

@Preview(name = "交通卡 · 等待贴卡", widthDp = 390, heightDp = 844)
@Composable
private fun NfcTransitWaitingPreview() = NfcPreviewFrame(transitPreviewState(null))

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
 * 一条行程的票价最高位是 1，不显示金额。每张卡都在说明卡里多一行限制。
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
                // 余额文件要认证：余额写「—」，说明卡里那一行照样有；有效期那个文件读不到只是不显示，不算缺口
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
