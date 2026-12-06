package dev.toolbox.feature.passport

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.NfcReader
import dev.toolbox.core.nfc.apdu.swHex
import dev.toolbox.core.nfc.passport.Dg1
import dev.toolbox.core.nfc.passport.PassportFailure
import dev.toolbox.core.nfc.passport.PassportStage
import dev.toolbox.core.nfc.passport.mrzLines
import dev.toolbox.core.nfc.passport.parseTd3
import dev.toolbox.feature.nfc.FieldCard
import dev.toolbox.feature.nfc.FieldRow
import dev.toolbox.feature.nfc.Separator
import dev.toolbox.feature.nfc.TagRing
import dev.toolbox.feature.nfc.rememberNfcReading
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import java.time.LocalDate

/**
 * 电子护照入口。签名固定，导航图直接调用。
 *
 * 读卡模式只轮询 ISO 14443 A / B、跳过系统的 NDEF 探测，在这一页处于前台时一直开着（没点「开始读取」时贴上来的卡
 * 只提示一句），免得系统把护照交给别的应用。
 */
@Composable
fun PassportRoute(nav: AppNavigator) {
    val vm = appViewModel { PassportViewModel() }
    val state by vm.state.collectAsStateWithLifecycle()
    val reading = rememberNfcReading(wanted = true, techs = NfcReader.TECH_ISO_DEP, skipNdefCheck = true) { tag ->
        vm.onTag(AndroidPassportHandle(tag))
    }
    // NFC 在快捷设置里关掉时只是不再常亮，上膛留着，NFC 打开后照样接着等
    KeepScreenOn((state.armed || state.busy) && reading.availability == NfcAvailability.READY)
    SecureWindow(state.result is PassportOutcome.Read)
    PassportScreen(
        state = state,
        availability = reading.availability,
        onBack = nav::back,
        onOpenSettings = reading.openSettings,
        onNumber = vm::setNumber,
        onBirth = vm::setBirth,
        onExpiry = vm::setExpiry,
        onArm = vm::arm,
        onCancel = vm::cancel,
        onClear = vm::clear,
    )
}

/**
 * [enabled] 时给窗口加 `FLAG_SECURE`（不能截屏、最近任务里不显示内容），变回 false 或离开组合时清掉。
 * 写法同 KeepScreenOn：直接改 Activity 的窗口。预览里没有 Activity，什么也不做。
 */
@Composable
private fun SecureWindow(enabled: Boolean) {
    val window = LocalActivity.current?.window
    DisposableEffect(window, enabled) {
        if (!enabled || window == null) return@DisposableEffect onDispose { }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/** 电子护照页（无状态）：分类色读数区（状态、贴卡圆环、提示）+ 三项输入或结果 + 限制说明 + 底部按钮。 */
@Composable
fun PassportScreen(
    state: PassportUiState,
    availability: NfcAvailability,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onNumber: (String) -> Unit,
    onBirth: (String) -> Unit,
    onExpiry: (String) -> Unit,
    onArm: () -> Unit,
    onCancel: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    // 读完一次时的触感（规则见 PassportUiState.outcomeHaptic）
    TransitionHaptic(state.finished, origin = "passport") { from, to -> if (to > from) state.outcomeHaptic() else null }
    ToolScaffold(
        title = stringResource(R.string.tool_passport),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.passport_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = when (availability) {
            NfcAvailability.UNSUPPORTED -> null
            NfcAvailability.DISABLED -> {
                { ToolActionRow(primary = { PrimaryActionButton(stringResource(R.string.passport_open_settings), onOpenSettings, Modifier.fillMaxWidth()) }) }
            }
            NfcAvailability.READY -> {
                { PassportActionRow(state, onArm, onCancel, onClear) }
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.passport_info_title),
                closeContentDescription = stringResource(R.string.passport_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.passport_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.passport_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.passport_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.passport_info_failure)),
                ),
            )
        },
    ) {
        if (availability != NfcAvailability.READY) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val unsupported = availability == NfcAvailability.UNSUPPORTED
                StatusChip(stringResource(if (unsupported) R.string.passport_status_unsupported else R.string.passport_status_disabled))
                Text(
                    stringResource(if (unsupported) R.string.passport_unsupported_text else R.string.passport_disabled_text),
                    style = typography.bodyStrong,
                    color = colors.ink,
                )
            }
            NoteBar(text = stringResource(R.string.passport_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }

        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusChip(statusText(state))
            TagRing(waiting = state.armed && !state.busy, modifier = Modifier.align(Alignment.CenterHorizontally))
            Text(
                hintText(state),
                style = typography.secondaryButton,
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        ContentSection(state, onNumber, onBirth, onExpiry)
        NoteBar(text = stringResource(R.string.passport_limit), label = stringResource(R.string.ui_note_limit))
    }
}

