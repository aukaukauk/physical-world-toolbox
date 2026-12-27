package dev.toolbox.feature.nfc

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.NfcReader
import dev.toolbox.core.nfc.hce.HceController
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.pingPong
import dev.toolbox.ui.theme.rememberLoopProgress
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled

/**
 * NFC 入口。签名固定，导航图直接调用。
 *
 * 读取、写入时开读卡模式（见 [rememberNfcReading]）；模拟时必须关掉它，改由 [EmulationEffects] 让手机应答。
 */
@Composable
fun NfcRoute(nav: AppNavigator) {
    val vm = appViewModel { NfcViewModel(it.hce) }
    val state by vm.state.collectAsStateWithLifecycle()
    val content by vm.contentState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = LocalActivity.current
    val hce = remember(activity) { activity?.let(::HceController) }
    val nfc = rememberNfcReading(
        wanted = state.readerWanted,
        techs = NfcReader.TECH_ALL,
        skipNdefCheck = false,
        round = state.round,
    ) { tag -> vm.onTag(AndroidTagHandle(tag)) }
    val canEmulate = hce?.supportsHce == true
    EmulationEffects(vm, hce, emulating = content.emulating && canEmulate && nfc.availability == NfcAvailability.READY)

    val clipLabel = stringResource(R.string.tool_nfc)
    val actions = remember(vm, nfc, context, clipLabel, nav) {
        NfcActions(
            onBack = nav::back,
            onOpenSettings = nfc.openSettings,
            onSelectMode = vm::selectMode,
            onReadBank = vm::armBankRead,
            onManage = vm::armManage,
            onCancel = vm::cancel,
            onOpenUri = { openUri(context, it) },
            onCopy = { context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(clipLabel, it)) },
            onSelectKind = vm::selectKind,
            onInput = vm::setInput,
            onWrite = vm::armWrite,
            onToggleEmulation = vm::toggleEmulation,
        )
    }
    NfcScreen(state, content, nfc.availability, canEmulate, actions)
}

/** 交给能打开它的应用；没有这样的应用时什么也不发生。 */
private fun openUri(context: Context, uri: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()))
    } catch (_: ActivityNotFoundException) {
        // 没有应用能打开这种网址
    }
}

/**
 * 点了开始模拟以后，只在页面处于前台、转场走完、NFC 已开时应答：进入时把内容交给服务、设成前台首选；
 * 暂停时在生命周期回调里同步撤掉（等重组再撤就晚了），回到前台再设一次。
 */
