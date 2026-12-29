package dev.toolbox.feature.readerprobe

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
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
import dev.toolbox.core.nfc.hce.HceController
import dev.toolbox.core.nfc.hce.PollFrame
import dev.toolbox.feature.nfc.RingContent
import dev.toolbox.feature.nfc.RingStage
import dev.toolbox.feature.nfc.RowsCard
import dev.toolbox.feature.nfc.ValueRow
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled

/**
 * 读卡器探测入口。签名固定，导航图直接调用。
 *
 * 这一页不开读卡模式。进页面不自动开始（观察模式期间钱包刷不了）；点了开始以后，只在页面处于前台、转场走完、
 * NFC 已开时进入观察模式：设首选、开观察模式、只听不轮询。暂停时在生命周期回调里同步退出（等重组再退就晚了），
 * 回到前台再进一次。
 */
@Composable
fun ReaderProbeRoute(nav: AppNavigator) {
    val vm = appViewModel { ReaderProbeViewModel(it.hce) }
    val live = vm.state.collectAsStateWithLifecycle()
    // 帧数每收一批都变，页面只看收没收到过：读数没变就不用跟着重排
    val state by rememberStructure(live) {
        val latest = live.value
        latest.copy(summary = latest.summary.copy(total = latest.summary.total.coerceAtMost(1)))
    }
    val context = LocalContext.current
    val activity = LocalActivity.current
    val hce = remember(activity) { activity?.let(::HceController) }
    // 第一帧就是真实状态，不支持的机器不会先闪一下「还没开始」
    var support by remember(hce) { mutableStateOf(currentSupport(hce)) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()

    LaunchedEffect(hce, resumed) {
        support = currentSupport(hce)
    }
    // 快捷设置里开关 NFC 不一定让页面暂停，所以也听系统广播
    DisposableEffect(hce, context) {
        if (hce == null) return@DisposableEffect onDispose { }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                support = currentSupport(hce)
            }
        }
        // 这个广播由 NFC 服务的进程发出，不是系统进程：不导出的接收器收不到。它是受保护的系统广播，别的应用发不了
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }
    LaunchedEffect(support) {
        if (support != ProbeSupport.READY) vm.onUnavailable()
    }

    // 进入只走这一条路：回到前台时 want 由假变真再进。退出在 onDispose 里，由真变假时退一次，
    // 由假变真时 release 什么也不做（暂停时已经退了），不会刚设首选又撤掉
    val want = resumed && settled && !leaving && state.listening && support == ProbeSupport.READY
    DisposableEffect(hce, want) {
        if (hce != null && want) vm.engage(hce)
        onDispose { vm.release() }
    }
    // 暂停时必须同步退出，等重组再退就晚了；回到前台不在这里进，交给上面
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) vm.release()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    ReaderProbeScreen(
        state = state,
        support = support,
        onBack = nav::back,
        onOpenSettings = {
            val intent = hce?.settingsIntent() ?: Intent(Settings.ACTION_WIRELESS_SETTINGS)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                context.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        },
        onToggle = vm::toggle,
        onRetry = vm::retry,
    )
}

private fun currentSupport(hce: HceController?): ProbeSupport {
    val nfc = hce?.availability() ?: NfcAvailability.UNSUPPORTED
    return probeSupport(
        sdkInt = Build.VERSION.SDK_INT,
        hasNfc = nfc != NfcAvailability.UNSUPPORTED,
        hasHce = hce?.supportsHce == true,
        nfcOn = nfc == NfcAvailability.READY,
        observeSupported = { hce?.observeSupported() == true },
    )
}

/**
 * 读卡器探测页（无状态）：和 NFC 页同一个圆环，在找的卡写在圆环里；下面是可能的种类、一轮多久、场强，再下面是收到的每一种帧。
 * 用不了、NFC 没开、没能开始都写在圆环里，原因在圆环下面一行。
 *
 * @param sdkInt 只用在「系统太低」那句话里。
 */
