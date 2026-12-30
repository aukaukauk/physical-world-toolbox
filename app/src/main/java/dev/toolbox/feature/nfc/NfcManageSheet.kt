package dev.toolbox.feature.nfc

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nfc.type2Password
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.SheetButton
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 「管理标签」：能做的事一行一项。擦除、锁定先确认一次，设密码、取消密码先填密码；
 * 定下来以后卡片关掉，页面等标签再贴一次。
 */
@Composable
internal fun ManageSheet(visible: Boolean, tag: ReadOutcome.Tag?, actions: NfcActions, openedAt: Int, onDismiss: () -> Unit) {
    // 正在确认或填密码的那一项；为 null 时是菜单
    var step by remember(openedAt) { mutableStateOf<TagAction?>(null) }
    LaunchedEffect(visible) { if (visible) step = null }
    val current = step
    ToolSheet(
        visible = visible,
        onDismiss = onDismiss,
        accentColor = Category.WIRELESS.color.container,
        title = stringResource(current?.let(::actionName) ?: R.string.nfc_manage),
        closeContentDescription = stringResource(R.string.nfc_manage_close),
    ) {
        if (tag == null) return@ToolSheet
        fun arm(job: TagJob, password: ByteArray = ByteArray(0)) {
            actions.onManage(tag.facts.uid, job, password, openedAt)
            onDismiss()
        }
        PanelSwap(target = current, key = { it }, label = "nfc-manage") { shown ->
            when (shown) {
                TagAction.ERASE -> ConfirmStep(R.string.nfc_manage_erase_confirm, R.string.nfc_manage_erase, { step = null }) { arm(TagJob.ERASE) }
                TagAction.LOCK -> ConfirmStep(R.string.nfc_manage_lock_confirm, R.string.nfc_manage_lock, { step = null }) { arm(TagJob.LOCK) }
                TagAction.SET_PASSWORD -> PasswordStep(R.string.nfc_manage_password_warning, shown) { arm(TagJob.SET_PASSWORD, it) }
                TagAction.CLEAR_PASSWORD -> PasswordStep(R.string.nfc_manage_password_clear_text, shown) { arm(TagJob.CLEAR_PASSWORD, it) }
                else -> ActionList(tag.actions()) { action ->
                    when (action) {
                        TagAction.OPEN -> {
                            openableUri(tag.records)?.let(actions.onOpenUri)
                            onDismiss()
                        }
                        TagAction.COPY_TEXT -> {
                            copyableText(tag.records)?.let(actions.onCopy)
                            onDismiss()
                        }
                        TagAction.COPY_UID -> {
                            actions.onCopy(tag.facts.uid)
                            onDismiss()
                        }
                        TagAction.COPY_TAG -> arm(TagJob.COPY)
                        TagAction.SET_PASSWORD, TagAction.CLEAR_PASSWORD, TagAction.ERASE, TagAction.LOCK -> step = action
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionList(items: List<TagAction>, onSelect: (TagAction) -> Unit) {
    Column(Modifier.whiteTile().padding(vertical = 6.dp)) {
        items.forEach { action ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .pressable(onClick = { onSelect(action) })
                    .heightIn(min = 50.dp)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(stringResource(actionName(action)), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
            }
        }
    }
}

/** 不能撤销的事：说清后果，再点一次才算数。 */
@Composable
private fun ConfirmStep(@StringRes text: Int, @StringRes confirm: Int, onBack: () -> Unit, onConfirm: () -> Unit) {
    val accent = Category.WIRELESS.color.container
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(stringResource(text), style = ToolboxTheme.typography.body, color = ToolboxTheme.colors.onInk)
        SheetButton(stringResource(confirm), onConfirm, accent, primary = true, modifier = Modifier.fillMaxWidth())
        SheetButton(stringResource(R.string.nfc_cancel), onBack, accent, primary = false, modifier = Modifier.fillMaxWidth())
    }
}

/** 填 4 个字符的密码。密码只在内存里，关掉卡片就没了。 */
@Composable
private fun PasswordStep(@StringRes text: Int, action: TagAction, onConfirm: (ByteArray) -> Unit) {
    var input by remember { mutableStateOf("") }
    val password = type2Password(input)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(stringResource(text), style = ToolboxTheme.typography.body, color = ToolboxTheme.colors.onInk)
        ControlCard {
            ContentField(
                name = stringResource(R.string.nfc_content_field_password),
                hint = stringResource(R.string.nfc_manage_password_hint),
                initial = "",
                keyboardType = KeyboardType.Password,
                secret = true,
                paste = false,
                onText = { input = it },
            )
        }
        SheetButton(
            text = stringResource(actionName(action)),
            onClick = { password?.let(onConfirm) },
            accentColor = Category.WIRELESS.color.container,
            primary = true,
            modifier = Modifier.fillMaxWidth(),
            enabled = password != null,
        )
    }
}

@StringRes
private fun actionName(action: TagAction): Int = when (action) {
    TagAction.OPEN -> R.string.nfc_manage_open
    TagAction.COPY_TEXT -> R.string.nfc_manage_copy_text
    TagAction.COPY_UID -> R.string.nfc_manage_copy_uid
    TagAction.COPY_TAG -> R.string.nfc_manage_copy_tag
    TagAction.SET_PASSWORD -> R.string.nfc_manage_set_password
    TagAction.CLEAR_PASSWORD -> R.string.nfc_manage_clear_password
    TagAction.ERASE -> R.string.nfc_manage_erase
    TagAction.LOCK -> R.string.nfc_manage_lock
}