@Composable
private fun EmulationEffects(vm: NfcViewModel, hce: HceController?, emulating: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()

    // 除了「在前台」以外的条件；生命周期回调里用它判断回到前台时要不要重新应答
    val wantWhenResumed = settled && !leaving && emulating
    val currentWantWhenResumed by rememberUpdatedState(wantWhenResumed)
    val want = resumed && wantWhenResumed
    val currentWant by rememberUpdatedState(want)
    // 回到前台时生命周期回调已经接上，下一帧 want 由假变真换键：这时旧那次的撤销不能跑，否则会撤了再接一轮。
    // 只有 want 真的变假才撤；离开页面由下面按 hce 的那次兜底。
    DisposableEffect(hce, want) {
        if (hce != null && want) vm.engage(hce)
        onDispose { if (!currentWant) vm.release() }
    }
    DisposableEffect(hce) {
        onDispose { vm.release() }
    }
    DisposableEffect(lifecycle, hce) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> vm.release()
                Lifecycle.Event.ON_RESUME -> if (hce != null && currentWantWhenResumed) vm.engage(hce)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

/** 页面上的操作。 */
class NfcActions(
    val onBack: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onSelectMode: (NfcMode) -> Unit = {},
    val onReadBank: () -> Unit = {},
    val onManage: (TagJob, ByteArray) -> Unit = { _, _ -> },
    val onCancel: () -> Unit = {},
    val onOpenUri: (String) -> Unit = {},
    val onCopy: (String) -> Unit = {},
    val onSelectKind: (ContentKind) -> Unit = {},
    val onInput: (ContentInput, String) -> Unit = { _, _ -> },
    val onWrite: () -> Unit = {},
    val onToggleEmulation: () -> Unit = {},
)

/**
 * NFC 页面（无状态）：最上面是贴卡圆环，读到的东西就写在圆环里；下面是页签和各自的内容。
 * 底部按钮只在有事可做时出现，一次一个。
 */
@Composable
fun NfcScreen(
    state: NfcUiState,
    content: TagContentState,
    availability: NfcAvailability,
    canEmulate: Boolean,
    actions: NfcActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showManage by rememberSaveable { mutableStateOf(false) }
    val accent = Category.WIRELESS.color.container
    val ready = availability == NfcAvailability.READY
    TransitionHaptic(state.finished, origin = "nfc") { from, to -> if (to > from) state.haptic else null }
    ToggleHaptic(content.emulating, origin = "nfc-emulate")
    TransitionHaptic(content.reads, origin = "nfc-emulate", kind = ::readHaptic)
    KeepScreenOn(ready && content.emulating)
    val tag = state.read as? ReadOutcome.Tag
    ToolScaffold(
        title = stringResource(R.string.tool_nfc),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.nfc_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = nfcButton(state, content, availability, canEmulate, actions, onOpenManage = { showManage = true })?.let { button ->
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(button.text),
                            onClick = button.onClick,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = button.enabled,
                            active = button.active,
                            activeContainerColor = accent,
                            activeContentColor = ToolboxTheme.colors.ink,
                        )
                    },
                )
            }
        },
        overlay = {
            ManageSheet(visible = showManage && tag != null, tag = rememberLastNonNull(tag), actions = actions, onDismiss = { showManage = false })
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = accent,
                title = stringResource(R.string.nfc_info_title),
                closeContentDescription = stringResource(R.string.nfc_close_info),
                rows = nfcInfoRows(state.read),
            )
        },
    ) {
        Column {
            NfcRing(state, content, availability, canEmulate)
            val note = if (ready) noteText(state, content) else null
            val shownNote = rememberLastNonNull(note)
            ExpandingBelow(visible = note != null, gap = ToolboxDimens.SectionGapCompact) {
                NoteBar(text = shownNote.orEmpty(), tone = NoteTone.Caution)
            }
        }
        if (!ready) return@ToolScaffold

        SegmentedToggle(
            labels = stringArrayResource(R.array.nfc_modes).toList(),
            selectedIndex = state.mode.ordinal,
            onSelect = { actions.onSelectMode(NfcMode.entries[it]) },
        )
        // 写入和模拟共用一张内容卡：在这两个页签之间切换时它留在原处
        val pane = when {
            state.mode == NfcMode.READ -> NfcPane.Read(state.read)
            state.mode == NfcMode.EMULATE && !canEmulate -> NfcPane.Read(null)
            else -> NfcPane.Content(content, state.lastCapacity.takeIf { state.mode == NfcMode.WRITE })
        }
        PanelSwap(target = pane, key = { it.kind }, label = "nfc-pane") { shown ->
            when (shown) {
                is NfcPane.Read -> ReadSection(shown.read)
                is NfcPane.Content -> ContentCard(shown.content, shown.capacity, actions)
            }
        }
    }
}

/** 页签下面放的东西。 */
private sealed interface NfcPane {
    val kind: Any

    data class Read(val read: ReadOutcome?) : NfcPane {
        // 换了一种卡才过渡；没有要列的东西时都算「空着」
        override val kind: Any
            get() = when {
                read is ReadOutcome.Tag -> "tag"
                read is ReadOutcome.Transit && read.outcome.listedCards() != null -> "transit"
                read is ReadOutcome.Bank && read.outcome is BankCardOutcome.Read -> "bank"
                else -> "none"
            }
    }

    data class Content(val content: TagContentState, val capacity: Int?) : NfcPane {
        override val kind: Any get() = "content"
    }
}

/** 说明卡的各行。这次读到的交通卡有必须写明的限制时（八达通的固定差值、账户制的卡……），按卡种接在最后。 */
@Composable
private fun nfcInfoRows(read: ReadOutcome?): List<InfoSheetRow> = buildList {
    add(InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.nfc_info_does)))
    add(InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.nfc_info_usage)))
    add(InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.nfc_info_range)))
    add(InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.nfc_info_caution)))
    add(InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.nfc_info_failure)))
    add(InfoSheetRow(stringResource(R.string.nfc_info_transit_title), stringResource(R.string.nfc_transit_known)))
    add(InfoSheetRow(stringResource(R.string.nfc_line_bank), stringResource(R.string.nfc_bank_info)))
    add(InfoSheetRow(stringResource(R.string.nfc_info_chip_title), stringResource(R.string.nfc_chip_info_limit)))
    val cards = (read as? ReadOutcome.Transit)?.outcome?.listedCards().orEmpty()
    cards.filter { it.notices.isNotEmpty() }.distinctBy { it.scheme }.forEach { card ->
        add(InfoSheetRow(schemeName(card.scheme), card.notices.map { noticeText(it) }.joinToString("")))
    }
}

/** 贴卡圆环：等标签时轻轻起伏（「减少动态效果」时静止），只画图形，读屏忽略。证件页用的小圆环。 */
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
