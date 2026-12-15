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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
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
    val state by vm.state.collectAsStateWithLifecycle()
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
 * 读卡器探测页（无状态）：分类色读数区（只有轮询周期）+ 三格读数 + 线索 + 最近的帧 + 底部主按钮。
 * 用不了、NFC 没开、进不了观察模式都在读数区就地换；用法和限制在说明卡里。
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
        bottomBar = when (support) {
            ProbeSupport.TOO_OLD, ProbeSupport.NO_NFC, ProbeSupport.NO_HCE, ProbeSupport.NO_OBSERVE -> null
            ProbeSupport.DISABLED -> {
                {
                    ToolActionRow(
                        primary = {
                            PrimaryActionButton(stringResource(R.string.readerprobe_open_settings), onOpenSettings, Modifier.fillMaxWidth())
                        },
                    )
                }
            }
            ProbeSupport.READY -> {
                {
                    ToolActionRow(
                        primary = {
                            PrimaryActionButton(
                                text = stringResource(if (state.listening) R.string.readerprobe_stop else R.string.readerprobe_start),
                                onClick = onToggle,
                                modifier = Modifier.fillMaxWidth(),
                                active = state.listening,
                                activeContainerColor = category.container,
                                activeContentColor = colors.ink,
                                enabled = !state.failed,
                            )
                        },
                    )
                }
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
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.readerprobe_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.readerprobe_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.readerprobe_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.readerprobe_info_limit)),
                ),
            )
        },
    ) {
        // 只按种类换：用不了的几种原因、进不了观察模式、读数。周期和帧数变化不触发过渡
        val panel = when {
            !ready -> ProbePanel.UNAVAILABLE
            state.failed -> ProbePanel.FAILED
            else -> ProbePanel.READING
        }
        PanelSwap(target = panel to support, key = { it }) { (shown, shownSupport) ->
            when (shown) {
                ProbePanel.UNAVAILABLE -> UnavailablePanel(shownSupport, sdkInt)
                ProbePanel.FAILED -> FailurePanel(onRetry)
                ProbePanel.READING -> ReadingPanel(state)
            }
        }
        if (!ready) return@ToolScaffold

        val summary = state.summary
        SummaryCards(summary)
        // 线索和帧列表没有内容时不显示，也不放占位的话
        if (summary.hasFrames) CluesCard(summary)
        if (summary.rows.isNotEmpty()) FramesCard(summary)
    }
}

/** 主读数区放什么。 */
private enum class ProbePanel { UNAVAILABLE, FAILED, READING }

/** 这台手机用不了，或 NFC 没开：一句原因。NFC 没开时底部有去设置的按钮。 */
@Composable
private fun UnavailablePanel(support: ProbeSupport, sdkInt: Int) {
    val category = Category.WIRELESS.color
    val text = when (support) {
        ProbeSupport.TOO_OLD -> stringResource(R.string.readerprobe_too_old_text, androidVersionName(sdkInt))
        ProbeSupport.NO_NFC -> stringResource(R.string.readerprobe_unsupported_text)
        ProbeSupport.NO_HCE -> stringResource(R.string.readerprobe_no_hce_text)
        ProbeSupport.NO_OBSERVE -> stringResource(R.string.readerprobe_no_observe_text)
        ProbeSupport.DISABLED, ProbeSupport.READY -> stringResource(R.string.readerprobe_disabled_text)
    }
    InstrumentPanel(containerColor = category.container) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
    }
}