@Composable
private fun PassportActionRow(state: PassportUiState, onArm: () -> Unit, onCancel: () -> Unit, onClear: () -> Unit) {
    val category = Category.WIRELESS.color
    val active = state.armed || state.busy
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(if (active) R.string.passport_cancel else R.string.passport_start),
                onClick = if (active) onCancel else onArm,
                modifier = Modifier.fillMaxWidth(),
                active = active,
                activeContainerColor = category.container,
                activeContentColor = ToolboxTheme.colors.ink,
                enabled = active || state.input is MrzInputCheck.Ok,
            )
        },
        // 读取中的结果是这一本读到一半的部分，读完会再写回来：读完或停下以后才给清除
        secondary = if (state.result != null && !state.busy) {
            { SecondaryActionButton(stringResource(R.string.passport_clear), onClear) }
        } else {
            null
        },
    )
}

@Composable
private fun statusText(state: PassportUiState): String {
    if (state.busy) {
        return when (state.stage) {
            null, PassportStage.AUTH -> stringResource(R.string.passport_status_auth)
            PassportStage.DG1 -> stringResource(R.string.passport_status_dg1)
            PassportStage.SOD -> stringResource(R.string.passport_status_sod)
            PassportStage.DG2 -> state.percent?.let { stringResource(R.string.passport_status_dg2_percent, it) }
                ?: stringResource(R.string.passport_status_dg2)
        }
    }
    if (state.armed) return stringResource(R.string.passport_status_waiting)
    return stringResource(
        when (val result = state.result) {
            is PassportOutcome.Read -> if (result.complete) R.string.passport_status_done else R.string.passport_status_partial
            is PassportOutcome.Failed, PassportOutcome.ConnectFailed -> R.string.passport_status_failed
            null -> if (state.input is MrzInputCheck.Ok) R.string.passport_status_ready else R.string.passport_status_fill
        },
    )
}

@Composable
private fun hintText(state: PassportUiState): String {
    val result = state.result
    return stringResource(
        when {
            state.busy -> R.string.passport_hint_hold
            state.armed && result is PassportOutcome.Read && result.stopReason == PassportFailure.LOST -> R.string.passport_hint_moved
            state.armed -> R.string.passport_hint_place
            state.unarmedTap -> R.string.passport_hint_unarmed_tap
            result is PassportOutcome.Read && result.complete -> R.string.passport_hint_done
            result != null -> R.string.passport_hint_again
            else -> R.string.passport_hint_fill
        },
    )
}

/** 读数区下面那一块：三项输入（还没有结果时）、资料和核对、或没读成的原因。 */
private enum class ContentKind { INPUT, READ, FAILED }

