package dev.toolbox.feature.nfc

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.components.ChoiceTiles
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.PasteClearButton
import dev.toolbox.ui.components.PasteClearWidth
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 要写入或模拟的内容：种类、对应的输入框；内容不合法时多一行原因。输入框里的占位字就是它的名字。
 * [capacity] 是上次读到的标签容量，写入时内容比它大就提醒；不用提醒时为 null。
 */
@Composable
internal fun ContentCard(
    state: TagContentState,
    capacity: Int?,
    actions: NfcActions,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val inputs = state.inputs
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
        // 上面紧挨着读取、写入的切换，种类用方块，两排不会看成一样的东西
        ChoiceTiles(
            labels = stringArrayResource(R.array.nfc_content_kinds).toList(),
            selectedIndex = state.kind.ordinal,
            onSelect = { actions.onSelectKind(ContentKind.entries[it]) },
            columns = ContentKind.entries.size,
            tileHeight = 52.dp,
            textStyle = typography.label,
        )
        ControlCard(description = stringResource(R.string.nfc_content_content_title)) {
            Column {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 换种类时整组输入框重建，各自从 ViewModel 里的值开始
                    key(state.kind) {
                        when (state.kind) {
                            ContentKind.URI -> ContentField(
                                name = stringResource(R.string.nfc_content_field_uri),
                                hint = stringResource(R.string.nfc_content_field_uri_hint),
                                initial = inputs.uri,
                                keyboardType = KeyboardType.Uri,
                                onText = { actions.onInput(ContentInput.URI, it) },
                            )
                            ContentKind.TEXT -> ContentField(
                                name = stringResource(R.string.nfc_content_field_text),
                                hint = stringResource(R.string.nfc_content_field_text_hint),
                                initial = inputs.text,
                                keyboardType = KeyboardType.Text,
                                multiLine = true,
                                autoCorrect = true,
                                onText = { actions.onInput(ContentInput.TEXT, it) },
                            )
                            ContentKind.WIFI -> {
                                ContentField(
                                    name = stringResource(R.string.nfc_content_field_ssid),
                                    hint = stringResource(R.string.nfc_content_field_ssid),
                                    initial = inputs.ssid,
                                    keyboardType = KeyboardType.Text,
                                    onText = { actions.onInput(ContentInput.SSID, it) },
                                )
                                ContentField(
                                    name = stringResource(R.string.nfc_content_field_password),
                                    hint = stringResource(R.string.nfc_content_field_password_hint),
                                    initial = inputs.password,
                                    keyboardType = KeyboardType.Password,
                                    secret = true,
                                    onText = { actions.onInput(ContentInput.PASSWORD, it) },
                                )
                            }
                            ContentKind.CONTACT -> {
                                ContentField(
                                    name = stringResource(R.string.nfc_content_field_name),
                                    hint = stringResource(R.string.nfc_content_field_name),
                                    initial = inputs.name,
                                    keyboardType = KeyboardType.Text,
                                    onText = { actions.onInput(ContentInput.NAME, it) },
                                )
                                ContentField(
                                    name = stringResource(R.string.nfc_content_field_phone),
                                    hint = stringResource(R.string.nfc_content_field_phone),
                                    initial = inputs.phone,
                                    keyboardType = KeyboardType.Phone,
                                    onText = { actions.onInput(ContentInput.PHONE, it) },
                                )
                                ContentField(
                                    name = stringResource(R.string.nfc_content_field_email),
                                    hint = stringResource(R.string.nfc_content_field_email),
                                    initial = inputs.email,
                                    keyboardType = KeyboardType.Email,
                                    onText = { actions.onInput(ContentInput.EMAIL, it) },
                                )
                            }
                        }
                    }
                }
                // 还没填、填好了都不多写一行：按钮能不能点就是能不能用
                val draft = state.draft
                val over = draft is ContentDraft.Ready && capacity != null && draft.sizeBytes > capacity
                val line = if (over) stringResource(R.string.nfc_write_over_capacity) else draftText(draft)
                val shownLine = rememberLastNonNull(line)
                ExpandingBelow(visible = line != null, gap = 10.dp) {
                    Text(shownLine.orEmpty(), style = typography.note, color = colors.alert)
                }
            }
        }
    }
}

/** 内容不合法时的原因；还没填、填好了时没有这一行。 */
@Composable
private fun draftText(draft: ContentDraft): String? = when (draft) {
    ContentDraft.Empty, is ContentDraft.Ready -> null
    is ContentDraft.Invalid -> stringResource(
        when (draft.problem) {
            ContentProblem.BAD_URI -> R.string.nfc_content_problem_bad_uri
            ContentProblem.SSID_MISSING -> R.string.nfc_content_problem_ssid_missing
            ContentProblem.SSID_TOO_LONG -> R.string.nfc_content_problem_ssid_too_long
            ContentProblem.PASSWORD_LENGTH -> R.string.nfc_content_problem_password_length
            ContentProblem.PASSWORD_CHARS -> R.string.nfc_content_problem_password_chars
            ContentProblem.NAME_MISSING -> R.string.nfc_content_problem_name_missing
            ContentProblem.CONTACT_MISSING -> R.string.nfc_content_problem_contact_missing
            ContentProblem.TOO_LARGE -> R.string.nfc_content_problem_too_large
        },
    )
}

/**
 * 一个输入框：浅灰底、自绘占位字，没有标题。[name] 是这一格填什么，只念给读屏；[hint] 是空着时的占位字。
 * 值经 [onText] 推给 ViewModel。
 *
 * [paste] 为 false 时右边没有粘贴 / 清空（只填几个字符的密码）。
 *
 * [secret] 为真时（Wi-Fi 密码）输入框的内容不进页面保存状态：系统回收进程时不落盘，回来是空的。
 */
@Composable
internal fun ContentField(
    name: String,
    hint: String,
    initial: String,
    keyboardType: KeyboardType,
    onText: (String) -> Unit,
    secret: Boolean = false,
    multiLine: Boolean = false,
    autoCorrect: Boolean = false,
    paste: Boolean = true,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = if (secret) remember { TextFieldState(initial) } else rememberTextFieldState(initial)
    val update by rememberUpdatedState(onText)
    val focus = LocalFocusManager.current
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .background(colors.background, ToolboxTheme.shapes.card),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().padding(start = 18.dp, end = if (paste) PasteClearWidth else 18.dp, top = 15.dp, bottom = 15.dp)) {
            if (field.text.isEmpty()) {
                Text(hint, style = typography.bodyStrong, color = colors.inkSecondary)
            }
            BasicTextField(
                state = field,
                textStyle = typography.bodyStrong.copy(color = colors.ink),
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
                    .semantics { contentDescription = name },
            )
        }
        if (paste) PasteClearButton(field, Modifier.align(Alignment.TopEnd), singleLine = !multiLine)
    }
}
