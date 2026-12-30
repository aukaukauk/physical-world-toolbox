package dev.toolbox.feature.records

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionAction
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.nearbyDevicesNeedLocation
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.BackgroundStart
import dev.toolbox.core.record.RecorderError
import dev.toolbox.core.record.RecorderState
import dev.toolbox.feature.altitude.PreferencesReferenceStore
import dev.toolbox.feature.sound.PreferencesCalibrationStore
import dev.toolbox.feature.sound.SoundCalibration
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PickerCards
import dev.toolbox.ui.components.PickerItem
import dev.toolbox.ui.components.PickerSheet
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.RecordingStatus
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.WheelSheet
import dev.toolbox.ui.components.durationItem
import dev.toolbox.ui.components.filled
import dev.toolbox.ui.components.pressScale
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlinx.coroutines.launch

/** 「新录制」：选几个工具或传感器，切走、锁屏后也接着录。开始后回到记录列表，正在录的在第一行；没能开始时留在这里说明。 */
@Composable
fun NewRecordingRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel {
        val app = context.applicationContext
        val tools = ToolRecordings(
            it.sources, SoundCalibration(PreferencesCalibrationStore(app)), PreferencesReferenceStore(app), it.options.of(ToolId.LIGHT_METER),
        )
        NewRecordingViewModel(it.sources, it.background, tools)
    }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val gates = RecordPermissions.associateWith { rememberPermissionGate(it) }
    val notifications = rememberPermissionGate(AppPermission.NOTIFICATIONS)
    var selected by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var interval by rememberSaveable { mutableStateOf(RecordInterval.SECOND) }
    // 秒；null 不限
    var length by rememberSaveable { mutableStateOf<Int?>(null) }
    // 点过要这个权限的、没拿到：在卡片里说明，永久拒绝的只能去设置里开
    var wanted by rememberSaveable { mutableStateOf<AppPermission?>(null) }
    // 正在开始（等通知权限、等文件建好）、开始了正在返回时，再点不算
    var starting by remember { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    TransitionHaptic(failed, origin = "records.start") { _, now -> if (now) HapticKind.REJECT else null }
    val choices = remember(vm) { vm.groups.flatMap { it.choices } }
    // 选了以后权限又收回了、定位关了：不算选中，回来了再算
    val usable = choices.filter { it.id in selected && gates[it.permission]?.state?.isReady != false }.mapTo(LinkedHashSet()) { it.id }

    NewRecordingScreen(
        groups = vm.groups,
        selected = usable,
        interval = interval,
        lengthSeconds = length,
        denied = gates[wanted]?.state?.takeIf { !it.isReady },
        failed = failed,
        onToggle = { choice ->
            val gate = gates[choice.permission]
            if (gate == null || gate.state.isReady) {
                selected = if (choice.id in selected) selected - choice.id else selected + choice.id
            } else {
                scope.launch {
                    val state = if (gate.state.nextAction == PermissionAction.REQUEST) gate.requestAndAwait() else gate.state
                    wanted = gate.permission
                    if (state.isReady && choice.id !in selected) selected = selected + choice.id
                }
            }
        },
        onInterval = { interval = it },
        onLength = { length = it },
        onPermissionAction = { gates[wanted]?.performNextAction() },
        onStart = {
            if (!starting) {
                starting = true
                failed = false
                scope.launch {
                    // 通知里有时长和「停止」；不给也照样录
                    if (notifications.state.nextAction == PermissionAction.REQUEST) notifications.requestAndAwait()
                    failed = vm.start(usable, interval, length, context::getString) == BackgroundStart.FAILED
                    // 刚点完就锁屏、切走的，等回到前台再退
                    if (failed) starting = false else lifecycle.withResumed { nav.back() }
                }
            }
        },
        onDismissFailure = { failed = false },
        onBack = nav::back,
    )
}