@Composable
private fun ContentSection(state: PassportUiState, onNumber: (String) -> Unit, onBirth: (String) -> Unit, onExpiry: (String) -> Unit) {
    val result = state.result
    val kind = when (result) {
        null -> ContentKind.INPUT
        is PassportOutcome.Read -> ContentKind.READ
        else -> ContentKind.FAILED
    }
    // 退出的过渡期间 result 已经换了，退出的那一份画最后一次的
    val lastRead = rememberLastNonNull(result as? PassportOutcome.Read)
    val lastFailed = rememberLastNonNull(result?.takeIf { it !is PassportOutcome.Read })
    val swap = ToolboxTheme.motion
    AnimatedContent(targetState = kind, transitionSpec = { swap.contentSwap() }, label = "passport-content") { shown ->
        SwapPane(ToolboxDimens.SectionGapCompact) {
            when (shown) {
                ContentKind.INPUT -> InputCard(state, onNumber, onBirth, onExpiry)
                ContentKind.READ -> lastRead?.let { ReadView(it, reading = state.busy) }
                ContentKind.FAILED -> lastFailed?.let { FailedCard(it) }
            }
        }
    }
}

// ── 三项输入 ──

@Composable
private fun InputCard(state: PassportUiState, onNumber: (String) -> Unit, onBirth: (String) -> Unit, onExpiry: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val editable = !state.busy
    ControlCard(title = stringResource(R.string.passport_input_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            MrzField(
                label = stringResource(R.string.passport_field_number),
                hint = stringResource(R.string.passport_number_hint),
                initial = state.number,
                transformation = NumberInput,
                keyboardType = KeyboardType.Ascii,
                enabled = editable,
                onText = onNumber,
            )
            MrzField(
                label = stringResource(R.string.passport_field_birth),
                hint = stringResource(R.string.passport_date_hint),
                initial = state.birth,
                transformation = DateInput,
                keyboardType = KeyboardType.Number,
                enabled = editable,
                onText = onBirth,
            )
            MrzField(
                label = stringResource(R.string.passport_field_expiry),
                hint = stringResource(R.string.passport_date_hint),
                initial = state.expiry,
                transformation = DateInput,
                keyboardType = KeyboardType.Number,
                enabled = editable,
                onText = onExpiry,
            )
        }
        val input = state.input
        val (line, alert) = when (input) {
            MrzInputCheck.Empty, is MrzInputCheck.Ok -> stringResource(R.string.passport_input_ok) to false
            is MrzInputCheck.Problem -> {
                val field = stringResource(fieldName(input.field))
                when (input.kind) {
                    MrzProblemKind.MISSING -> stringResource(R.string.passport_input_missing, field) to false
                    MrzProblemKind.SHORT -> stringResource(R.string.passport_input_short, field) to true
                    MrzProblemKind.NO_SUCH_DATE -> stringResource(R.string.passport_input_no_such_date, field) to true
                }
            }
        }
        Text(
            line,
            style = typography.note,
            color = if (alert) colors.alert else colors.inkSecondary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/**
 * 一项输入：标题、输入框。输入框的内容只放在 [TextFieldState] 和 ViewModel 的内存里，
 * 不用 rememberTextFieldState（它会进系统保存的页面状态，进程被回收时落盘）。
 */
@Composable
private fun MrzField(
    label: String,
    hint: String,
    initial: String,
    transformation: InputTransformation,
    keyboardType: KeyboardType,
    enabled: Boolean,
    onText: (String) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = remember { TextFieldState(initial) }
    val update by rememberUpdatedState(onText)
    val focus = LocalFocusManager.current
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = typography.bodyStrong, color = colors.ink)
        Box(
            Modifier
                .fillMaxWidth()
                .clip(ToolboxTheme.shapes.card)
                .background(colors.track)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            if (field.text.isEmpty()) {
                Text(hint, style = typography.readingRow, color = colors.inkSecondary)
            }
            BasicTextField(
                state = field,
                enabled = enabled,
                inputTransformation = transformation,
                textStyle = typography.readingRow.copy(color = colors.ink),
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(colors.ink),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    keyboardType = keyboardType,
                    imeAction = ImeAction.Done,
                ),
                onKeyboardAction = { focus.clearFocus() },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = label },
            )
        }
    }
}

