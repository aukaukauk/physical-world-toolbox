package dev.toolbox.feature.blescan.sim

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.feature.blescan.FactRow
import dev.toolbox.feature.blescan.MenuRow
import dev.toolbox.feature.blescan.MultiChoice
import dev.toolbox.feature.blescan.RowsTile
import dev.toolbox.feature.blescan.SheetField
import dev.toolbox.feature.blescan.ValueGraphic
import dev.toolbox.feature.blescan.ValueRow
import dev.toolbox.feature.blescan.link.MAX_ATTRIBUTE_BYTES
import dev.toolbox.feature.blescan.link.ValueEditor
import dev.toolbox.feature.blescan.link.ValueInput
import dev.toolbox.feature.blescan.link.ValueKind
import dev.toolbox.feature.blescan.link.WriteCheck
import dev.toolbox.feature.blescan.link.characteristicTitle
import dev.toolbox.feature.blescan.link.checkWrite
import dev.toolbox.feature.blescan.link.headText
import dev.toolbox.feature.blescan.link.serviceName
import dev.toolbox.feature.blescan.link.shortId
import dev.toolbox.feature.blescan.link.valueView
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChoiceTiles
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.SheetButton
import dev.toolbox.ui.components.SignalList
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.theme.ToolboxTheme
import java.util.UUID

/** 「模拟」这一档的操作。 */
class SimActions(
    val onToggle: () -> Unit = {},
    val onKind: (SimKind) -> Unit = {},
    val onHeart: (Int) -> Unit = {},
    val onBattery: (Int) -> Unit = {},
    val onTemperature: (Int) -> Unit = {},
    val onHumidity: (Int) -> Unit = {},
    val onWithName: (Boolean) -> Unit = {},
    val onSelect: (Int) -> Unit = {},
    val onSave: (Int, SimCharacteristic) -> Unit = { _, _ -> },
    val onDelete: (Int) -> Unit = {},
    val onDropCopy: () -> Unit = {},
)

// ── 主读数区里写什么 ──

/** 主读数区的数字、单位和一句话。[sentence] 不为 null 时代替数字。 */
internal class SimPanel(val number: String?, val unit: String, val sentence: String?)

@Composable
internal fun simPanel(state: SimUiState): SimPanel {
    val config = state.config
    val failure = state.failure?.let { failureText(it) }
    if (failure != null) return SimPanel(null, "", failure)
    return when (config.kind) {
        SimKind.HEART -> SimPanel(simNumber(config), stringResource(R.string.blesim_unit_heart), null)
        SimKind.BATTERY -> SimPanel(simNumber(config), stringResource(R.string.blesim_unit_percent), null)
        SimKind.CLIMATE -> SimPanel(simNumber(config), stringResource(R.string.blesim_unit_celsius), null)
        SimKind.CUSTOM -> {
            val item = state.selectedCharacteristic ?: return SimPanel(null, "", stringResource(R.string.blesim_no_characteristic))
            val view = valueView(item.uuid, item.value)
            when {
                item.value.size == 0 -> SimPanel(null, "", stringResource(R.string.blesim_empty_value))
                view.kind == ValueKind.NUMBER -> SimPanel(view.main, view.unit.orEmpty(), null)
                else -> SimPanel(null, "", headText(view))
            }
        }
    }
}

/** 主读数区的图：几种现成的画最近的数值（没开始时是一条平线），自定义的一位画一格。 */
@Composable
internal fun SimGraphic(state: SimUiState) {
    val value = simValue(state.config)
    if (value == null) {
        ValueGraphic(state.selectedCharacteristic?.value, emptyList())
    } else {
        ValueGraphic(null, if (state.trace.size >= 2) state.trace else listOf(value, value))
    }
}

@Composable
private fun failureText(failure: AdvertiseFailure): String = stringResource(
    when (failure) {
        AdvertiseFailure.TOO_LARGE -> R.string.blesim_failed_large
        AdvertiseFailure.TOO_MANY -> R.string.blesim_failed_many
        AdvertiseFailure.UNSUPPORTED -> R.string.blesim_failed_unsupported
        AdvertiseFailure.NO_PERMISSION -> R.string.blesim_failed_permission
        AdvertiseFailure.INTERNAL, AdvertiseFailure.BLUETOOTH_OFF -> R.string.blesim_failed_internal
    },
)

