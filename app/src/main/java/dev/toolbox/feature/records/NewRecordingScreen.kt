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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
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
import dev.toolbox.core.record.BackgroundStart
import dev.toolbox.core.record.RecorderError
import dev.toolbox.core.record.RecorderState
import dev.toolbox.ui.color
import dev.toolbox.ui.components.PickerCards
import dev.toolbox.ui.components.PickerItem
import dev.toolbox.ui.components.PickerSheet
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.RecordingStatus
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.WheelSheet
import dev.toolbox.ui.components.durationItem
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlinx.coroutines.launch

/** 「新录制」：选几个数据源，切走、锁屏后也接着录。开始后回到记录列表，正在录的在第一行；没能开始时留在这里说明。 */
@Composable
fun NewRecordingRoute(nav: AppNavigator) {
    val vm = appViewModel { NewRecordingViewModel(it.sources, it.background) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mic = rememberPermissionGate(AppPermission.MICROPHONE)
    val notifications = rememberPermissionGate(AppPermission.NOTIFICATIONS)
    var selected by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var interval by rememberSaveable { mutableStateOf(RecordInterval.SECOND) }
    // 秒；null 不限
    var length by rememberSaveable { mutableStateOf<Int?>(null) }
    // 点过麦克风、没拿到权限：在下面说明，永久拒绝的只能去设置里开
    var micWanted by rememberSaveable { mutableStateOf(false) }
    // 正在开始（等通知权限、等文件建好）、开始了正在返回时，再点不算
    var starting by remember { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    TransitionHaptic(failed, origin = "records.start") { _, now -> if (now) HapticKind.REJECT else null }
    val micKey = DataSourceId.MICROPHONE.key.encode()
    val usable = selected.filter { it != micKey || mic.state.isReady }

    fun toggle(key: String) {
        selected = if (key in selected) selected - key else selected + key
    }
    NewRecordingScreen(
        sources = vm.choices,
        selected = usable.toSet(),
        interval = interval,
        lengthSeconds = length,
        microphone = mic.state.takeIf { micWanted && !it.isReady },
        failed = failed,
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
            if (!starting) {
                starting = true
                failed = false
                scope.launch {
                    // 通知里有时长和「停止」；不给也照样录
                    if (notifications.state.nextAction == PermissionAction.REQUEST) notifications.requestAndAwait()
                    val keys = vm.choices.map { it.key }.filterTo(HashSet()) { it.encode() in usable }
                    failed = vm.start(keys, interval, length, context::getString) == BackgroundStart.FAILED
                    // 刚点完就锁屏、切走的，等回到前台再退
                    if (failed) starting = false else lifecycle.withResumed { nav.back() }
                }
            }
        },
        onDismissFailure = { failed = false },
        onBack = nav::back,
    )
}

/**
 * @param microphone 想录麦克风但没有权限时的状态；不用提示时为 null。
 * @param failed 刚才没能开始（建不了文件）：按钮上面写明，点关闭或再开始一次时收起。
 */
@Composable
fun NewRecordingScreen(
    sources: List<RecordableSource>,
    selected: Set<String>,
    interval: RecordInterval,
    lengthSeconds: Int?,
    microphone: PermissionUiState?,
    failed: Boolean,
    onToggle: (String) -> Unit,
    onInterval: (RecordInterval) -> Unit,
    onLength: (Int?) -> Unit,
    onPermissionAction: () -> Unit,
    onStart: () -> Unit,
    onDismissFailure: () -> Unit,
    onBack: () -> Unit,
) {
    val motion = ToolboxTheme.motion
    val accent = Category.DEVICE.color.container
    // 点开的是第几张卡，没点开时为 null
    var picking by rememberSaveable { mutableStateOf<Int?>(null) }
    val every = PickerItem(
        label = stringResource(R.string.records_interval),
        labels = RecordInterval.entries.map { stringResource(it.label) },
        selectedIndex = interval.ordinal,
        onSelect = { onInterval(RecordInterval.entries[it]) },
    )
    val length = durationItem(
        label = stringResource(R.string.records_length),
        seconds = lengthSeconds,
        initial = INITIAL_LENGTH_SECONDS,
        hours = true,
        onSeconds = onLength,
        unlimited = stringResource(R.string.records_for_ever),
    )
    ToolScaffold(
        title = stringResource(R.string.records_new),
        onBack = onBack,
        backContentDescription = stringResource(R.string.records_back),
        bottomBar = {
            Column(Modifier.fillMaxWidth()) {
                RecordingStatus(
                    if (failed) RecorderState.Failed(null, RecorderError.START_FAILED) else RecorderState.Idle,
                    onOpenRecord = {},
                    onDismiss = onDismissFailure,
                    gap = 10.dp,
                )
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            stringResource(R.string.recording_start), onStart, Modifier.fillMaxWidth(), recordDot = true, enabled = selected.isNotEmpty(),
                        )
                    },
                )
            }
        },
        overlay = {
            PickerSheet(every.takeIf { picking == 0 }, onDismiss = { picking = null }, accentColor = accent)
            WheelSheet(length.takeIf { picking == 1 }, onDismiss = { picking = null }, accentColor = accent)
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
        PickerCards(listOf(every, length.card), onOpen = { picking = it })
    }
}