/** 能录的几项一共要用到哪些权限。 */
private val RecordPermissions =
    listOf(AppPermission.MICROPHONE, AppPermission.LOCATION_PRECISE, AppPermission.ACTIVITY_RECOGNITION, AppPermission.NEARBY_DEVICES)

/**
 * 顶上一排分类图标，最后一个是传感器；下面是这一类里能录的，点一下选上，再点去掉。选了几项写在图标的角上。
 *
 * @param selected 选中的 [RecordChoice.id]。
 * @param denied 刚点的那一项要的权限没给：在这一类的下面说明；不用提示时为 null。
 * @param failed 刚才没能开始（建不了文件）：按钮上面写明，点关闭或再开始一次时收起。
 * @param initialGroup 一打开停在第几类，预览用。
 */
@Composable
fun NewRecordingScreen(
    groups: List<RecordGroup>,
    selected: Set<String>,
    interval: RecordInterval,
    lengthSeconds: Int?,
    denied: PermissionUiState?,
    failed: Boolean,
    onToggle: (RecordChoice) -> Unit,
    onInterval: (RecordInterval) -> Unit,
    onLength: (Int?) -> Unit,
    onPermissionAction: () -> Unit,
    onStart: () -> Unit,
    onDismissFailure: () -> Unit,
    onBack: () -> Unit,
    initialGroup: Int = 0,
) {
    val accent = Category.DEVICE.color.container
    // 点开的是第几张卡，没点开时为 null
    var picking by rememberSaveable { mutableStateOf<Int?>(null) }
    var open by rememberSaveable { mutableIntStateOf(initialGroup) }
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
        GroupTabs(groups, open, selected, onOpen = { open = it })
        val prompt = denied?.takeIf { d -> groups.getOrNull(open)?.choices.orEmpty().any { it.permission == d.permission } }
        FollowedBy(prompt, ToolboxDimens.SectionGapCompact, above = { Choices(groups, open, selected, onToggle) }) {
            PermissionPrompt(it, rationale(it.permission), onPermissionAction, containerColor = groups[open].color)
        }
        PickerCards(listOf(every, length.card), onOpen = { picking = it })
    }
}

/** 从「不限」点开录制时长时，滚轮先停在一小时。 */
private const val INITIAL_LENGTH_SECONDS = 3_600

private val RecordGroup.title: Int @StringRes get() = category?.title ?: R.string.records_sensors

/** 传感器用综合的紫色：综合里没有能录的工具，这一页上不会和哪一类撞。 */
private val RecordGroup.color: Color
    @Composable get() = (category ?: Category.OTHER).color.container

/** 顶上一排分类图标，正看着的那一类填上它的颜色。整格都能点，比圆大一圈。 */
@Composable
private fun GroupTabs(groups: List<RecordGroup>, open: Int, selected: Set<String>, onOpen: (Int) -> Unit) {
    val haptic = rememberSelectionHaptic(open, "GroupTabs")
    Row(Modifier.fillMaxWidth().selectableGroup()) {
        groups.forEachIndexed { index, group ->
            GroupTab(group, index == open, selected, Modifier.weight(1f)) {
                haptic.noteTap(index, open)
                onOpen(index)
            }
        }
    }
}

@Composable
private fun GroupTab(group: RecordGroup, open: Boolean, selected: Set<String>, modifier: Modifier, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val title = stringResource(group.title)
    val names = group.choices.filter { it.id in selected }.map { stringResource(it.title) }
    val spoken = if (names.isEmpty()) title else stringResource(R.string.records_group_description, title, names.joinToString("、"))
    val fill = animateColorAsState(if (open) group.color else colors.card, ToolboxTheme.motion.controlColor(), label = "group-tab")
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .height(52.dp)
            .selectable(open, interaction, indication = null, role = Role.Tab, onClick = onClick)
            .clearAndSetSemantics {
                role = Role.Tab
                this.selected = open
                contentDescription = spoken
                onClick { onClick(); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.pressScale(interaction).size(44.dp).filled(CircleShape) { fill.value }, contentAlignment = Alignment.Center) {
            Icon(group.category?.icon ?: SourceIcons.Sensor, contentDescription = null, tint = colors.ink, modifier = Modifier.size(22.dp))
            CountBadge(names.size, Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-4).dp))
        }
    }
}