/** 护照号码：只留 A–Z、0–9（转大写），最多 9 位。 */
private object NumberInput : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = sanitizeNumber(original)
        if (clean != original) replace(0, length, clean)
    }
}

/** 日期：只留数字，最多 8 位。 */
private object DateInput : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = sanitizeDate(original)
        if (clean != original) replace(0, length, clean)
    }
}

// ── 结果 ──

@Composable
private fun ReadView(outcome: PassportOutcome.Read, reading: Boolean) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val report = outcome.report
    val missing = stringResource(R.string.value_missing)
    val fields = report.dg1.fields
    val rows = if (fields != null) {
        listOf(
            stringResource(R.string.passport_key_name) to formatName(fields.surname, fields.givenNames).ifEmpty { missing },
            stringResource(R.string.passport_key_number) to fields.number.ifEmpty { missing },
            stringResource(R.string.passport_key_type) to fields.documentCode.ifEmpty { missing },
            stringResource(R.string.passport_key_issuer) to fields.issuer.ifEmpty { missing },
            stringResource(R.string.passport_key_nationality) to fields.nationality.ifEmpty { missing },
            stringResource(R.string.passport_key_birth) to (fields.birth?.let(::formatDate) ?: missing),
            stringResource(R.string.passport_key_sex) to stringResource(sexName(fields.sex)),
            stringResource(R.string.passport_key_expiry) to (fields.expiry?.let(::formatDate) ?: missing),
        )
    } else {
        emptyList()
    }
    FieldCard(stringResource(R.string.passport_data_title), rows, top = { PhotoBlock(report.photo, report.dg1) })
    // 还在读时 stoppedAt 只是当前进度，不是停下的地方
    if (!reading) stoppedText(outcome)?.let { text ->
        ControlCard {
            Text(text, style = typography.note, color = colors.ink)
        }
    }
    report.check?.let { CheckCard(it) }
}

/** 资料卡顶上：照片（或照片为什么显示不了）；不是护照格式的机读码，原文也放在这里。 */
@Composable
private fun PhotoBlock(photo: PhotoView, dg1: Dg1) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (photo) {
            is PhotoView.Shown -> Image(
                bitmap = photo.image,
                contentDescription = stringResource(R.string.passport_photo_description),
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .width(120.dp)
                    .clip(ToolboxTheme.shapes.card),
            )
            is PhotoView.Jpeg2000 -> Text(stringResource(R.string.passport_photo_jp2, photo.kilobytes), style = typography.note, color = colors.inkSecondary)
            PhotoView.NotRead -> Text(stringResource(R.string.passport_photo_not_read), style = typography.note, color = colors.inkSecondary)
            PhotoView.Unreadable -> Text(stringResource(R.string.passport_photo_unreadable), style = typography.note, color = colors.inkSecondary)
        }
        if (dg1.fields == null) {
            Separator()
            Text(stringResource(R.string.passport_key_mrz), style = typography.sectionLabel, color = colors.inkSecondary)
            Text(dg1.lines.joinToString("\n"), style = typography.numericCaption, color = colors.ink)
            Text(stringResource(R.string.passport_mrz_note), style = typography.note, color = colors.inkSecondary)
        }
    }
}

/** 停在半路时那一句；整本读完为 null。 */
@Composable
private fun stoppedText(outcome: PassportOutcome.Read): String? {
    val stage = outcome.stoppedAt ?: return null
    val step = stringResource(stageName(stage))
    val sw = outcome.stopSw
    return when (val reason = outcome.stopReason) {
        null -> stringResource(R.string.passport_stopped_cancelled, step)
        PassportFailure.LOST -> stringResource(R.string.passport_stopped_lost, step)
        PassportFailure.REFUSED -> stringResource(R.string.passport_stopped_refused, step, sw?.let(::swHex) ?: stringResource(R.string.value_missing))
        else -> stringResource(R.string.passport_stopped_error, step, reasonText(reason, sw))
    }
}