/** 从「不限」点开录制时长时，滚轮先停在一小时。 */
private const val INITIAL_LENGTH_SECONDS = 3_600

/** 一个数据源：圆底图标和名字，选中的有深色描边。 */
@Composable
private fun SourceCell(source: RecordableSource, on: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val outline by animateColorAsState(
        if (on) colors.inkFill else colors.inkFill.copy(alpha = 0f), ToolboxTheme.motion.controlColor(), label = "source-picked",
    )
    Row(
        modifier = modifier
            .pressable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                role = Role.Checkbox
                toggleableState = ToggleableState(on)
            }
            .background(colors.card, ToolboxTheme.shapes.card)
            // 没选中时描边是全透明的，不挂它，每一格少画一张蒙版（同记录列表的行）
            .then(if (outline.alpha > 0f) Modifier.border(2.5.dp, outline, ToolboxTheme.shapes.card) else Modifier)
            .heightIn(min = 64.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .background(source.category.color.container, ToolboxTheme.shapes.pill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(source.icon.icon, contentDescription = null, tint = colors.ink, modifier = Modifier.size(20.dp))
        }
        Text(stringResource(source.title), style = ToolboxTheme.typography.segment.headingLineBreak(), color = colors.ink)
    }
}

// ── 预览 ──

@Composable
private fun NewPreview(selected: Set<SourceKey>, microphone: PermissionUiState? = null, failed: Boolean = false) = ToolboxTheme(reducedMotion = true) {
    val ids = listOf(
        DataSourceId.ACCELEROMETER, DataSourceId.GYROSCOPE, DataSourceId.MAGNETIC_FIELD, DataSourceId.LIGHT,
        DataSourceId.PRESSURE, DataSourceId.MICROPHONE, DataSourceId.CELLULAR, DataSourceId.WIFI,
    )
    NewRecordingScreen(
        ids.map { RecordableSource(it.key, it.shortTitle, it) }, selected.map { it.encode() }.toSet(), RecordInterval.SECOND, null,
        microphone, failed, {}, {}, {}, {}, {}, {}, {},
    )
}

@Preview(name = "新录制", widthDp = 390, heightDp = 844)
@Composable
private fun NewRecordingPreview() = NewPreview(setOf(DataSourceId.LIGHT.key, DataSourceId.PRESSURE.key))

@Preview(name = "新录制 · 没有麦克风权限", widthDp = 390, heightDp = 1000)
@Composable
private fun NewRecordingDeniedPreview() = NewPreview(emptySet(), PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.PermanentlyDenied))

@Preview(name = "新录制 · 没能开始", widthDp = 390, heightDp = 844)
@Composable
private fun NewRecordingFailedPreview() = NewPreview(setOf(DataSourceId.LIGHT.key, DataSourceId.PRESSURE.key), failed = true)

@Preview(name = "新录制 · 窄屏大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun NewRecordingLargeFontPreview() = NewPreview(setOf(DataSourceId.LIGHT.key))