/** 图标角上的小圆：选了几项。没选时没有。 */
@Composable
private fun CountBadge(count: Int, modifier: Modifier) {
    val presence = rememberPresence(count > 0)
    // 淡出时还写着原来的数
    val shown = rememberLastNonNull(count.takeIf { it > 0 }) ?: return
    val colors = ToolboxTheme.colors
    Box(modifier.graphicsLayer { alpha = presence.value }.size(18.dp).background(colors.inkFill, CircleShape), contentAlignment = Alignment.Center) {
        // 圆不跟着系统字号变大，字也不变
        Text(shown.toString(), style = ToolboxTheme.typography.label.copy(fontSize = with(LocalDensity.current) { 11.dp.toSp() }), color = colors.onInk)
    }
}

/** 一类里能录的，每排两块。换类时旧的淡出、新的淡入；高度按最多的一类留着，下面的不跟着挪。 */
@Composable
private fun Choices(groups: List<RecordGroup>, open: Int, selected: Set<String>, onToggle: (RecordChoice) -> Unit) {
    val rows = groups.maxOfOrNull { (it.choices.size + 1) / 2 } ?: return
    PanelSwap(open, key = { it }, Modifier.heightIn(min = ChoiceHeight * rows + ToolboxDimens.GridGap * (rows - 1)), label = "record-choices") { index ->
        val group = groups.getOrNull(index) ?: return@PanelSwap
        Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
            group.choices.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                    pair.forEach { ChoiceBlock(it, it.id in selected, group.color, { onToggle(it) }, Modifier.weight(1f)) }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** 一项：选中时填上分类的颜色。 */
@Composable
private fun ChoiceBlock(choice: RecordChoice, on: Boolean, color: Color, onToggle: () -> Unit, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val fill = animateColorAsState(if (on) color else colors.card, ToolboxTheme.motion.controlColor(), label = "record-choice")
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .toggleable(on, interaction, indication = null, role = Role.Checkbox, onValueChange = { onToggle() })
            .pressScale(interaction)
            .filled(ToolboxTheme.shapes.card) { fill.value }
            .heightIn(min = ChoiceHeight)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(stringResource(choice.title), style = ToolboxTheme.typography.cardTitle.headingLineBreak(), color = colors.ink, textAlign = TextAlign.Center)
    }
}

private val ChoiceHeight = 64.dp

@Composable
private fun rationale(permission: AppPermission): String = stringResource(
    when (permission) {
        AppPermission.LOCATION_PRECISE -> R.string.records_location_rationale
        AppPermission.ACTIVITY_RECOGNITION -> R.string.records_activity_rationale
        AppPermission.NEARBY_DEVICES ->
            if (nearbyDevicesNeedLocation(Build.VERSION.SDK_INT)) R.string.records_nearby_rationale_location else R.string.records_nearby_rationale
        else -> R.string.records_microphone_rationale
    },
)

// ── 预览 ──

@Composable
private fun NewPreview(
    vararg tools: ToolId,
    sources: List<DataSourceId> = emptyList(),
    denied: PermissionUiState? = null,
    failed: Boolean = false,
    open: Int = 0,
) = ToolboxTheme(reducedMotion = true) {
    val all = listOf(
        ToolId.LIGHT_METER, ToolId.COLOR_TEMPERATURE, ToolId.LASER_DISTANCE, ToolId.SOUND_LEVEL, ToolId.SPECTRUM,
        ToolId.G_METER, ToolId.ATTITUDE, ToolId.VIBRATION_SPECTRUM, ToolId.PEDOMETER, ToolId.LEVEL, ToolId.GYRO_ANGLE,
        ToolId.COMPASS, ToolId.ALTITUDE_PRESSURE, ToolId.GPS, ToolId.SPEEDOMETER, ToolId.SKY_VIEW,
        ToolId.CELLULAR, ToolId.WIFI_SIGNAL, ToolId.BLE_SCAN, ToolId.BATTERY,
    )
    val sensors = listOf(DataSourceId.ACCELEROMETER, DataSourceId.GYROSCOPE, DataSourceId.MAGNETIC_FIELD, DataSourceId.PRESSURE, DataSourceId.LIGHT)
        .map { RecordChoice.of(it.key, it.shortTitle) } +
        // 后置的两个是厂商的传感器，预览里只借它们的名字
        RecordChoice.of(DataSourceId.PROXIMITY.key, R.string.source_back_light) +
        RecordChoice.of(DataSourceId.GRAVITY.key, R.string.source_back_cct) +
        RecordChoice.of(DataSourceId.MICROPHONE.key, DataSourceId.MICROPHONE.shortTitle)
    val groups = all.groupBy { ToolCatalog[it].category }.map { (c, ids) -> RecordGroup(c, ids.map(RecordChoice::of)) } +
        RecordGroup(null, sensors)
    NewRecordingScreen(
        groups, tools.map { RecordChoice.of(it).id }.toSet() + sources.map { it.key.encode() }, RecordInterval.SECOND, null, denied, failed,
        {}, {}, {}, {}, {}, {}, {}, initialGroup = open,
    )
}

@Preview(name = "新录制", widthDp = 390, heightDp = 812)
@Composable
private fun NewRecordingPreview() = NewPreview(ToolId.SOUND_LEVEL, ToolId.ALTITUDE_PRESSURE, ToolId.BATTERY)

@Preview(name = "新录制 · 刚打开", widthDp = 390, heightDp = 812)
@Composable
private fun NewRecordingEmptyPreview() = NewPreview()

@Preview(name = "新录制 · 选了很多", widthDp = 390, heightDp = 812)
@Composable
private fun NewRecordingManyPreview() = NewPreview(
    ToolId.LIGHT_METER, ToolId.COLOR_TEMPERATURE, ToolId.LASER_DISTANCE, ToolId.SPECTRUM, ToolId.G_METER, ToolId.ATTITUDE,
    ToolId.VIBRATION_SPECTRUM, ToolId.PEDOMETER, ToolId.LEVEL, ToolId.GPS, ToolId.SPEEDOMETER, ToolId.WIFI_SIGNAL, ToolId.BLE_SCAN,
)

@Preview(name = "新录制 · 定位", widthDp = 390, heightDp = 812)
@Composable
private fun NewRecordingOpenPreview() = NewPreview(ToolId.SOUND_LEVEL, ToolId.ALTITUDE_PRESSURE, ToolId.G_METER, ToolId.ATTITUDE, open = 3)

@Preview(name = "新录制 · 传感器", widthDp = 390, heightDp = 812)
@Composable
private fun NewRecordingSensorsPreview() =
    NewPreview(ToolId.SOUND_LEVEL, sources = listOf(DataSourceId.ACCELEROMETER, DataSourceId.PRESSURE), open = 6)

@Preview(name = "新录制 · 没有定位权限", widthDp = 390, heightDp = 812)
@Composable
private fun NewRecordingDeniedPreview() =
    NewPreview(denied = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Denied), open = 3)

@Preview(name = "新录制 · 没能开始", widthDp = 390, heightDp = 812)
@Composable
private fun NewRecordingFailedPreview() = NewPreview(ToolId.SOUND_LEVEL, failed = true)

@Preview(name = "新录制 · 窄屏大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun NewRecordingLargeFontPreview() = NewPreview(ToolId.SOUND_LEVEL, ToolId.VIBRATION_SPECTRUM, ToolId.ATTITUDE, ToolId.GYRO_ANGLE, open = 2)