@Composable
private fun reasonText(reason: PassportFailure, sw: Int?): String = when (reason) {
    PassportFailure.SM_ERROR -> sw?.let { stringResource(R.string.passport_reason_sm_sw, swHex(it)) } ?: stringResource(R.string.passport_reason_sm)
    PassportFailure.REFUSED -> stringResource(R.string.passport_reason_refused, sw?.let(::swHex) ?: stringResource(R.string.value_missing))
    PassportFailure.TOO_LARGE -> stringResource(R.string.passport_reason_too_large)
    else -> stringResource(R.string.passport_reason_bad_data)
}

@Composable
private fun CheckCard(check: PassportCheck) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val rows = listOf(
        stringResource(R.string.passport_check_text) to hashText(check.text),
        stringResource(R.string.passport_check_photo) to hashText(check.photo),
        stringResource(R.string.passport_check_signature) to when (val s = check.signature) {
            // 算法名「SHA256withRSA」只在 with 前面可断，不从字母中间折开；原名留着给验签用
            is SignatureRow.Valid -> stringResource(R.string.passport_signature_valid, s.algorithm.replace("with", "\u200Bwith"))
            SignatureRow.Invalid -> stringResource(R.string.passport_signature_invalid)
            SignatureRow.Unsupported -> stringResource(R.string.passport_signature_unsupported)
            SignatureRow.Unreadable -> stringResource(R.string.passport_signature_unreadable)
            SignatureRow.NotRead -> stringResource(R.string.passport_not_read)
        },
        stringResource(R.string.passport_check_signer) to (
            check.signer?.let { signer ->
                signer.notAfter?.let { stringResource(R.string.passport_signer_value, signer.subject, formatDate(it)) } ?: signer.subject
            } ?: missing
            ),
        stringResource(R.string.passport_check_root) to stringResource(R.string.passport_root_value),
        stringResource(R.string.passport_check_clone) to stringResource(R.string.passport_clone_value),
    )
    ControlCard(title = stringResource(R.string.passport_check_title)) {
        rows.forEachIndexed { index, (label, value) ->
            if (index > 0) Separator()
            FieldRow(label, value)
        }
        Separator()
        Text(
            stringResource(
                when (check.verdict()) {
                    Verdict.PASSED -> R.string.passport_verdict_passed
                    Verdict.FAILED -> R.string.passport_verdict_failed
                    Verdict.INCOMPLETE -> R.string.passport_verdict_incomplete
                },
            ),
            style = typography.bodyStrong,
            color = colors.ink,
        )
    }
}

@Composable
private fun hashText(row: HashRow): String = stringResource(
    when (row) {
        HashRow.MATCH -> R.string.passport_match
        HashRow.MISMATCH -> R.string.passport_mismatch
        HashRow.UNKNOWN -> R.string.passport_hash_unknown
        HashRow.UNCHECKED -> R.string.passport_hash_unchecked
        HashRow.NOT_READ -> R.string.passport_not_read
    },
)

@Composable
private fun FailedCard(outcome: PassportOutcome) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val text = when (outcome) {
        PassportOutcome.ConnectFailed -> stringResource(R.string.passport_failed_connect)
        is PassportOutcome.Failed -> when (outcome.reason) {
            PassportFailure.NO_ISODEP -> stringResource(R.string.passport_failed_no_isodep)
            PassportFailure.NOT_PASSPORT -> stringResource(R.string.passport_failed_not_passport, outcome.sw?.let(::swHex) ?: stringResource(R.string.value_missing))
            PassportFailure.BAC_REJECTED -> {
                val base = stringResource(R.string.passport_failed_bac)
                if (outcome.paceAdvertised) base + stringResource(R.string.passport_failed_pace) else base
            }
            PassportFailure.LOST -> stringResource(R.string.passport_failed_lost)
            else -> stringResource(R.string.passport_failed_other, reasonText(outcome.reason, outcome.sw))
        }
        is PassportOutcome.Read -> ""
    }
    ControlCard(title = stringResource(R.string.passport_failed_title)) {
        Text(text, style = typography.note, color = colors.ink)
    }
}