// ── 切换下面的内容 ──

/** 选种类、调数值；自定义的列出每个特征；最下面是连着几台、被读了几次。 */
@Composable
internal fun SimContent(state: SimUiState, actions: SimActions, onAdd: () -> Unit) {
    val config = state.config
    val custom = config.kind == SimKind.CUSTOM
    // 上面紧挨着页签，种类用方块，两排不会看成一样的东西
    ChoiceTiles(
        labels = listOf(
            stringResource(R.string.blesim_heart),
            stringResource(R.string.blesim_battery),
            stringResource(R.string.blesim_climate),
            stringResource(R.string.blesim_custom),
        ),
        selectedIndex = config.kind.ordinal,
        onSelect = { actions.onKind(SimKind.entries[it]) },
        columns = SimKind.entries.size,
        tileHeight = 52.dp,
        textStyle = ToolboxTheme.typography.label,
    )
    if (!custom) ControlCard {
        when (config.kind) {
            SimKind.HEART -> Stepper(stringResource(R.string.blesim_value), config.heartRate, HEART_RANGE, 1, actions.onHeart)
            SimKind.BATTERY -> Stepper(stringResource(R.string.blesim_value), config.battery, PERCENT_RANGE, 1, actions.onBattery)
            SimKind.CLIMATE -> {
                Stepper(stringResource(R.string.blesim_temperature), config.temperature, TEMPERATURE_RANGE, TEMPERATURE_STEP, actions.onTemperature)
                Stepper(stringResource(R.string.blesim_humidity, config.humidity), config.humidity, PERCENT_RANGE, 1, actions.onHumidity)
            }
            SimKind.CUSTOM -> Unit
        }
    }
    if (custom) CustomList(state, actions, onAdd)
    RowsTile {
        val copied = config.copied
        if (custom && copied != null) {
            FactRow(
                stringResource(R.string.blesim_copied, copied.from ?: stringResource(R.string.blesim_unnamed)),
                stringResource(R.string.blesim_copied_drop),
                onClick = actions.onDropCopy,
            )
        }
        FactRow(
            stringResource(R.string.blesim_name),
            stringResource(if (config.withName) R.string.blesim_on else R.string.blesim_off),
            checked = config.withName,
            onClick = { actions.onWithName(!config.withName) },
        )
        FactRow(stringResource(R.string.blesim_connected), stringResource(R.string.blesim_devices, state.stats.devices))
        FactRow(stringResource(R.string.blesim_reads), stringResource(R.string.blesim_times, state.stats.reads))
        if (custom) FactRow(stringResource(R.string.blesim_writes), stringResource(R.string.blesim_times, state.stats.writes))
    }
}

/** 温度一格 0.5 °C。 */
private const val TEMPERATURE_STEP = 5

@Composable
private fun Stepper(label: String, value: Int, range: IntRange, step: Int, onStep: (Int) -> Unit) = StepperRow(
    value = label,
    caption = null,
    onDecrement = { onStep(-step) },
    onIncrement = { onStep(step) },
    canDecrement = value > range.first,
    canIncrement = value < range.last,
    valueStyle = ToolboxTheme.typography.cardTitle,
)

@Composable
private fun CustomList(state: SimUiState, actions: SimActions, onAdd: () -> Unit) {
    val custom = state.config.custom
    SignalList {
        custom.forEachIndexed { i, item ->
            val title = characteristicTitle(item.uuid)
            val caption = (listOf(serviceName(item.service)) + propertyLabels().filterIndexed { p, _ -> item.has(p) }).joinToString(" · ")
            val view = valueView(item.uuid, item.value).takeIf { item.value.size > 0 }
            ValueRow(
                title = title,
                caption = caption,
                view = view,
                selected = i == state.selected,
                description = listOfNotNull(title, view?.let { it.main + it.unit.orEmpty() }, caption).joinToString("，"),
                onClickLabel = stringResource(R.string.blelink_row_action),
                onClick = { actions.onSelect(i) },
            )
        }
        if (custom.size < MAX_CUSTOM) MenuRow(stringResource(R.string.blesim_add), onClick = onAdd)
    }
}

@Composable
private fun propertyLabels(): List<String> = listOf(
    stringResource(R.string.blelink_prop_read),
    stringResource(R.string.blelink_prop_write),
    stringResource(R.string.blelink_prop_notify),
)

