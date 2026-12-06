package dev.toolbox.feature.tagemu

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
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
import androidx.compose.ui.graphics.SolidColor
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
import dev.toolbox.feature.nfc.TagRing
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled

/**
 * 标签模拟入口。签名固定，导航图直接调用。
 *
 * 这一页不开读卡模式（读卡模式会关掉卡模拟）。点了开始以后，只在页面处于前台、转场走完、NFC 已开时应答：
 * 进入时把内容交给服务、设成前台首选；暂停时在生命周期回调里同步撤掉（等重组再撤就晚了），回到前台再设一次。
 */
@Composable
fun TagEmuRoute(nav: AppNavigator) {
    val vm = appViewModel { TagEmuViewModel(it.hce) }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = LocalActivity.current
    val hce = remember(activity) { activity?.let(::HceController) }
    // 第一帧就是真实状态，没有 NFC 的机器不会先闪一下「还没开始」
    var nfc by remember(hce) { mutableStateOf(hce?.availability() ?: NfcAvailability.UNSUPPORTED) }
    val availability = emuAvailability(nfc, hce?.supportsHce == true)

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()

    LaunchedEffect(hce, resumed) {
        nfc = hce?.availability() ?: NfcAvailability.UNSUPPORTED
    }
    // 快捷设置里开关 NFC 不一定让页面暂停，所以也听系统广播
    DisposableEffect(hce, context) {
        if (hce == null) return@DisposableEffect onDispose { }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                nfc = hce.availability()
            }
        }
        // 这个广播由 NFC 服务的进程发出，不是系统进程：不导出的接收器收不到。它是受保护的系统广播，别的应用发不了
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }

    // 除了「在前台」以外的条件；生命周期回调里用它判断回到前台时要不要重新应答
    val wantWhenResumed = settled && !leaving && state.emulating && availability == EmuAvailability.READY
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

    TagEmuScreen(
        state = state,
        availability = availability,
        onBack = nav::back,
        onOpenSettings = {
            val intent = hce?.settingsIntent() ?: Intent(Settings.ACTION_WIRELESS_SETTINGS)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                context.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        },
        onSelectKind = vm::selectKind,
        onInput = vm::setInput,
        onSecurity = vm::setSecurity,
        onToggle = vm::toggle,
    )
}

