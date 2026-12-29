package dev.toolbox.feature.nfc

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.WordFit
import dev.toolbox.ui.components.liveDrawWithCache
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.pingPong
import dev.toolbox.ui.theme.rememberLoopProgress
import kotlinx.coroutines.delay

/** 圆环里写什么。 */
internal sealed interface RingContent {
    /** 还没有东西：画中间的圆点。 */
    data object Dot : RingContent

    /** 几个字：没读成、在等什么、做完了什么。 */
    data class Words(val text: String) : RingContent

    /** 标签型号，原样写。 */
    data class Name(val text: String) : RingContent

    /** 一个数，下面跟单位或名称（不用说明时为 null）；[spoken] 是读屏念的整句。 */
    data class Value(val value: String, val caption: String?, val spoken: String) : RingContent
}

/** 底部那个按钮；没事可做时没有。 */
internal class NfcButton(@StringRes val text: Int, val onClick: () -> Unit, val enabled: Boolean = true, val active: Boolean = false)

@Composable
internal fun nfcButton(
    state: NfcUiState,
    content: TagContentState,
    availability: NfcAvailability,
    canEmulate: Boolean,
    actions: NfcActions,
    onOpenManage: () -> Unit,
): NfcButton? {
    val idle = state.busy == null
    return when {
        availability == NfcAvailability.UNSUPPORTED -> null
        availability == NfcAvailability.DISABLED -> NfcButton(R.string.nfc_open_settings, actions.onOpenSettings)
        state.armed != null -> NfcButton(R.string.nfc_cancel, actions.onCancel, enabled = idle, active = true)
        state.mode == NfcMode.WRITE -> NfcButton(R.string.nfc_write_start, actions.onWrite, enabled = idle && content.draft is ContentDraft.Ready)
        state.mode == NfcMode.EMULATE -> if (!canEmulate) {
            null
        } else if (content.emulating) {
            NfcButton(R.string.nfc_content_stop, actions.onToggleEmulation, active = true)
        } else {
            NfcButton(R.string.nfc_content_start, actions.onToggleEmulation, enabled = content.canToggle)
        }
        state.read.offersBankRead -> NfcButton(R.string.nfc_bank_read, actions.onReadBank, enabled = idle)
        (state.read as? ReadOutcome.Tag)?.actions()?.isNotEmpty() == true -> NfcButton(R.string.nfc_manage, onOpenManage, enabled = idle)
        else -> null
    }
}

/** 页面最上面的圆环。等卡、模拟中时轻轻起伏；读到的、做完的写在圆环里。 */
@Composable
internal fun NfcRing(state: NfcUiState, content: TagContentState, availability: NfcAvailability, canEmulate: Boolean) {
    val busy = rememberLastingBusy(state.busy)
    val target = ringContent(state, busy, content, availability, canEmulate)
    val waiting = availability == NfcAvailability.READY &&
        if (state.mode == NfcMode.EMULATE) content.emulating else state.waiting
    RingStage(target, waiting, idleSpoken = stringResource(if (waiting) R.string.nfc_ring_waiting else R.string.nfc_ring_idle))
}