private fun SimCharacteristic.has(property: Int): Boolean = when (property) {
    0 -> read
    1 -> write
    else -> notify
}

// ── 编辑特征 ──

/** [index] 是改第几个；等于个数时是新加一个；为 null 时关着。 */
@Composable
internal fun SimEditorSheet(index: Int?, custom: List<SimCharacteristic>, actions: SimActions, onDismiss: () -> Unit) {
    val shown = rememberLastNonNull(index)
    ToolSheet(
        visible = index != null,
        onDismiss = onDismiss,
        accentColor = Category.WIRELESS.color.container,
        title = stringResource(R.string.blesim_editor),
        closeContentDescription = stringResource(R.string.blelink_close),
    ) {
        if (shown == null) return@ToolSheet
        // 打开时抄一份来改，保存才写回去；开着的时候对方写进来的值不会冲掉正在填的
        val initial = remember(index != null, shown) { custom.getOrNull(shown) ?: nextCharacteristic(custom) }
        Editor(
            initial = initial,
            canDelete = shown < custom.size,
            onSave = {
                actions.onSave(shown, it)
                onDismiss()
            },
            onDelete = {
                actions.onDelete(shown)
                onDismiss()
            },
        )
    }
}

@Composable
private fun Editor(initial: SimCharacteristic, canDelete: Boolean, onSave: (SimCharacteristic) -> Unit, onDelete: () -> Unit) {
    val accent = Category.WIRELESS.color.container
    val service = remember(initial) { TextFieldState(uuidInput(initial.service)) }
    val uuid = remember(initial) { TextFieldState(uuidInput(initial.uuid)) }
    var properties by remember(initial) { mutableStateOf(List(3, initial::has)) }
    val input = remember(initial) { ValueInput(initial.value) }
    val serviceId = parseUuid(service.text.toString())
    val characteristicId = parseUuid(uuid.text.toString())
    val size = initial.value.size.takeIf { it > 0 }
    val check = checkWrite(input.field.text.toString(), input.format, size, MAX_ATTRIBUTE_BYTES)
    // 值可以是空的
    val value = when (check) {
        is WriteCheck.Ok -> check.bytes
        WriteCheck.Empty -> BleBytes(ByteArray(0))
        else -> null
    }
    val problem = when {
        serviceId == null || characteristicId == null -> stringResource(R.string.blesim_uuid_bad)
        properties.none { it } -> stringResource(R.string.blesim_no_property)
        else -> ""
    }
    ControlCard {
        SheetField(service, stringResource(R.string.blesim_service), lead = stringResource(R.string.blesim_service), hint = stringResource(R.string.blesim_uuid_hint))
        SheetField(uuid, stringResource(R.string.blesim_characteristic), lead = stringResource(R.string.blesim_characteristic), hint = stringResource(R.string.blesim_uuid_hint))
        MultiChoice(propertyLabels(), properties) { i -> properties = properties.mapIndexed { p, on -> if (p == i) !on else on } }
        // 哪里不对写在这一行，位置一直留着
        Text(problem, Modifier.padding(horizontal = 2.dp), style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
    }
    ControlCard { ValueEditor(input, check, size) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SheetButton(
            text = stringResource(R.string.blesim_save),
            onClick = {
                if (serviceId != null && characteristicId != null && value != null) {
                    onSave(SimCharacteristic(serviceId, characteristicId, properties[0], properties[1], properties[2], value))
                }
            },
            accentColor = accent,
            primary = true,
            modifier = Modifier.fillMaxWidth(),
            enabled = problem.isEmpty() && value != null,
        )
        if (canDelete) SheetButton(stringResource(R.string.blesim_delete), onDelete, accent, primary = false, modifier = Modifier.fillMaxWidth())
    }
}

/** 输入框里的写法：标准短号不带「0x」。 */
private fun uuidInput(uuid: UUID): String = shortId(uuid).removePrefix("0x")

/** 说明卡：「模拟」这一档。 */
@Composable
internal fun simInfo(): List<InfoSheetRow> = listOf(
    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.blesim_info_what)),
    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.blesim_info_usage)),
    InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.blesim_info_copy)),
    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.blesim_info_limit)),
)
