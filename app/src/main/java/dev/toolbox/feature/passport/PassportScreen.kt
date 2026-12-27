package dev.toolbox.feature.passport

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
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
import dev.toolbox.feature.nfc.TagRing
import dev.toolbox.feature.nfc.rememberNfcReading
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.ExpandingBelow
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
import dev.toolbox.ui.components.SecondaryActionButton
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

/**
 * 电子护照页（无状态）：分类色读数区（等护照时是贴卡圆环，读照片时是进度，读到以后是护照号码，没读成是一句原因）
 * + 三项输入或读到的资料和核对 + 底部按钮。用法和限制在说明卡里。
 */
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
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.passport_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.passport_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.passport_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.passport_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.passport_info_limit)),
                ),
            )
        },
    ) {
        val result = state.result
        // 只按种类换：进度的百分比、换了一本证件不触发过渡
        val panel = when {
            availability == NfcAvailability.UNSUPPORTED -> PassportPanel.UNSUPPORTED
            availability == NfcAvailability.DISABLED -> PassportPanel.DISABLED
            state.busy -> if (state.stage == PassportStage.DG2 && state.percent != null) PassportPanel.PROGRESS else PassportPanel.RING
            // 没点开始就贴了卡：说一句，点了开始或改了三项就换回去
            state.unarmedTap -> PassportPanel.UNARMED_TAP
            result is PassportOutcome.Read -> PassportPanel.READ
            result != null -> PassportPanel.FAILED
            else -> PassportPanel.RING
        }
        // 退出的过渡期间 result 已经换了，退出的那一份画最后一次的
        val lastRead = rememberLastNonNull(result as? PassportOutcome.Read)
        val lastFailed = rememberLastNonNull(result?.takeIf { it !is PassportOutcome.Read })
        PanelSwap(target = panel, key = { it }) { shown ->
            when (shown) {
                PassportPanel.UNSUPPORTED -> MessagePanel(stringResource(R.string.passport_unsupported_text))
                PassportPanel.DISABLED -> MessagePanel(stringResource(R.string.passport_disabled_text))
                PassportPanel.RING -> RingPanel(state)
                PassportPanel.PROGRESS -> ProgressPanel(state)
                PassportPanel.UNARMED_TAP -> MessagePanel(stringResource(R.string.passport_unarmed_tap), announce = true)
                PassportPanel.READ -> lastRead?.let { NumberPanel(it, statusText(state)) }
                PassportPanel.FAILED -> lastFailed?.let { MessagePanel(failedText(it), announce = true) }
            }
        }
        if (availability != NfcAvailability.READY) return@ToolScaffold

        // 读到文字以后下面换成资料；没读到（还没读、没读成）时是三项输入，没读成可以直接改了再读
        val swap = ToolboxTheme.motion
        AnimatedContent(targetState = result is PassportOutcome.Read, transitionSpec = { swap.contentSwap() }, label = "passport-content") { shown ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                if (shown) {
                    lastRead?.let { ReadView(it, reading = state.busy) }
                } else {
                    InputCard(state, onNumber, onBirth, onExpiry)
                }
            }
        }
    }
}

/** 主读数区放什么。 */
private enum class PassportPanel { UNSUPPORTED, DISABLED, RING, PROGRESS, UNARMED_TAP, READ, FAILED }

/** 圆环、进度和护照号码至少占这么高，读数区在几种内容之间不变矮。 */
private val PanelContentHeight = 120.dp

/** 一句话：本机没有 NFC、NFC 没开、没点开始就贴了卡，或没读成的原因。[announce] 为真时出现、换掉都让读屏念出来。 */
@Composable
private fun MessagePanel(text: String, announce: Boolean = false) {
    val category = Category.WIRELESS.color
    InstrumentPanel(containerColor = category.container) {
        Text(
            text,
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        )
    }
}

/** 贴卡圆环：在等护照时起伏，没开始、正在认证和读文字时静止。进行到哪一步只给读屏。 */
@Composable
private fun RingPanel(state: PassportUiState) {
    val category = Category.WIRELESS.color
    val status = statusText(state)
    InstrumentPanel(containerColor = category.container) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = PanelContentHeight)
                .semantics { contentDescription = status },
            contentAlignment = Alignment.Center,
        ) {
            TagRing(waiting = state.armed && !state.busy)
        }
    }
}