@Composable
fun ReaderProbeScreen(
    state: ReaderProbeUiState,
    support: ProbeSupport,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggle: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    sdkInt: Int = Build.VERSION.SDK_INT,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val ready = support == ProbeSupport.READY
    // 按「点了开始」而不是「真的在观察模式里」：暂停再回来时后者会假→真一次，用户没点却振一下
    ToggleHaptic(state.listening && ready, origin = "readerprobe")
    KeepScreenOn(state.listening && ready)
    ToolScaffold(
        title = stringResource(R.string.tool_reader_probe),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.readerprobe_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!ready && support != ProbeSupport.DISABLED) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(
                                when {
                                    !ready -> R.string.readerprobe_open_settings
                                    state.failed -> R.string.readerprobe_retry
                                    state.listening -> R.string.readerprobe_stop
                                    else -> R.string.readerprobe_start
                                },
                            ),
                            onClick = when {
                                !ready -> onOpenSettings
                                state.failed -> onRetry
                                else -> onToggle
                            },
                            modifier = Modifier.fillMaxWidth(),
                            active = ready && state.listening,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                        )
                    },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.readerprobe_info_title),
                closeContentDescription = stringResource(R.string.readerprobe_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.readerprobe_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.readerprobe_info_usage)),
                    InfoSheetRow(stringResource(R.string.readerprobe_guess), stringResource(R.string.readerprobe_info_guess)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.readerprobe_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.readerprobe_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.readerprobe_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.readerprobe_info_limit)),
                ),
            )
        },
    ) {
        Column {
            RingStage(
                target = ringContent(state, support),
                // 读卡器拿开以后上一次的读数还留着，圆环照样起伏：还在听
                waiting = ready && state.listening && (!state.summary.hasFrames || state.summary.quiet),
                idleSpoken = stringResource(statusName(state.status)),
            )
            val note = noteText(state, support, sdkInt)
            val shownNote = rememberLastNonNull(note)
            ExpandingBelow(visible = note != null, gap = ToolboxDimens.SectionGapCompact) {
                NoteBar(text = shownNote.orEmpty(), tone = NoteTone.Caution)
            }
        }
        if (!ready) return@ToolScaffold

        PanelSwap(target = state.takeIf { it.summary.hasFrames }, key = { it != null }, label = "readerprobe") { shown ->
            if (shown != null) ProbeCards(shown)
        }
    }
}

/** 圆环里写什么：用不了或没能开始时是几个字，收到帧以后是在找的卡，其余时候是圆点。 */
@Composable
private fun ringContent(state: ReaderProbeUiState, support: ProbeSupport): RingContent {
    val types = state.summary.types
    return when {
        support != ProbeSupport.READY -> RingContent.Words(
            stringResource(
                when (support) {
                    ProbeSupport.TOO_OLD -> R.string.readerprobe_line_too_old
                    ProbeSupport.NO_NFC -> R.string.nfc_status_unsupported
                    ProbeSupport.NO_HCE, ProbeSupport.NO_OBSERVE -> R.string.readerprobe_line_unsupported
                    ProbeSupport.DISABLED, ProbeSupport.READY -> R.string.nfc_status_disabled
                },
            ),
        )
        state.failed -> RingContent.Words(stringResource(R.string.readerprobe_line_failed))
        types.isNotEmpty() -> RingContent.Value(
            value = formatTypes(types),
            caption = null,
            spoken = stringResource(R.string.readerprobe_types) + " " + types.joinToString(" "),
        )
        // 只收到场开关时还说不上在找什么，圆点留着
        state.summary.kinds.isNotEmpty() -> RingContent.Words(stringResource(R.string.readerprobe_line_unknown))
        else -> RingContent.Dot
    }
}

/** 圆环下面要多说一句的情况；圆环里那几个字已经说清时为 null。 */
@Composable
private fun noteText(state: ReaderProbeUiState, support: ProbeSupport, sdkInt: Int): String? = when (support) {
    ProbeSupport.TOO_OLD -> stringResource(R.string.readerprobe_too_old_text, androidVersionName(sdkInt))
    ProbeSupport.NO_HCE -> stringResource(R.string.readerprobe_no_hce_text)
    ProbeSupport.NO_OBSERVE -> stringResource(R.string.readerprobe_no_observe_text)
    ProbeSupport.NO_NFC, ProbeSupport.DISABLED -> null
    ProbeSupport.READY -> if (state.failed) stringResource(R.string.readerprobe_failed_text) else null
}

@StringRes
private fun statusName(status: ProbeStatus): Int = when (status) {
    ProbeStatus.IDLE -> R.string.readerprobe_status_idle
    ProbeStatus.STOPPED -> R.string.readerprobe_status_stopped
    ProbeStatus.ENTERING -> R.string.readerprobe_status_entering
    ProbeStatus.LISTENING -> R.string.readerprobe_status_listening
    ProbeStatus.NO_READER -> R.string.readerprobe_status_no_reader
    ProbeStatus.FAILED -> R.string.readerprobe_line_failed
}

/** 读数一张，收到的帧一张。 */
@Composable
private fun ProbeCards(state: ReaderProbeUiState) {
    val summary = state.summary
    // 还在听、帧还不够算时先空着，不闪一下「—」。占位的空格和等会儿出现的字一样高（汉字用全角空格），卡片不会跳
    val counting = state.listening && !summary.quiet
    val missing = stringResource(R.string.value_missing)
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
        RowsCard {
            ValueRow(stringResource(R.string.readerprobe_guess), summary.guess?.let { stringResource(guessName(it)) } ?: if (counting) "\u3000" else missing)
            ValueRow(
                stringResource(R.string.readerprobe_period),
                summary.periodMicros?.let { stringResource(R.string.readerprobe_period_value, formatMillis(it)) } ?: if (counting) "\u00A0" else missing,
            )
            // 有的芯片不报场强，那就没有这一行
            summary.gain?.let { ValueRow(stringResource(R.string.readerprobe_gain), it.toString()) }
        }
        if (summary.kinds.isNotEmpty()) {
            RowsCard(description = stringResource(R.string.readerprobe_frames_description)) {
                summary.kinds.forEach { FrameKindRow(it) }
            }
        }
    }
}