/** 圆环本身，读卡器探测页也用。[waiting] 时轻轻起伏；[idleSpoken] 是只有圆点时读屏念的。 */
@Composable
internal fun RingStage(target: RingContent, waiting: Boolean, idleSpoken: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val kind: Any = if (target is RingContent.Value) RingContent.Value::class else target
    val swap = rememberValueSwap(kind, target, waiting = target == RingContent.Dot)
    val spoken = when (target) {
        RingContent.Dot -> idleSpoken
        is RingContent.Words -> target.text
        is RingContent.Name -> target.text
        is RingContent.Value -> target.spoken
    }
    InstrumentStage(
        containerColor = Category.WIRELESS.color.container,
        modifier = Modifier.clearAndSetSemantics {
            contentDescription = spoken
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        // 停下来时起伏的幅度收回去，不从半路跳回原位
        val strength = rememberPresence(waiting)
        val moving by rememberStructure(strength) { strength.value > 0f }
        val progress = if (waiting || moving) rememberLoopProgress(periodMillis = 1600) else null
        // 等卡时一直在起伏：每帧只重画圆环这一块，不带着整个页面重画
        Spacer(
            Modifier
                .fillMaxSize()
                .liveDrawWithCache {
                    val radius = minOf(RingRadius.toPx(), size.minDimension / 2 / (1f + RING_SWELL) - RingStroke.toPx())
                    val stroke = Stroke(RingStroke.toPx())
                    val dotRadius = DotRadius.toPx()
                    onDrawBehind {
                        val swell = strength.value
                        // 不起伏时不读进度，画一次就停
                        val s = if (swell > 0f && progress != null) 1f + RING_SWELL * swell * pingPong(progress.value) else 1f
                        // 线宽也跟着变粗
                        scale(s) {
                            drawCircle(colors.ink, radius, style = stroke)
                            if (swap.shown == RingContent.Dot) drawCircle(colors.ink, dotRadius, alpha = swap.alpha())
                        }
                    }
                },
        )
        Column(
            Modifier
                .widthIn(max = RingTextWidth)
                .graphicsLayer { alpha = swap.alpha() },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (val shown = swap.shown) {
                RingContent.Dot -> Unit
                is RingContent.Words -> Text(
                    shown.text,
                    style = typography.unitLarge.copy(fontSize = 32.sp).headingLineBreak(),
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                )
                is RingContent.Name -> Text(
                    shown.text,
                    style = typography.readingStepper.headingLineBreak(),
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                    // 长型号要折行，字小一号，免得在圆环里占满
                    autoSize = remember(shown.text) { WordFit(minFontSize = 24.sp, maxFontSize = if (shown.text.length > LONG_NAME) 32.sp else 44.sp) },
                )
                is RingContent.Value -> {
                    NumericText(shown.value, style = typography.readingPanelCompact.copy(fontSize = 68.sp), color = colors.ink, keepLineHeight = true)
                    if (shown.caption != null) Text(shown.caption, style = typography.unitMedium, color = colors.ink)
                }
            }
        }
    }
}

private val RingRadius = 128.dp
private val RingStroke = 6.dp
private val DotRadius = 52.dp
private val RingTextWidth = 212.dp

/** 起伏时最大放大多少。 */
private const val RING_SWELL = 0.06f

/** 型号超过几个字符算长。 */
private const val LONG_NAME = 12

/** 处理得快时不写「读取中」，免得字闪一下就换掉；超过一会儿还没完才写。 */
@Composable
private fun rememberLastingBusy(busy: NfcBusy?): NfcBusy? {
    var lasting by remember { mutableStateOf<NfcBusy?>(null) }
    LaunchedEffect(busy) {
        if (busy != null) delay(LASTING_MILLIS)
        lasting = busy
    }
    return lasting?.takeIf { it == busy }
}

private const val LASTING_MILLIS = 400L

@Composable
private fun ringContent(
    state: NfcUiState,
    busy: NfcBusy?,
    content: TagContentState,
    availability: NfcAvailability,
    canEmulate: Boolean,
): RingContent {
    val armed = state.armed
    val done = state.done
    return when {
        availability == NfcAvailability.UNSUPPORTED -> words(R.string.nfc_status_unsupported)
        availability == NfcAvailability.DISABLED -> words(R.string.nfc_status_disabled)
        state.mode == NfcMode.EMULATE -> when {
            !canEmulate -> words(R.string.nfc_content_status_no_hce)
            content.emulating -> stringResource(R.string.nfc_content_reads).let { caption ->
                RingContent.Value(content.reads.toString(), caption, "$caption ${content.reads}")
            }
            else -> RingContent.Dot
        }
        busy == NfcBusy.READING -> words(R.string.nfc_line_reading)
        busy == NfcBusy.WRITING -> words(R.string.nfc_line_writing)
        armed != null -> words(
            when (armed) {
                TagJob.COPY -> R.string.nfc_line_tap_other
                TagJob.BANK -> R.string.nfc_line_tap_bank
                else -> R.string.nfc_line_tap
            },
        )
        done != null -> words(doneLine(done))
        state.mode == NfcMode.WRITE -> RingContent.Dot
        else -> readContent(state.read)
    }
}

@Composable
private fun words(@StringRes id: Int) = RingContent.Words(stringResource(id))

/** 读到的东西里最要紧的一样。 */
@Composable
private fun readContent(read: ReadOutcome?): RingContent = when (read) {
    null -> RingContent.Dot
    ReadOutcome.Failed -> words(R.string.nfc_line_read_failed)
    is ReadOutcome.Tag -> RingContent.Name(read.facts.typeLabel)
    ReadOutcome.BankFound -> words(R.string.nfc_line_bank)
    is ReadOutcome.Bank -> when (val bank = read.outcome) {
        is BankCardOutcome.Read -> bank.card.panLast4?.let {
            RingContent.Value(it, stringResource(R.string.nfc_bank_last4), stringResource(R.string.nfc_bank_pan_description, it))
        } ?: words(R.string.nfc_line_bank)
        BankCardOutcome.NotCpuCard, BankCardOutcome.NotPaymentCard -> words(R.string.nfc_line_not_bank)
        BankCardOutcome.ConnectFailed, is BankCardOutcome.Failed -> words(R.string.nfc_transit_line_failed)
    }
    is ReadOutcome.Transit -> when (val transit = read.outcome) {
        // 只有一个应用时余额写在这里；几个应用是不是同一个钱包没有定论，只说认出几个，余额各写各的
        is TransitOutcome.Cards -> transit.cards.singleOrNull()?.let { card ->
            val unit = unitName(card.scheme.currency)
            val value = card.balanceMinor?.let { formatMoney(it, card.scheme.currency) }
            RingContent.Value(
                value = value ?: stringResource(R.string.value_missing),
                caption = unit,
                spoken = if (value != null) {
                    stringResource(R.string.nfc_transit_balance) + " $value $unit"
                } else {
                    stringResource(R.string.nfc_transit_balance_missing)
                },
            )
        } ?: RingContent.Words(stringResource(R.string.nfc_transit_line_apps, transit.cards.size))
        is TransitOutcome.Unread, is TransitOutcome.Failed -> words(R.string.nfc_transit_line_failed)
        is TransitOutcome.Interrupted -> words(R.string.nfc_transit_line_lost)
    }
}

/** 做完一件事，圆环里的几个字；写进去但读回来不一致不算写成。 */
@StringRes
private fun doneLine(done: JobOutcome): Int = when (done.problem) {
    null, JobProblem.Unverified -> when (done.job) {
        TagJob.WRITE, TagJob.COPY, TagJob.BANK -> R.string.nfc_line_written
        TagJob.ERASE -> R.string.nfc_line_erased
        TagJob.LOCK -> R.string.nfc_line_locked
        TagJob.SET_PASSWORD -> R.string.nfc_line_password_set
        TagJob.CLEAR_PASSWORD -> R.string.nfc_line_password_cleared
    }
    JobProblem.OtherTag -> R.string.nfc_line_other_tag
    JobProblem.ReadOnly -> R.string.nfc_line_readonly
    is JobProblem.TooLarge -> R.string.nfc_line_too_large
    JobProblem.NotNdef -> R.string.nfc_line_not_ndef
    JobProblem.Mismatch -> R.string.nfc_line_mismatch
    JobProblem.WrongPassword -> R.string.nfc_line_wrong_password
    JobProblem.PasswordUnsupported -> R.string.nfc_line_password_unsupported
    is JobProblem.Failed -> R.string.nfc_line_failed
}

/** 圆环下面要多说一句的情况；圆环里那几个字已经说清时为 null。 */
@Composable
internal fun noteText(state: NfcUiState, content: TagContentState): String? = when {
    // 没能设成前台首选：别的标签模拟应用可能抢答
    state.mode == NfcMode.EMULATE ->
        if (content.emulating && content.preferred == false) stringResource(R.string.nfc_content_status_not_preferred) else null
    state.armed != null -> null
    state.done != null -> when (val problem = state.done.problem) {
        JobProblem.Unverified -> stringResource(R.string.nfc_write_ok_unverified)
        JobProblem.Mismatch -> stringResource(R.string.nfc_write_ok_mismatch)
        JobProblem.OtherTag -> stringResource(R.string.nfc_note_other_tag)
        is JobProblem.TooLarge -> stringResource(R.string.nfc_write_too_large, problem.needed, problem.capacity)
        is JobProblem.Failed -> problem.reason
        else -> null
    }
    state.mode == NfcMode.WRITE -> null
    else -> when (val read = state.read) {
        is ReadOutcome.Transit -> (read.outcome as? TransitOutcome.Failed)?.let { transitFailureText(it) }
        is ReadOutcome.Bank -> bankFailureText(read.outcome)
        is ReadOutcome.Tag -> if (read.facts.ndefIncomplete) stringResource(R.string.nfc_records_incomplete) else null
        else -> null
    }
}
