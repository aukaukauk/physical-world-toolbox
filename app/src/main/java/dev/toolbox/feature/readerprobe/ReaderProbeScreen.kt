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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import dev.toolbox.feature.nfc.Separator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.StatusChip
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
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }
    LaunchedEffect(support) {
        if (support != ProbeSupport.READY) vm.onUnavailable()
    }

    // 除了「在前台」以外的条件；生命周期回调里用它判断回到前台时要不要重新进入
    val wantWhenResumed = settled && !leaving && state.listening && support == ProbeSupport.READY
    val currentWantWhenResumed by rememberUpdatedState(wantWhenResumed)
    val want = resumed && wantWhenResumed
    DisposableEffect(hce, want) {
        if (hce != null && want) vm.engage(hce)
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
 * 读卡器探测页（无状态）：分类色读数区（状态、周期、每轮顺序和场）+ 三格读数 + 线索 + 最近的帧 + 提醒和限制 + 底部主按钮。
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
    val typography = ToolboxTheme.typography
    val ready = support == ProbeSupport.READY
    ToggleHaptic(state.active && ready, origin = "readerprobe")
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
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.readerprobe_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.readerprobe_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.readerprobe_info_failure)),
                ),
            )
        },
    ) {
        if (!ready) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val (chip, text) = when (support) {
                    ProbeSupport.TOO_OLD -> R.string.readerprobe_status_too_old to R.string.readerprobe_too_old_text
                    ProbeSupport.NO_NFC -> R.string.readerprobe_status_unsupported to R.string.readerprobe_unsupported_text
                    ProbeSupport.NO_HCE -> R.string.readerprobe_status_no_hce to R.string.readerprobe_no_hce_text
                    ProbeSupport.NO_OBSERVE -> R.string.readerprobe_status_no_observe to R.string.readerprobe_no_observe_text
                    else -> R.string.readerprobe_status_disabled to R.string.readerprobe_disabled_text
                }
                StatusChip(stringResource(chip))
                Text(
                    if (support == ProbeSupport.TOO_OLD) stringResource(text, androidVersionName(sdkInt)) else stringResource(text),
                    style = typography.bodyStrong,
                    color = colors.ink,
                )
            }
            NoteBar(text = stringResource(R.string.readerprobe_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }

        PanelSwap(target = state.failed, key = { it }) { failed ->
            if (failed) FailurePanel(onRetry) else ReadingPanel(state)
        }

        val summary = state.summary
        val missing = stringResource(R.string.value_missing)
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.readerprobe_types),
                summary.types.takeIf { it.isNotEmpty() }?.let(::formatTypes) ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
                numeric = false,
            )
            ReadingCard(stringResource(R.string.readerprobe_gain), summary.gain?.toString() ?: missing, size = ReadingCardSize.Small)
            ReadingCard(
                stringResource(R.string.readerprobe_rate),
                if (summary.hasFrames) formatRate(summary.framesPerSecond) else missing,
                size = ReadingCardSize.Small,
            )
        }

        CluesCard(summary)
        FramesCard(summary)
        NoteBar(text = stringResource(R.string.readerprobe_caution), label = stringResource(R.string.ui_note_caution), tone = NoteTone.Caution)
        NoteBar(text = stringResource(R.string.readerprobe_limit), label = stringResource(R.string.ui_note_limit))
    }
}