@StringRes
private fun guessName(guess: ReaderGuess): Int = when (guess) {
    ReaderGuess.ACCESS -> R.string.readerprobe_guess_access
    ReaderGuess.PAYMENT -> R.string.readerprobe_guess_payment
    ReaderGuess.UNIVERSAL -> R.string.readerprobe_guess_universal
}

/** 一种帧：名称在左，数据在右；数据长了换行。 */
@Composable
private fun FrameKindRow(frame: FrameKind) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(frameTitle(frame), style = typography.bodyStrong, color = colors.ink, modifier = Modifier.alignByBaseline())
        Text(
            frame.hex,
            style = typography.numericLabel,
            color = colors.inkSecondary,
            textAlign = TextAlign.End,
            modifier = Modifier
                .weight(1f)
                .alignByBaseline(),
        )
    }
}

/** 「A · REQA」「F · 系统码 FFFF」「苹果 ECP」；认不出的寻卡帧只写类型。 */
@Composable
private fun frameTitle(frame: FrameKind): String {
    val name = when (frame.label.name) {
        FrameName.REQA -> stringResource(R.string.readerprobe_frame_reqa)
        FrameName.WUPA -> stringResource(R.string.readerprobe_frame_wupa)
        FrameName.REQB -> stringResource(R.string.readerprobe_frame_reqb)
        FrameName.WUPB -> stringResource(R.string.readerprobe_frame_wupb)
        FrameName.SENSF_REQ -> stringResource(R.string.readerprobe_frame_sensf, formatSystemCode(frame.label.systemCode ?: 0))
        FrameName.ECP -> return stringResource(R.string.readerprobe_frame_ecp)
        else -> return if (frame.type == PollFrame.UNKNOWN) stringResource(R.string.readerprobe_frame_unknown) else frame.type.toString()
    }
    return stringResource(R.string.readerprobe_frame_typed, frame.type.toString(), name)
}

// ── 预览 ──

@Composable
private fun ReaderProbePreviewFrame(state: ReaderProbeUiState, support: ProbeSupport = ProbeSupport.READY, sdkInt: Int = 35) {
    ToolboxTheme(reducedMotion = true) {
        ReaderProbeScreen(state, support, onBack = {}, onOpenSettings = {}, onToggle = {}, onRetry = {}, sdkInt = sdkInt)
    }
}

/** 造一段读卡器的轮询：每轮按 [round] 的顺序发帧，帧间隔 [stepMicros]。 */
private fun listeningTo(round: List<Pair<Char, String>>, stepMicros: Long, rounds: Int = 12, gain: Int = 142): ReaderProbeUiState {
    val tracker = PollingTracker()
    val frames = List(rounds) { round }.flatten().mapIndexed { i, (type, data) -> PollFrame(type, data.hexToByteArray(), i * stepMicros, gain) }
    tracker.add(frames, arrivalNanos = 0L)
    return ReaderProbeUiState(listening = true, phase = ProbePhase.LISTENING, summary = tracker.snapshot(nowNanos = 0L))
}

@Preview(name = "还没开始", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeIdlePreview() = ReaderProbePreviewFrame(ReaderProbeUiState())

@Preview(name = "在听，附近没有读卡器", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeWaitingPreview() = ReaderProbePreviewFrame(ReaderProbeUiState(listening = true, phase = ProbePhase.LISTENING))

@Preview(name = "刷卡机", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbePaymentPreview() = ReaderProbePreviewFrame(listeningTo(listOf('A' to "26", 'B' to "050000"), stepMicros = 76_000))

@Preview(name = "刚收到第一帧", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeFirstFramePreview() = ReaderProbePreviewFrame(listeningTo(listOf('A' to "26"), stepMicros = 76_000, rounds = 1))

private val universalRound = listOf('O' to "", 'A' to "52", 'B' to "050008", 'F' to "0600FFFF0100", 'U' to "6A02C801", 'X' to "")

@Preview(name = "通用读卡器", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeUniversalPreview() = ReaderProbePreviewFrame(listeningTo(universalRound, stepMicros = 38_000, rounds = 8))

@Preview(name = "通用读卡器，不报场强 · 360 dp 大字", widthDp = 360, heightDp = 1200, fontScale = 1.3f)
@Composable
private fun ReaderProbeNarrowPreview() = ReaderProbePreviewFrame(listeningTo(universalRound, stepMicros = 38_000, rounds = 8, gain = -1))

@Preview(name = "NFC 没开", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeDisabledPreview() = ReaderProbePreviewFrame(ReaderProbeUiState(), ProbeSupport.DISABLED)

@Preview(name = "系统太低", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeTooOldPreview() = ReaderProbePreviewFrame(ReaderProbeUiState(), ProbeSupport.TOO_OLD, sdkInt = 34)

@Preview(name = "没能开始", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeFailedPreview() = ReaderProbePreviewFrame(ReaderProbeUiState(phase = ProbePhase.FAILED))