/** 主读数区：只有轮询周期，没算出来时是「—」。在听、停了还是附近没有读卡器，读屏在周期前面念出来。 */
@Composable
private fun ReadingPanel(state: ReaderProbeUiState) {
    val category = Category.WIRELESS.color
    val summary = state.summary
    val status = stringResource(
        when (state.status) {
            ProbeStatus.IDLE -> R.string.readerprobe_status_idle
            ProbeStatus.STOPPED -> R.string.readerprobe_status_stopped
            ProbeStatus.ENTERING -> R.string.readerprobe_status_entering
            ProbeStatus.LISTENING -> R.string.readerprobe_status_listening
            ProbeStatus.NO_READER -> R.string.readerprobe_status_no_reader
            ProbeStatus.FAILED -> R.string.readerprobe_status_failed
        },
    )
    val period = summary.periodMicros?.let(::formatMillis)
    val spokenPeriod = period?.let { stringResource(R.string.readerprobe_period_spoken, it) }
        ?: stringResource(R.string.readerprobe_period_unknown_spoken)
    val description = listOf(status, spokenPeriod).joinToString(stringResource(R.string.readerprobe_sentence_join))
    InstrumentPanel(containerColor = category.container) {
        HeroReading(
            value = period ?: stringResource(R.string.value_missing),
            unit = stringResource(R.string.readerprobe_unit_ms),
            style = ToolboxTheme.typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
    }
}

/** 进不了观察模式：一句原因 + 重试。 */
@Composable
private fun FailurePanel(onRetry: () -> Unit) {
    val category = Category.WIRELESS.color
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text(stringResource(R.string.readerprobe_failed_text), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
        PrimaryActionButton(stringResource(R.string.readerprobe_retry), onRetry, Modifier.fillMaxWidth())
    }
}

/** 在找的卡（下面是每轮的先后）、场强（下面是场一直开着还是一阵一阵地开）、每秒帧数（下面是累计帧数）。 */
@Composable
private fun SummaryCards(summary: ProbeSummary) {
    val missing = stringResource(R.string.value_missing)
    // 说明行没有内容时留一行空白，三格等高，有读数以后版面不跳
    val blank = "\u00A0"
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.readerprobe_types),
            value = summary.types.takeIf { it.isNotEmpty() }?.let(::formatTypes) ?: missing,
            size = ReadingCardSize.Small,
            caption = summary.order?.let(::formatOrder) ?: blank,
        )
        ReadingCard(
            label = stringResource(R.string.readerprobe_gain),
            value = summary.gain?.toString() ?: missing,
            size = ReadingCardSize.Small,
            caption = summary.field?.let {
                stringResource(if (it == FieldMode.PULSED) R.string.readerprobe_field_pulsed else R.string.readerprobe_field_steady)
            } ?: blank,
        )
        ReadingCard(
            label = stringResource(R.string.readerprobe_rate),
            value = if (summary.hasFrames) formatRate(summary.framesPerSecond) else missing,
            size = ReadingCardSize.Small,
            caption = if (summary.hasFrames) stringResource(R.string.readerprobe_frames_count, summary.total) else blank,
        )
    }
}

/** 线索：按收到的帧给几句对照，不带标题。「只是线索」那句在说明卡里。 */
@Composable
private fun CluesCard(summary: ProbeSummary) {
    val text = summary.clues.map { clue ->
        stringResource(
            when (clue) {
                Clue.ONLY_A -> R.string.readerprobe_clue_only_a
                Clue.A_AND_B -> R.string.readerprobe_clue_a_and_b
                Clue.FELICA -> R.string.readerprobe_clue_felica
                Clue.ECP -> R.string.readerprobe_clue_ecp
                Clue.NONE_MATCH -> R.string.readerprobe_clue_none
            },
        )
    }.joinToString("")
    ControlCard {
        Text(text, style = ToolboxTheme.typography.note, color = ToolboxTheme.colors.ink)
    }
}

/** 最近的帧：新的在上，最多 40 行，不带标题。每秒几十帧，行不做动画；整表给读屏一句汇总。 */
@Composable
private fun FramesCard(summary: ProbeSummary) {
    val rows = summary.rows
    val description = stringResource(R.string.readerprobe_frames_description, rows.size, frameTitle(rows.first()))
    ControlCard {
        Column(
            Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = description },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            rows.forEachIndexed { index, row ->
                if (index > 0) RowDivider()
                FrameRowItem(row)
            }
        }
    }
}

/** 行间的 2 dp 底色条。 */
@Composable
private fun RowDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(ToolboxTheme.colors.background),
    )
}

@Composable
private fun FrameRowItem(row: FrameRow) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(frameTitle(row), style = typography.bodyStrong, color = colors.ink, modifier = Modifier.weight(1f))
            row.gapMicros?.let {
                Text(stringResource(R.string.readerprobe_frame_gap, formatMillis(it)), style = typography.numericLabel, color = colors.inkSecondary)
            }
        }
        Text(
            row.hex.ifEmpty { stringResource(R.string.readerprobe_frame_no_data) },
            style = typography.numericCaption,
            color = colors.inkSecondary,
        )
    }
}