// ── 预览 ──

@Composable
private fun PassportPreviewFrame(state: PassportUiState, availability: NfcAvailability = NfcAvailability.READY) {
    ToolboxTheme(reducedMotion = true) {
        PassportScreen(
            state, availability,
            onBack = {}, onOpenSettings = {}, onNumber = {}, onBirth = {}, onExpiry = {}, onArm = {}, onCancel = {}, onClear = {},
        )
    }
}

/** ICAO 9303 的样本机读码。 */
private const val PREVIEW_MRZ = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<" + "L898902C36UTO7408122F1204159ZE184226B<<<<<10"

private val previewDg1 = Dg1(PREVIEW_MRZ, mrzLines(PREVIEW_MRZ), parseTd3(PREVIEW_MRZ, LocalDate.of(2026, 12, 5)))

private val previewCheck = PassportCheck(
    text = HashRow.MATCH,
    photo = HashRow.MATCH,
    signature = SignatureRow.Valid("SHA256withRSA"),
    signer = DocSigner("CN=Document Signer, O=Utopia, C=UTO", LocalDate.of(2030, 1, 1), null),
)

@Preview(name = "填写中", widthDp = 390, heightDp = 1000)
@Composable
private fun PassportFillingPreview() = PassportPreviewFrame(PassportUiState(number = "L898902C", birth = "196908", expiry = "19940623"))

@Preview(name = "读照片 42%", widthDp = 390, heightDp = 1100)
@Composable
private fun PassportReadingPhotoPreview() = PassportPreviewFrame(
    PassportUiState(
        number = "L898902C", birth = "19690806", expiry = "19940623",
        armed = true, busy = true, stage = PassportStage.DG2, percent = 42,
        result = PassportOutcome.Read(PassportReport(previewDg1, PhotoView.NotRead), stoppedAt = PassportStage.DG2),
    ),
)

@Preview(name = "读完 · JPEG 2000", widthDp = 390, heightDp = 1500)
@Composable
private fun PassportDonePreview() = PassportPreviewFrame(
    PassportUiState(
        number = "L898902C", birth = "19690806", expiry = "19940623",
        result = PassportOutcome.Read(PassportReport(previewDg1, PhotoView.Jpeg2000(18), previewCheck)),
    ),
)

@Preview(name = "认证没通过", widthDp = 390, heightDp = 900)
@Composable
private fun PassportBacRejectedPreview() = PassportPreviewFrame(
    PassportUiState(
        number = "L898902C", birth = "19690806", expiry = "19940623",
        result = PassportOutcome.Failed(PassportFailure.BAC_REJECTED, 0x6300, paceAdvertised = true),
    ),
)

@Preview(name = "没读完 · 360 dp 大字", widthDp = 360, heightDp = 1700, fontScale = 1.3f)
@Composable
private fun PassportPartialLargePreview() = PassportPreviewFrame(
    PassportUiState(
        number = "L898902C", birth = "19690806", expiry = "19940623",
        armed = true,
        result = PassportOutcome.Read(
            PassportReport(
                previewDg1,
                PhotoView.NotRead,
                previewCheck.copy(photo = HashRow.NOT_READ, signature = SignatureRow.Unsupported),
            ),
            stoppedAt = PassportStage.DG2,
            stopReason = PassportFailure.LOST,
        ),
    ),
)

@Preview(name = "NFC 没开", widthDp = 390, heightDp = 844)
@Composable
private fun PassportDisabledPreview() = PassportPreviewFrame(PassportUiState(), NfcAvailability.DISABLED)
