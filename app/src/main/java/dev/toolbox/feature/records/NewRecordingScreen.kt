package dev.toolbox.feature.records

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionAction
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecordingService
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlinx.coroutines.launch

/** 「新录制」：选几个数据源，切走、锁屏后也接着录。开始后回到记录列表，正在录的在第一行。 */
@Composable
fun NewRecordingRoute(nav: AppNavigator) {
    val vm = appViewModel { NewRecordingViewModel(it.sources, it.background) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mic = rememberPermissionGate(AppPermission.MICROPHONE)
    val notifications = rememberPermissionGate(AppPermission.NOTIFICATIONS)
    var selected by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var interval by rememberSaveable { mutableStateOf(RecordInterval.SECOND) }
    var length by rememberSaveable { mutableStateOf(RecordLength.ENDLESS) }
    // 点过麦克风、没拿到权限：在下面说明，永久拒绝的只能去设置里开
    var micWanted by rememberSaveable { mutableStateOf(false) }
    val micKey = DataSourceId.MICROPHONE.key.encode()
    val usable = selected.filter { it != micKey || mic.state.isReady }

    fun toggle(key: String) {
        selected = if (key in selected) selected - key else selected + key
    }
    NewRecordingScreen(
        sources = vm.choices,
        selected = usable.toSet(),
        interval = interval,
        length = length,
        microphone = mic.state.takeIf { micWanted && !it.isReady },
        onToggle = { key ->
            if (key != micKey || mic.state.isReady) {
                toggle(key)
            } else {
                scope.launch {
                    val state = if (mic.state.nextAction == PermissionAction.REQUEST) mic.requestAndAwait() else mic.state
                    micWanted = true
                    if (state.isReady && key !in selected) toggle(key)
                }
            }
        },
        onInterval = { interval = it },
        onLength = { length = it },
        onPermissionAction = mic::performNextAction,
        onStart = {
            scope.launch {
                // 通知里有时长和「停止」；不给也照样录
                if (notifications.state.nextAction == PermissionAction.REQUEST) notifications.requestAndAwait()
                val keys = vm.choices.map { it.key }.filterTo(HashSet()) { it.encode() in usable }
                if (vm.start(keys, interval, length, context::getString)) RecordingService.start(context)
                nav.back()
            }
        },
        onBack = nav::back,
    )
}

/** @param microphone 想录麦克风但没有权限时的状态；不用提示时为 null。 */
@Composable
fun NewRecordingScreen(
    sources: List<RecordableSource>,
    selected: Set<String>,
    interval: RecordInterval,
    length: RecordLength,
    microphone: PermissionUiState?,
    onToggle: (String) -> Unit,
    onInterval: (RecordInterval) -> Unit,
    onLength: (RecordLength) -> Unit,
    onPermissionAction: () -> Unit,
    onStart: () -> Unit,
    onBack: () -> Unit,
) {
    val motion = ToolboxTheme.motion
    ToolScaffold(
        title = stringResource(R.string.records_new),
        onBack = onBack,
        backContentDescription = stringResource(R.string.records_back),
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        stringResource(R.string.recording_start), onStart, Modifier.fillMaxWidth(), recordDot = true, enabled = selected.isNotEmpty(),
                    )
                },
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
            sources.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                    pair.forEach { source ->
                        val key = source.key.encode()
                        SourceCell(source, key in selected, { onToggle(key) }, Modifier.weight(1f))
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            AnimatedVisibility(microphone != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                if (microphone != null) {
                    PermissionPrompt(
                        state = microphone,
                        rationale = stringResource(R.string.records_microphone_rationale),
                        onAction = onPermissionAction,
                        containerColor = Category.SOUND.color.container,
                    )
                }
            }
        }
        ControlCard(title = stringResource(R.string.records_interval)) {
            OptionGroup(RecordInterval.entries.map { stringResource(it.label) }, interval.ordinal, { onInterval(RecordInterval.entries[it]) })
        }
        ControlCard(title = stringResource(R.string.records_length)) {
            OptionGroup(RecordLength.entries.map { stringResource(it.label) }, length.ordinal, { onLength(RecordLength.entries[it]) })
        }
    }
}

/** 一个数据源：圆底图标和名字，选中的有深色描边。 */
@Composable
private fun SourceCell(source: RecordableSource, on: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val outline by animateColorAsState(
        if (on) colors.inkFill else colors.inkFill.copy(alpha = 0f), ToolboxTheme.motion.controlColor(), label = "source-picked",
    )
    val category = RecordOrigins.category(RecordOrigin.Source(source.icon.key)) ?: Category.DEVICE
    Row(
        modifier = modifier
            .pressable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                role = Role.Checkbox
                toggleableState = ToggleableState(on)
            }
            .clip(ToolboxTheme.shapes.card)
            .background(colors.card)
            .border(2.5.dp, outline, ToolboxTheme.shapes.card)
            .heightIn(min = 64.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .clip(ToolboxTheme.shapes.pill)
                .background(category.color.container),
            contentAlignment = Alignment.Center,
        ) {
            Icon(source.icon.icon, contentDescription = null, tint = colors.ink, modifier = Modifier.size(20.dp))
        }
        Text(stringResource(source.title), style = ToolboxTheme.typography.segment.headingLineBreak(), color = colors.ink)
    }
}

// ── 预览 ──

@Composable
private fun NewPreview(selected: Set<SourceKey>, microphone: PermissionUiState? = null) = ToolboxTheme(reducedMotion = true) {
    val ids = listOf(
        DataSourceId.ACCELEROMETER, DataSourceId.GYROSCOPE, DataSourceId.MAGNETIC_FIELD, DataSourceId.LIGHT,
        DataSourceId.PRESSURE, DataSourceId.MICROPHONE, DataSourceId.CELLULAR, DataSourceId.WIFI,
    )
    NewRecordingScreen(
        ids.map { RecordableSource(it.key, it.shortTitle, it) }, selected.map { it.encode() }.toSet(), RecordInterval.SECOND, RecordLength.ENDLESS,
        microphone, {}, {}, {}, {}, {}, {},
    )
}

@Preview(name = "新录制", widthDp = 390, heightDp = 844)
@Composable
private fun NewRecordingPreview() = NewPreview(setOf(DataSourceId.LIGHT.key, DataSourceId.PRESSURE.key))

@Preview(name = "新录制 · 没有麦克风权限", widthDp = 390, heightDp = 1000)
@Composable
private fun NewRecordingDeniedPreview() = NewPreview(emptySet(), PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.PermanentlyDenied))

@Preview(name = "新录制 · 窄屏大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun NewRecordingLargeFontPreview() = NewPreview(setOf(DataSourceId.LIGHT.key))