/** 一行的标题：「A · REQA」「F · SENSF_REQ · 系统码 FFFF」「场开」；认不出的寻卡帧只写类型。 */
@Composable
private fun frameTitle(row: FrameRow): String {
    val label = row.label
    val name = when (label.name) {
        FrameName.REQA -> stringResource(R.string.readerprobe_frame_reqa)
        FrameName.WUPA -> stringResource(R.string.readerprobe_frame_wupa)
        FrameName.REQB -> stringResource(R.string.readerprobe_frame_reqb)
        FrameName.WUPB -> stringResource(R.string.readerprobe_frame_wupb)
        FrameName.SENSF_REQ -> stringResource(R.string.readerprobe_frame_sensf, formatSystemCode(label.systemCode ?: 0))
        FrameName.ECP -> stringResource(R.string.readerprobe_frame_ecp)
        FrameName.FIELD_ON -> return stringResource(R.string.readerprobe_frame_field_on)
        FrameName.FIELD_OFF -> return stringResource(R.string.readerprobe_frame_field_off)
        FrameName.OTHER -> if (row.type == PollFrame.UNKNOWN) return stringResource(R.string.readerprobe_frame_unknown) else null
    }
    val letter = frameTypeLetter(row.type) ?: return name.orEmpty()
    return if (name == null) letter else stringResource(R.string.readerprobe_frame_typed, letter, name)
}

// ── 预览 ──

@Composable
private fun ReaderProbePreviewFrame(state: ReaderProbeUiState, support: ProbeSupport = ProbeSupport.READY, sdkInt: Int = 35) {
    ToolboxTheme(reducedMotion = true) {
        ReaderProbeScreen(state, support, onBack = {}, onOpenSettings = {}, onToggle = {}, onRetry = {}, sdkInt = sdkInt)
    }
}

private fun hex(s: String) = s.hexToByteArray()

/** 造一段读卡器的轮询：每轮按 [round] 的顺序发帧，帧间隔 [stepMicros]。 */
private fun previewSummary(round: List<Pair<Char, String>>, stepMicros: Long, rounds: Int, gain: Int): ProbeSummary {
    val tracker = PollingTracker()
    var t = 0L
    val frames = ArrayList<PollFrame>()
    repeat(rounds) {
        for ((type, data) in round) {
            frames += PollFrame(type, hex(data), t, gain)
            t += stepMicros
        }
    }
    tracker.add(frames, arrivalNanos = 0L)
    return tracker.snapshot(nowNanos = 0L)
}

@Preview(name = "还没开始", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeIdlePreview() = ReaderProbePreviewFrame(ReaderProbeUiState())

@Preview(name = "监听中 · A + B，周期 152 ms", widthDp = 390, heightDp = 1800)
@Composable
private fun ReaderProbeListeningPreview() = ReaderProbePreviewFrame(
    ReaderProbeUiState(
        listening = true,
        phase = ProbePhase.LISTENING,
        summary = previewSummary(listOf('A' to "26", 'B' to "050000"), stepMicros = 76_000, rounds = 12, gain = 142),
    ),
)

@Preview(name = "带 F 和非标准帧 · 360 dp 大字", widthDp = 360, heightDp = 2400, fontScale = 1.3f)
@Composable
private fun ReaderProbeFelicaPreview() = ReaderProbePreviewFrame(
    ReaderProbeUiState(
        listening = true,
        phase = ProbePhase.LISTENING,
        summary = previewSummary(
            listOf('O' to "", 'A' to "52", 'B' to "050008", 'F' to "0600FFFF0100", 'U' to "6A02C801", 'X' to ""),
            stepMicros = 38_000,
            rounds = 8,
            gain = -1,
        ),
    ),
)

@Preview(name = "NFC 没开", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeDisabledPreview() = ReaderProbePreviewFrame(ReaderProbeUiState(), ProbeSupport.DISABLED)

@Preview(name = "系统太低", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeTooOldPreview() = ReaderProbePreviewFrame(ReaderProbeUiState(), ProbeSupport.TOO_OLD, sdkInt = 34)

@Preview(name = "没能进入观察模式", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeFailedPreview() = ReaderProbePreviewFrame(ReaderProbeUiState(phase = ProbePhase.FAILED))