/** 读照片的进度。照片最大，要读十来秒。 */
@Composable
private fun ProgressPanel(state: PassportUiState) {
    val category = Category.WIRELESS.color
    val status = statusText(state)
    InstrumentPanel(containerColor = category.container) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = PanelContentHeight),
            contentAlignment = Alignment.CenterStart,
        ) {
            HeroReading(
                value = state.percent?.toString() ?: stringResource(R.string.value_missing),
                unit = stringResource(R.string.unit_percent),
                style = ToolboxTheme.typography.readingPanelCompact,
                modifier = Modifier.clearAndSetSemantics { contentDescription = status },
            )
        }
    }
}

/** 读到了：护照号码。机读码不是护照格式、拆不出号码时是「—」。 */
@Composable
private fun NumberPanel(outcome: PassportOutcome.Read, status: String) {
    val category = Category.WIRELESS.color
    val number = outcome.report.dg1.fields?.number?.takeIf { it.isNotEmpty() }
    val description = if (number != null) stringResource(R.string.passport_number_description, status, number) else status
    InstrumentPanel(containerColor = category.container) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = PanelContentHeight),
            contentAlignment = Alignment.CenterStart,
        ) {
            HeroReading(
                value = number ?: stringResource(R.string.value_missing),
                unit = null,
                style = ToolboxTheme.typography.readingPanelCompact,
                modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            )
        }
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

// ── 三项输入 ──