/** 主读数区：状态、轮询周期、一行「每轮顺序 · 场」。整块给读屏一句话。 */
@Composable
private fun ReadingPanel(state: ReaderProbeUiState) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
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
    val order = summary.order?.let { stringResource(R.string.readerprobe_order, formatOrder(it)) }
    val field = summary.field?.let {
        stringResource(if (it == FieldMode.PULSED) R.string.readerprobe_field_pulsed else R.string.readerprobe_field_steady)
    }
    val periodLabel = stringResource(R.string.readerprobe_period)
    val line = listOfNotNull(periodLabel, order, field).joinToString(" · ")
    val spokenPeriod = period?.let { stringResource(R.string.readerprobe_period_spoken, it) }
        ?: stringResource(R.string.readerprobe_period_unknown_spoken)
    val description = listOfNotNull(status, spokenPeriod, order, field).joinToString(stringResource(R.string.readerprobe_sentence_join))
    InstrumentPanel(
        containerColor = category.container,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusChip(status)
        HeroReading(
            value = period ?: stringResource(R.string.value_missing),
            unit = stringResource(R.string.readerprobe_unit_ms),
            style = typography.readingPanelCompact,
        )
        Text(line, style = typography.bodyStrong, color = category.onContainerSecondary)
    }
}

/** 进不了观察模式：状态、一句原因 + 重试。 */
@Composable
private fun FailurePanel(onRetry: () -> Unit) {
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        StatusChip(stringResource(R.string.readerprobe_status_failed))
        Text(
            stringResource(R.string.readerprobe_failed_text),
            style = typography.cardTitle,
            color = colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(stringResource(R.string.readerprobe_retry), onRetry, Modifier.fillMaxWidth())
    }
}

/** 「线索」：按规则给几句话，固定以「只是线索」收尾；还没有帧时教人怎么贴。 */
@Composable
private fun CluesCard(summary: ProbeSummary) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val text = if (!summary.hasFrames) {
        stringResource(R.string.readerprobe_clues_waiting)
    } else {
        val sentences = summary.clues.map { clue ->
            stringResource(
                when (clue) {
                    Clue.ONLY_A -> R.string.readerprobe_clue_only_a
                    Clue.A_AND_B -> R.string.readerprobe_clue_a_and_b
                    Clue.FELICA -> R.string.readerprobe_clue_felica
                    Clue.ECP -> R.string.readerprobe_clue_ecp
                    Clue.NONE_MATCH -> R.string.readerprobe_clue_none
                },
            )
        } + stringResource(R.string.readerprobe_clue_tail)
        sentences.joinToString("")
    }
    ControlCard(title = stringResource(R.string.readerprobe_clues_title)) {
        Text(text, style = typography.note, color = if (summary.hasFrames) colors.ink else colors.inkSecondary)
    }
}

/** 「最近的帧」：新的在上，最多 40 行。每秒几十帧，行不做动画；整表给读屏一句汇总。 */
@Composable
private fun FramesCard(summary: ProbeSummary) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val trailing: (@Composable () -> Unit)? = if (!summary.hasFrames) {
        null
    } else {
        { Text(stringResource(R.string.readerprobe_frames_count, summary.total), style = typography.label, color = colors.inkSecondary) }
    }
    ControlCard(title = stringResource(R.string.readerprobe_frames_title), trailing = trailing) {
        val rows = summary.rows
        if (rows.isEmpty()) {
            Text(stringResource(R.string.readerprobe_frames_empty), style = typography.note, color = colors.inkSecondary)
            return@ControlCard
        }
        val description = stringResource(R.string.readerprobe_frames_description, rows.size, frameTitle(rows.first()))
        Column(
            Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = description },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            rows.forEachIndexed { index, row ->
                if (index > 0) Separator()
                FrameRowItem(row)
            }
        }
    }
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

@Preview(name = "还没开始", widthDp = 390, heightDp = 1100)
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

@Preview(name = "系统太低", widthDp = 390, heightDp = 844)
@Composable
private fun ReaderProbeTooOldPreview() = ReaderProbePreviewFrame(ReaderProbeUiState(), ProbeSupport.TOO_OLD, sdkInt = 34)

@Preview(name = "没能进入观察模式", widthDp = 390, heightDp = 1100)
@Composable
private fun ReaderProbeFailedPreview() = ReaderProbePreviewFrame(ReaderProbeUiState(phase = ProbePhase.FAILED))