/** 标签模拟页（无状态）：分类色读数区（状态、贴卡圆环、提示）+ 三格读数 + 内容卡片 + 限制说明 + 底部主按钮。 */
@Composable
fun TagEmuScreen(
    state: TagEmuUiState,
    availability: EmuAvailability,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onSelectKind: (EmuKind) -> Unit,
    onInput: (EmuInput, String) -> Unit,
    onSecurity: (WifiSecurity) -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val ready = availability == EmuAvailability.READY
    // 触感跟着用户自己的开关走；NFC 在快捷设置里关掉时只是不再常亮
    ToggleHaptic(state.emulating, origin = "tagemu")
    TransitionHaptic(state.reads, origin = "tagemu", kind = ::readHaptic)
    KeepScreenOn(state.emulating && ready)
    ToolScaffold(
        title = stringResource(R.string.tool_tag_emulator),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.tagemu_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = when (availability) {
            EmuAvailability.NO_NFC, EmuAvailability.NO_HCE -> null
            EmuAvailability.DISABLED -> {
                { ToolActionRow(primary = { PrimaryActionButton(stringResource(R.string.tagemu_open_settings), onOpenSettings, Modifier.fillMaxWidth()) }) }
            }
            EmuAvailability.READY -> {
                {
                    ToolActionRow(
                        primary = {
                            PrimaryActionButton(
                                text = stringResource(if (state.emulating) R.string.tagemu_stop else R.string.tagemu_start),
                                onClick = onToggle,
                                modifier = Modifier.fillMaxWidth(),
                                active = state.emulating,
                                activeContainerColor = category.container,
                                activeContentColor = colors.ink,
                                enabled = state.canToggle,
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
                title = stringResource(R.string.tagemu_info_title),
                closeContentDescription = stringResource(R.string.tagemu_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.tagemu_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.tagemu_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.tagemu_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.tagemu_info_failure)),
                ),
            )
        },
    ) {
        if (!ready) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val (chip, text) = when (availability) {
                    EmuAvailability.NO_NFC -> R.string.tagemu_status_unsupported to R.string.tagemu_unsupported_text
                    EmuAvailability.NO_HCE -> R.string.tagemu_status_no_hce to R.string.tagemu_no_hce_text
                    else -> R.string.tagemu_status_disabled to R.string.tagemu_disabled_text
                }
                StatusChip(stringResource(chip))
                Text(stringResource(text), style = typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.tagemu_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }

        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusChip(
                stringResource(
                    when {
                        !state.emulating -> R.string.tagemu_status_idle
                        state.preferred == false -> R.string.tagemu_status_not_preferred
                        else -> R.string.tagemu_status_emulating
                    },
                ),
            )
            TagRing(waiting = state.emulating, modifier = Modifier.align(Alignment.CenterHorizontally))
            Text(
                stringResource(if (state.emulating) R.string.tagemu_hint_emulating else R.string.tagemu_hint_idle),
                style = typography.secondaryButton,
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        val missing = stringResource(R.string.value_missing)
        val kinds = stringArrayResource(R.array.tagemu_kinds)
        val draft = state.draft
        ReadingCardRow {
            ReadingCard(stringResource(R.string.tagemu_reads), state.reads.toString(), dark = true, size = ReadingCardSize.Small)
            ReadingCard(
                stringResource(R.string.tagemu_size),
                if (draft is EmuDraft.Ready) stringResource(R.string.tagemu_bytes, draft.sizeBytes) else missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(stringResource(R.string.tagemu_type), kinds[state.kind.ordinal], size = ReadingCardSize.Small, numeric = false)
        }

        ContentCard(state, kinds.toList(), onSelectKind, onInput, onSecurity)
        NoteBar(text = stringResource(R.string.tagemu_limit), label = stringResource(R.string.ui_note_limit))
        // 选了「无密码」时发出去的密码是空的，不提醒
        if (state.kind == EmuKind.WIFI && state.inputs.security == WifiSecurity.WPA2) {
            NoteBar(text = stringResource(R.string.tagemu_wifi_caution), label = stringResource(R.string.ui_note_caution), tone = NoteTone.Caution)
        }
    }
}

/** 「要模拟的内容」：种类、对应的输入框、一行校验结果。 */
@Composable
private fun ContentCard(
    state: TagEmuUiState,
    kinds: List<String>,
    onSelectKind: (EmuKind) -> Unit,
    onInput: (EmuInput, String) -> Unit,
    onSecurity: (WifiSecurity) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val inputs = state.inputs
    ControlCard(title = stringResource(R.string.tagemu_content_title)) {
        OptionGroup(
            labels = kinds,
            selectedIndex = state.kind.ordinal,
            onSelect = { onSelectKind(EmuKind.entries[it]) },
            modifier = Modifier.fillMaxWidth(),
        )
        // 换种类时整组输入框重建，各自从 ViewModel 里的值开始
        key(state.kind) {
            when (state.kind) {
                EmuKind.URI -> EmuField(
                    label = stringResource(R.string.tagemu_field_uri),
                    hint = stringResource(R.string.tagemu_field_uri_hint),
                    initial = inputs.uri,
                    keyboardType = KeyboardType.Uri,
                    onText = { onInput(EmuInput.URI, it) },
                )
                EmuKind.TEXT -> EmuField(
                    label = stringResource(R.string.tagemu_field_text),
                    hint = stringResource(R.string.tagemu_field_text_hint),
                    initial = inputs.text,
                    keyboardType = KeyboardType.Text,
                    multiLine = true,
                    autoCorrect = true,
                    onText = { onInput(EmuInput.TEXT, it) },
                )
                EmuKind.WIFI -> {
                    EmuField(
                        label = stringResource(R.string.tagemu_field_ssid),
                        hint = stringResource(R.string.tagemu_field_ssid_hint),
                        initial = inputs.ssid,
                        keyboardType = KeyboardType.Text,
                        onText = { onInput(EmuInput.SSID, it) },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.tagemu_field_security), style = typography.label, color = colors.inkSecondary)
                        OptionGroup(
                            labels = stringArrayResource(R.array.tagemu_security).toList(),
                            selectedIndex = inputs.security.ordinal,
                            onSelect = { onSecurity(WifiSecurity.entries[it]) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (inputs.security == WifiSecurity.WPA2) {
                        EmuField(
                            label = stringResource(R.string.tagemu_field_password),
                            hint = stringResource(R.string.tagemu_field_password_hint),
                            initial = inputs.password,
                            keyboardType = KeyboardType.Password,
                            secret = true,
                            onText = { onInput(EmuInput.PASSWORD, it) },
                        )
                    }
                    Text(stringResource(R.string.tagemu_wifi_wpa3), style = typography.note, color = colors.inkSecondary)
                }
                EmuKind.CONTACT -> {
                    EmuField(
                        label = stringResource(R.string.tagemu_field_name),
                        hint = stringResource(R.string.tagemu_field_name_hint),
                        initial = inputs.name,
                        keyboardType = KeyboardType.Text,
                        onText = { onInput(EmuInput.NAME, it) },
                    )
                    EmuField(
                        label = stringResource(R.string.tagemu_field_phone),
                        hint = stringResource(R.string.tagemu_field_contact_hint),
                        initial = inputs.phone,
                        keyboardType = KeyboardType.Phone,
                        onText = { onInput(EmuInput.PHONE, it) },
                    )
                    EmuField(
                        label = stringResource(R.string.tagemu_field_email),
                        hint = stringResource(R.string.tagemu_field_contact_hint),
                        initial = inputs.email,
                        keyboardType = KeyboardType.Email,
                        onText = { onInput(EmuInput.EMAIL, it) },
                    )
                }
            }
        }
        val draft = state.draft
        Text(
            draftText(draft, state.emulating),
            style = typography.note,
            color = if (draft is EmuDraft.Invalid) colors.alert else colors.inkSecondary,
        )
    }
}

/** 校验那一行。模拟中不再写「可以开始」，只说要发出多少字节。 */
@Composable
private fun draftText(draft: EmuDraft, emulating: Boolean): String = when (draft) {
    EmuDraft.Empty -> stringResource(R.string.tagemu_draft_empty)
    is EmuDraft.Ready -> draft.summary?.let { stringResource(R.string.tagemu_draft_uri, it) }
        ?: stringResource(if (emulating) R.string.tagemu_draft_sending else R.string.tagemu_draft_ready, draft.sizeBytes)
    is EmuDraft.Invalid -> stringResource(
        when (draft.problem) {
            EmuProblem.BAD_URI -> R.string.tagemu_problem_bad_uri
            EmuProblem.SSID_MISSING -> R.string.tagemu_problem_ssid_missing
            EmuProblem.SSID_TOO_LONG -> R.string.tagemu_problem_ssid_too_long
            EmuProblem.PASSWORD_LENGTH -> R.string.tagemu_problem_password_length
            EmuProblem.PASSWORD_CHARS -> R.string.tagemu_problem_password_chars
            EmuProblem.NAME_MISSING -> R.string.tagemu_problem_name_missing
            EmuProblem.CONTACT_MISSING -> R.string.tagemu_problem_contact_missing
            EmuProblem.TOO_LARGE -> R.string.tagemu_problem_too_large
        },
    )
}

/**
 * 一个输入框：标题在上、浅灰底、自绘占位字。值经 [onText] 推给 ViewModel。
 *
 * [secret] 为真时（Wi-Fi 密码）输入框的内容不进页面保存状态：系统回收进程时不落盘，回来是空的。
 */
@Composable
private fun EmuField(
    label: String,
    hint: String,
    initial: String,
    keyboardType: KeyboardType,
    onText: (String) -> Unit,
    secret: Boolean = false,
    multiLine: Boolean = false,
    autoCorrect: Boolean = false,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = if (secret) remember { TextFieldState(initial) } else rememberTextFieldState(initial)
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
                Text(hint, style = typography.cardTitle, color = colors.inkSecondary)
            }
            BasicTextField(
                state = field,
                textStyle = typography.cardTitle.copy(color = colors.ink),
                lineLimits = if (multiLine) TextFieldLineLimits.MultiLine(maxHeightInLines = 6) else TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(colors.ink),
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = autoCorrect,
                    keyboardType = keyboardType,
                    imeAction = if (multiLine) ImeAction.Default else ImeAction.Done,
                ),
                onKeyboardAction = if (multiLine) null else KeyboardActionHandler { focus.clearFocus() },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = label },
            )
        }
    }
}