/** 三项输入，不带标题。日期没写满或不存在时，下面展开一句。 */
@Composable
private fun InputCard(state: PassportUiState, onNumber: (String) -> Unit, onBirth: (String) -> Unit, onExpiry: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val editable = !state.busy
    val input = state.input
    val warning = when {
        input is MrzInputCheck.Problem && input.kind == MrzProblemKind.SHORT ->
            stringResource(R.string.passport_input_short, stringResource(fieldName(input.field)))
        input is MrzInputCheck.Problem && input.kind == MrzProblemKind.NO_SUCH_DATE ->
            stringResource(R.string.passport_input_no_such_date, stringResource(fieldName(input.field)))
        else -> null
    }
    // 收起的过程中画的是最后一次的那句
    val shownWarning = rememberLastNonNull(warning)
    ControlCard {
        Column {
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
            ExpandingBelow(visible = warning != null, gap = 12.dp) {
                Text(
                    shownWarning.orEmpty(),
                    style = typography.note,
                    color = colors.alert,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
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

/** 读到的资料：姓名和照片、两排读数格、停在半路的原因、核对。 */
@Composable
private fun ReadView(outcome: PassportOutcome.Read, reading: Boolean) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val report = outcome.report
    val missing = stringResource(R.string.value_missing)
    val fields = report.dg1.fields
    IdentityCard(report.photo, report.dg1)
    if (fields != null) {
        ReadingCardRow {
            ReadingCard(stringResource(R.string.passport_key_issuer), fields.issuer.ifEmpty { missing }, size = ReadingCardSize.Small)
            ReadingCard(stringResource(R.string.passport_key_nationality), fields.nationality.ifEmpty { missing }, size = ReadingCardSize.Small)
            ReadingCard(stringResource(R.string.passport_key_sex), stringResource(sexName(fields.sex)), size = ReadingCardSize.Small, numeric = false)
        }
        ReadingCardRow {
            ReadingCard(stringResource(R.string.passport_key_birth), fields.birth?.let(::formatDate) ?: missing, size = ReadingCardSize.Small)
            ReadingCard(stringResource(R.string.passport_key_expiry), fields.expiry?.let(::formatDate) ?: missing, size = ReadingCardSize.Small)
        }
    }
    // 还在读时 stoppedAt 只是当前进度，不是停下的地方
    if (!reading) stoppedText(outcome)?.let { text ->
        ControlCard {
            Text(text, style = typography.note, color = colors.ink)
        }
    }
    report.check?.let { CheckCards(it) }
}

/**
 * 照片在左，姓名（机读码的拼写）在右；照片显示不了时在姓名下面写一句原因。
 * 不是护照格式的机读码拆不出姓名，放原文。
 */
@Composable
private fun IdentityCard(photo: PhotoView, dg1: Dg1) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val fields = dg1.fields
    ControlCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (photo is PhotoView.Shown) {
                Image(
                    bitmap = photo.image,
                    contentDescription = stringResource(R.string.passport_photo_description),
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .width(96.dp)
                        .clip(ToolboxTheme.shapes.card),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (fields != null) {
                    Text(
                        formatName(fields.surname, fields.givenNames).ifEmpty { stringResource(R.string.value_missing) },
                        style = typography.cardTitle,
                        color = colors.ink,
                    )
                } else {
                    Text(dg1.lines.joinToString("\n"), style = typography.numericCaption, color = colors.ink)
                }
                val note = when (photo) {
                    is PhotoView.Shown -> null
                    is PhotoView.Jpeg2000 -> stringResource(R.string.passport_photo_jp2, photo.kilobytes)
                    PhotoView.NotRead -> stringResource(R.string.passport_photo_not_read)
                    PhotoView.Unreadable -> stringResource(R.string.passport_photo_unreadable)
                }
                if (note != null) Text(note, style = typography.label, color = colors.inkSecondary)
            }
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

/** 核对：文字、照片的哈希和签名各一格，下面是签发证书；有不一致或签名无效时多一句。 */
@Composable
private fun CheckCards(check: PassportCheck) {
    val signature = check.signature
    ReadingCardRow {
        ReadingCard(stringResource(R.string.passport_check_text), hashText(check.text), size = ReadingCardSize.Small, numeric = false)
        ReadingCard(stringResource(R.string.passport_check_photo), hashText(check.photo), size = ReadingCardSize.Small, numeric = false)
        ReadingCard(
            label = stringResource(R.string.passport_check_signature),
            value = stringResource(
                when (signature) {
                    is SignatureRow.Valid -> R.string.passport_signature_valid
                    SignatureRow.Invalid -> R.string.passport_signature_invalid
                    SignatureRow.Unsupported -> R.string.passport_signature_unsupported
                    SignatureRow.Unreadable -> R.string.passport_signature_unreadable
                    SignatureRow.NotRead -> R.string.passport_not_read
                },
            ),
            size = ReadingCardSize.Small,
            numeric = false,
            // 算法名「SHA256withRSA」只在 with 前面可断，不从字母中间折开
            caption = (signature as? SignatureRow.Valid)?.algorithm?.takeIf { it.isNotEmpty() }?.replace("with", "\u200Bwith"),
        )
    }
    check.signer?.let { signer ->
        ReadingCard(
            label = stringResource(R.string.passport_check_signer),
            value = signer.subject,
            modifier = Modifier.fillMaxWidth(),
            size = ReadingCardSize.Compact,
            numeric = false,
            caption = signer.notAfter?.let { stringResource(R.string.passport_signer_expiry, formatDate(it)) },
        )
    }
    if (check.verdict() == Verdict.FAILED) {
        ControlCard {
            Text(
                stringResource(R.string.passport_verdict_failed),
                style = ToolboxTheme.typography.note,
                color = ToolboxTheme.colors.ink,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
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

/** 没读成的原因，放在读数区里。 */
@Composable
private fun failedText(outcome: PassportOutcome): String = when (outcome) {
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

@Preview(name = "等待护照", widthDp = 390, heightDp = 1000)
@Composable
private fun PassportWaitingPreview() = PassportPreviewFrame(
    PassportUiState(number = "L898902C3", birth = "19740812", expiry = "20120415", armed = true),
)

@Preview(name = "读照片 42%", widthDp = 390, heightDp = 1100)
@Composable
private fun PassportReadingPhotoPreview() = PassportPreviewFrame(
    PassportUiState(
        number = "L898902C", birth = "19690806", expiry = "19940623",
        armed = true, busy = true, stage = PassportStage.DG2, percent = 42,
        result = PassportOutcome.Read(PassportReport(previewDg1, PhotoView.NotRead), stoppedAt = PassportStage.DG2),
    ),
)

@Preview(name = "读完 · JPEG 2000", widthDp = 390, heightDp = 1100)
@Composable
private fun PassportDonePreview() = PassportPreviewFrame(
    PassportUiState(
        number = "L898902C", birth = "19690806", expiry = "19940623",
        result = PassportOutcome.Read(PassportReport(previewDg1, PhotoView.Jpeg2000(18), previewCheck)),
    ),
)

@Preview(name = "认证没通过", widthDp = 390, heightDp = 1000)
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