// ── 预览 ──

@Composable
private fun TagEmuPreviewFrame(state: TagEmuUiState, availability: EmuAvailability = EmuAvailability.READY) {
    ToolboxTheme(reducedMotion = true) {
        TagEmuScreen(state, availability, onBack = {}, onOpenSettings = {}, onSelectKind = {}, onInput = { _, _ -> }, onSecurity = {}, onToggle = {})
    }
}

private fun previewState(kind: EmuKind, inputs: EmuInputs, emulating: Boolean = false, reads: Int = 0) =
    TagEmuUiState(kind = kind, inputs = inputs, draft = emuDraft(kind, inputs), emulating = emulating, preferred = if (emulating) true else null, reads = reads)

@Preview(name = "还没开始", widthDp = 390, heightDp = 1100)
@Composable
private fun TagEmuIdlePreview() = TagEmuPreviewFrame(previewState(EmuKind.URI, EmuInputs(uri = "example.com")))

@Preview(name = "模拟中 · 已读 2 次", widthDp = 390, heightDp = 1100)
@Composable
private fun TagEmuEmulatingPreview() =
    TagEmuPreviewFrame(previewState(EmuKind.URI, EmuInputs(uri = "example.com"), emulating = true, reads = 2))

@Preview(name = "Wi-Fi · 360 dp 大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun TagEmuWifiPreview() =
    TagEmuPreviewFrame(previewState(EmuKind.WIFI, EmuInputs(ssid = "Home", password = "pass")))

@Preview(name = "不支持卡模拟", widthDp = 390, heightDp = 844)
@Composable
private fun TagEmuNoHcePreview() = TagEmuPreviewFrame(TagEmuUiState(), EmuAvailability.NO_HCE)

@Preview(name = "NFC 没开", widthDp = 390, heightDp = 844)
@Composable
private fun TagEmuDisabledPreview() = TagEmuPreviewFrame(TagEmuUiState(), EmuAvailability.DISABLED)
