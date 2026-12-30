package dev.toolbox.feature.blescan.classic

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.feature.blescan.BleScanActions
import dev.toolbox.feature.blescan.BleScanScreen
import dev.toolbox.feature.blescan.BleScanUiState
import dev.toolbox.feature.blescan.BleTab
import dev.toolbox.feature.blescan.CountGraphicHeight
import dev.toolbox.feature.blescan.signalFraction
import dev.toolbox.ui.color
import dev.toolbox.ui.components.DeviceGlyph
import dev.toolbox.ui.components.GraphicPanel
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SignalRow
import dev.toolbox.ui.components.SlidingRow
import dev.toolbox.ui.components.SlidingSignalList
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.deviceGlyph
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt

/** 「可配对」这一档里的操作。 */
class BtClassicActions(
    val onToggle: () -> Unit = {},
    /** 点一行进这台设备的详情（完整地址）；null 回到列表。 */
    val onSelect: (String?) -> Unit = {},
    /** 申请连接权限，用来读已配对的设备。 */
    val onConnectPermission: () -> Unit = {},
    /** 向开着详情的那台设备查服务。 */
    val onFetchServices: () -> Unit = {},
)

// ── 列表模式 ──

/**
 * 每台设备一个剪影，四个一行、两行；空着的位置是一个浅色圆点。新见到的淡入，换位置的滑过去；离开附近的变浅。
 *
 * 滑到哪儿了只在每个剪影自己的图层里读：滑动的每一帧只挪这一层，整页不用重新布局。
 */
@Composable
internal fun DeviceIcons(icons: List<BtIcon>) {
    val slides = rememberRowMotion()
    val slide = ToolboxTheme.motion.layoutChange(SlotThreshold)
    val empty = ToolboxTheme.colors.card
    val free = List(BT_ICONS) { i ->
        animateFloatAsState(if (i < icons.size) 0f else 1f, ToolboxTheme.motion.itemFade(), label = "bt-icon-free")
    }
    Layout(
        content = {
            icons.forEachIndexed { i, icon ->
                key(icon.key) {
                    // 看上去在第几列、第几行。不能滑的时候也跟着换，不然等能滑了会从旧的格子滑过来
                    val slot = animateOffsetAsState(
                        Offset((i % ICON_COLUMNS).toFloat(), (i / ICON_COLUMNS).toFloat()),
                        if (slides) slide else snap(),
                        label = "bt-icon-slot",
                    )
                    MotionRow(null, if (slides) Modifier.layoutId(slot) else Modifier) { DeviceIcon(icon) }
                }
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(CountGraphicHeight)
            .padding(start = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding, bottom = ToolboxDimens.PanelPadding)
            .drawBehind {
                val cell = GlyphSize.toPx()
                for (i in 0 until BT_ICONS) {
                    val alpha = 0.34f * free[i].value
                    if (alpha == 0f) continue
                    val x = cell / 2 + i % ICON_COLUMNS * (size.width - cell) / (ICON_COLUMNS - 1)
                    val y = cell / 2 + i / ICON_COLUMNS * (size.height - cell)
                    drawCircle(empty, 9.dp.toPx(), Offset(x, y), alpha = alpha)
                }
            },
    ) { measurables, constraints ->
        val cell = GlyphSize.roundToPx()
        val stepX = cell + (constraints.maxWidth - ICON_COLUMNS * cell) / (ICON_COLUMNS - 1)
        val stepY = constraints.maxHeight - cell
        val placeables = measurables.map { it.measure(Constraints.fixed(cell, cell)) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeables.forEachIndexed { i, p ->
                val slot = measurables[i].layoutId as? State<*>
                if (slot == null) {
                    // 不能滑：直接到位，滑到一半的也是
                    p.place(i % ICON_COLUMNS * stepX, i / ICON_COLUMNS * stepY)
                } else {
                    p.placeWithLayer(0, 0) {
                        val at = slot.value as Offset
                        translationX = (at.x * stepX).roundToInt().toFloat()
                        translationY = (at.y * stepY).roundToInt().toFloat()
                    }
                }
            }
        }
    }
}

private const val ICON_COLUMNS = 4
private val GlyphSize = 62.dp

/** 离终点差不到这么多格就算滑到了：一格约 250 像素，差的是一个像素左右。 */
private val SlotThreshold = Offset(0.004f, 0.004f)

@Composable
private fun DeviceIcon(icon: BtIcon) {
    val colors = ToolboxTheme.colors
    val pink = Category.WIRELESS.color.container
    // 不在附近：和底色混出来的浅色，剪影重叠的地方不会更深
    val away = colors.card.copy(alpha = 0.6f).compositeOver(pink)
    val ink = animateColorAsState(if (icon.near) colors.ink else away, ToolboxTheme.motion.stateChange(), label = "bt-icon")
    Canvas(Modifier.size(GlyphSize)) { deviceGlyph(glyphOf(icon.kind), Offset.Zero, size.width, ink.value, pink) }
}

/** 这种设备画哪个剪影；没报种类、不常见的画蓝牙标记。 */
private fun glyphOf(kind: BtKind?): DeviceGlyph = when (kind) {
    BtKind.SPEAKER, BtKind.PORTABLE_AUDIO, BtKind.HIFI, BtKind.AUDIO_VIDEO -> DeviceGlyph.SPEAKER
    BtKind.CAR_AUDIO, BtKind.HANDSFREE -> DeviceGlyph.CAR
    BtKind.LAPTOP, BtKind.HANDHELD -> DeviceGlyph.LAPTOP
    BtKind.COMPUTER, BtKind.MONITOR, BtKind.TV, BtKind.SET_TOP_BOX, BtKind.VIDEO_CONFERENCE, BtKind.DISPLAY -> DeviceGlyph.SCREEN
    BtKind.PHONE, BtKind.CORDLESS_PHONE -> DeviceGlyph.PHONE
    BtKind.TABLET, BtKind.DRAWING_TABLET -> DeviceGlyph.TABLET
    BtKind.HEADSET, BtKind.GAME_AUDIO -> DeviceGlyph.HEADPHONES
    BtKind.WATCH, BtKind.WEARABLE, BtKind.WEARABLE_COMPUTER, BtKind.STEP_COUNTER, BtKind.HEART_RATE -> DeviceGlyph.WATCH
    BtKind.KEYBOARD, BtKind.KEYBOARD_MOUSE -> DeviceGlyph.KEYBOARD
    BtKind.MOUSE -> DeviceGlyph.MOUSE
    BtKind.GAMEPAD, BtKind.JOYSTICK, BtKind.GAME -> DeviceGlyph.GAMEPAD
    BtKind.PRINTER, BtKind.SCANNER -> DeviceGlyph.PRINTER
    BtKind.CAMERA, BtKind.VIDEO_CAMERA, BtKind.VIDEO_RECORDER, BtKind.IMAGING -> DeviceGlyph.CAMERA
    else -> DeviceGlyph.OTHER
}

/** 设备表：点一行进详情。行的增删、重排滑动。没有设备时整张不显示，也不放占位的话。 */
@Composable
internal fun PairableList(rows: List<BtRow>, onSelect: (String) -> Unit) {
    if (rows.isEmpty()) return
    SlidingSignalList(slides = rememberRowMotion()) {
        rows.forEach { row ->
            // 键是完整地址：重新排序时行跟着设备走
            key(row.key) { SlidingRow { DeviceRow(row) { onSelect(row.key) } } }
        }
    }
}

/** 一行：名称、副行（种类 · 已配对，都没有时写地址尾）、右边信号；不在附近（只是已配对）的信号是「—」。 */
@Composable
private fun DeviceRow(row: BtRow, onClick: () -> Unit) {
    val name = row.name ?: stringResource(R.string.btclassic_unnamed)
    val tail = stringResource(R.string.btclassic_address_tail, row.tail)
    val kind = row.kind?.let { stringResource(kindRes(it)) }
    val bonded = stringResource(R.string.btclassic_bond_bonded).takeIf { row.bonded }
    val facts = listOfNotNull(kind, bonded)
    val rssi = row.rssiDbm?.let(::btSigned)
    val spoken = (listOf(tail) + facts).joinToString("，")
    SignalRow(
        level = row.rssiDbm?.let(::signalFraction),
        title = name,
        caption = facts.ifEmpty { listOf(tail) }.joinToString("\u00A0· "),
        value = rssi ?: stringResource(R.string.value_missing),
        description = if (rssi != null) {
            stringResource(R.string.btclassic_row_description, name, spoken, rssi)
        } else {
            stringResource(R.string.btclassic_row_description_away, name, spoken)
        },
        onClickLabel = stringResource(R.string.btclassic_row_action),
        onClick = onClick,
    )
}

// ── 详情模式 ──

/** 一台可配对设备的详情：信号、剪影和名称，四格参数，服务类和查到的服务各一张卡。 */
@Composable
internal fun PairableDetail(detail: BtDetail) {
    DetailPanel(detail)
    FactCards(detail)
    // 服务类、查到的服务各一张卡；没有的那一张不画，查的时候也不放等待的话
    if (detail.serviceClasses.isNotEmpty()) ServiceClassCard(detail.serviceClasses)
    if (detail.services.isNotEmpty()) ServiceCard(detail.services)
}

/** 主读数区：这台设备最近一次的信号，下面是它的剪影、名称和地址尾。从没在发现里见到过的写「不在附近」。 */
@Composable
private fun DetailPanel(detail: BtDetail) {
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val value = detail.rssiDbm?.let(::btSigned)
    val name = detail.name ?: stringResource(R.string.btclassic_unnamed)
    val away = stringResource(R.string.btclassic_away)
    GraphicPanel(
        containerColor = category.container,
        value = value,
        unit = stringResource(R.string.unit_dbm),
        description = if (value != null) {
            stringResource(R.string.btclassic_detail_description, name, value)
        } else {
            stringResource(R.string.btclassic_detail_description_away, name)
        },
        sentence = away.takeIf { value == null },
    ) {
        Row(
            modifier = Modifier.padding(start = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding, bottom = ToolboxDimens.PanelPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Canvas(Modifier.size(GlyphSize)) { deviceGlyph(glyphOf(detail.kind), Offset.Zero, size.width, colors.ink, category.container) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = typography.unitLarge, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.btclassic_address_tail, detail.tail), style = typography.label, color = category.onContainerSecondary)
            }
        }
    }
}

/** 四格：种类、类型，配对、设备类别。读不到的写「—」（没有连接权限时类型和配对读不到）。 */
@Composable
private fun FactCards(detail: BtDetail) {
    ReadingCardRow {
        ReadingTile(stringResource(R.string.btclassic_fact_kind), null, null, sentence = detail.kind?.let { stringResource(kindRes(it)) })
        ReadingTile(stringResource(R.string.btclassic_fact_type), null, null, sentence = detail.type?.let { stringResource(typeRes(it)) })
    }
    ReadingCardRow {
        ReadingTile(stringResource(R.string.btclassic_fact_bond), null, null, sentence = detail.bond?.let { stringResource(bondRes(it)) })
        ReadingTile(stringResource(R.string.btclassic_fact_cod), null, null, sentence = detail.cod)
    }
}

/** 设备类别里置位的服务类，一个一个标签排开。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServiceClassCard(classes: List<BtServiceClass>) {
    WhiteCard(description = stringResource(R.string.btclassic_classes_description)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            classes.forEach { Tag(stringResource(serviceClassRes(it))) }
        }
    }
}

/** 查到的服务：认得出的写名称，下面是编号；认不出的只有编号或整个 UUID。 */
@Composable
private fun ServiceCard(services: List<BtService>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val dividerColor = colors.background
    WhiteCard(description = stringResource(R.string.btclassic_services_description)) {
        services.forEachIndexed { index, service ->
            val divider = index > 0
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind { if (divider) drawRect(dividerColor, Offset.Zero, Size(size.width, 2.dp.toPx())) }
                    .padding(top = if (divider) 10.dp else 0.dp)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                service.profile?.let { Text(stringResource(profileRes(it)), style = typography.bodyStrong, color = colors.ink) }
                // 完整 UUID 很长，用会换行的 Text（同一个等宽数字样式）：NumericText 是单行裁切
                Text(service.code, style = typography.numericCaption, color = colors.inkSecondary)
            }
        }
    }
}

// ── 共用 ──

/** 白卡片：内边距 16、块间距 10。没有标题，[description] 是读屏念的卡片名。 */
@Composable
private fun WhiteCard(description: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = description }
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.tile)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@StringRes
private fun typeRes(type: BtType): Int = when (type) {
    BtType.CLASSIC -> R.string.btclassic_type_classic
    BtType.DUAL -> R.string.btclassic_type_dual
    BtType.LE -> R.string.btclassic_type_le
}

@StringRes
private fun bondRes(bond: BtBond): Int = when (bond) {
    BtBond.NONE -> R.string.btclassic_bond_none
    BtBond.BONDING -> R.string.btclassic_bond_bonding
    BtBond.BONDED -> R.string.btclassic_bond_bonded
}

@StringRes
private fun serviceClassRes(service: BtServiceClass): Int = when (service) {
    BtServiceClass.LIMITED_DISCOVERABLE -> R.string.btclassic_class_limited
    BtServiceClass.LE_AUDIO -> R.string.btclassic_class_le_audio
    BtServiceClass.POSITIONING -> R.string.btclassic_class_positioning
    BtServiceClass.NETWORKING -> R.string.btclassic_class_networking
    BtServiceClass.RENDERING -> R.string.btclassic_class_rendering
    BtServiceClass.CAPTURING -> R.string.btclassic_class_capturing
    BtServiceClass.OBJECT_TRANSFER -> R.string.btclassic_class_object_transfer
    BtServiceClass.AUDIO -> R.string.btclassic_class_audio
    BtServiceClass.TELEPHONY -> R.string.btclassic_class_telephony
    BtServiceClass.INFORMATION -> R.string.btclassic_class_information
}

@StringRes
private fun kindRes(kind: BtKind): Int = when (kind) {
    BtKind.COMPUTER -> R.string.btclassic_kind_computer
    BtKind.LAPTOP -> R.string.btclassic_kind_laptop
    BtKind.TABLET -> R.string.btclassic_kind_tablet
    BtKind.HANDHELD -> R.string.btclassic_kind_handheld
    BtKind.WEARABLE_COMPUTER -> R.string.btclassic_kind_wearable_computer
    BtKind.PHONE -> R.string.btclassic_kind_phone
    BtKind.CORDLESS_PHONE -> R.string.btclassic_kind_cordless_phone
    BtKind.MODEM -> R.string.btclassic_kind_modem
    BtKind.NETWORK -> R.string.btclassic_kind_network
    BtKind.HEADSET -> R.string.btclassic_kind_headset
    BtKind.HANDSFREE -> R.string.btclassic_kind_handsfree
    BtKind.MICROPHONE -> R.string.btclassic_kind_microphone
    BtKind.SPEAKER -> R.string.btclassic_kind_speaker
    BtKind.PORTABLE_AUDIO -> R.string.btclassic_kind_portable_audio
    BtKind.CAR_AUDIO -> R.string.btclassic_kind_car_audio
    BtKind.SET_TOP_BOX -> R.string.btclassic_kind_set_top_box
    BtKind.HIFI -> R.string.btclassic_kind_hifi
    BtKind.VIDEO_RECORDER -> R.string.btclassic_kind_video_recorder
    BtKind.VIDEO_CAMERA -> R.string.btclassic_kind_video_camera
    BtKind.MONITOR -> R.string.btclassic_kind_monitor
    BtKind.TV -> R.string.btclassic_kind_tv
    BtKind.VIDEO_CONFERENCE -> R.string.btclassic_kind_video_conference
    BtKind.GAME_AUDIO -> R.string.btclassic_kind_game_audio
    BtKind.AUDIO_VIDEO -> R.string.btclassic_kind_audio_video
    BtKind.KEYBOARD -> R.string.btclassic_kind_keyboard
    BtKind.MOUSE -> R.string.btclassic_kind_mouse
    BtKind.KEYBOARD_MOUSE -> R.string.btclassic_kind_keyboard_mouse
    BtKind.JOYSTICK -> R.string.btclassic_kind_joystick
    BtKind.GAMEPAD -> R.string.btclassic_kind_gamepad
    BtKind.REMOTE -> R.string.btclassic_kind_remote
    BtKind.SENSOR -> R.string.btclassic_kind_sensor
    BtKind.DRAWING_TABLET -> R.string.btclassic_kind_drawing_tablet
    BtKind.CARD_READER -> R.string.btclassic_kind_card_reader
    BtKind.PEN -> R.string.btclassic_kind_pen
    BtKind.HANDHELD_SCANNER -> R.string.btclassic_kind_handheld_scanner
    BtKind.GESTURE -> R.string.btclassic_kind_gesture
    BtKind.PERIPHERAL -> R.string.btclassic_kind_peripheral
    BtKind.PRINTER -> R.string.btclassic_kind_printer
    BtKind.SCANNER -> R.string.btclassic_kind_scanner
    BtKind.CAMERA -> R.string.btclassic_kind_camera
    BtKind.DISPLAY -> R.string.btclassic_kind_display
    BtKind.IMAGING -> R.string.btclassic_kind_imaging
    BtKind.WATCH -> R.string.btclassic_kind_watch
    BtKind.PAGER -> R.string.btclassic_kind_pager
    BtKind.JACKET -> R.string.btclassic_kind_jacket
    BtKind.HELMET -> R.string.btclassic_kind_helmet
    BtKind.GLASSES -> R.string.btclassic_kind_glasses
    BtKind.WEARABLE -> R.string.btclassic_kind_wearable
    BtKind.ROBOT -> R.string.btclassic_kind_robot
    BtKind.TOY_VEHICLE -> R.string.btclassic_kind_toy_vehicle
    BtKind.DOLL -> R.string.btclassic_kind_doll
    BtKind.GAME -> R.string.btclassic_kind_game
    BtKind.TOY -> R.string.btclassic_kind_toy
    BtKind.BLOOD_PRESSURE -> R.string.btclassic_kind_blood_pressure
    BtKind.THERMOMETER -> R.string.btclassic_kind_thermometer
    BtKind.SCALE -> R.string.btclassic_kind_scale
    BtKind.GLUCOSE -> R.string.btclassic_kind_glucose
    BtKind.OXIMETER -> R.string.btclassic_kind_oximeter
    BtKind.HEART_RATE -> R.string.btclassic_kind_heart_rate
    BtKind.STEP_COUNTER -> R.string.btclassic_kind_step_counter
    BtKind.HEALTH -> R.string.btclassic_kind_health
}

@StringRes
private fun profileRes(profile: BtProfile): Int = when (profile) {
    BtProfile.SERIAL_PORT -> R.string.btclassic_profile_serial_port
    BtProfile.DIALUP -> R.string.btclassic_profile_dialup
    BtProfile.OBJECT_PUSH -> R.string.btclassic_profile_object_push
    BtProfile.FILE_TRANSFER -> R.string.btclassic_profile_file_transfer
    BtProfile.HEADSET, BtProfile.HEADSET_HS -> R.string.btclassic_profile_headset
    BtProfile.HEADSET_GATEWAY -> R.string.btclassic_profile_headset_gateway
    BtProfile.AUDIO_SOURCE -> R.string.btclassic_profile_audio_source
    BtProfile.AUDIO_SINK -> R.string.btclassic_profile_audio_sink
    BtProfile.ADVANCED_AUDIO -> R.string.btclassic_profile_advanced_audio
    BtProfile.REMOTE_TARGET -> R.string.btclassic_profile_remote_target
    BtProfile.REMOTE_CONTROL -> R.string.btclassic_profile_remote_control
    BtProfile.REMOTE_CONTROLLER -> R.string.btclassic_profile_remote_controller
    BtProfile.PAN_USER -> R.string.btclassic_profile_pan_user
    BtProfile.PAN_ACCESS_POINT -> R.string.btclassic_profile_pan_access_point
    BtProfile.PAN_GROUP -> R.string.btclassic_profile_pan_group
    BtProfile.IMAGING -> R.string.btclassic_profile_imaging
    BtProfile.HANDSFREE -> R.string.btclassic_profile_handsfree
    BtProfile.HANDSFREE_GATEWAY -> R.string.btclassic_profile_handsfree_gateway
    BtProfile.PRINTING -> R.string.btclassic_profile_printing
    BtProfile.HID -> R.string.btclassic_profile_hid
    BtProfile.SIM_ACCESS -> R.string.btclassic_profile_sim_access
    BtProfile.PHONEBOOK_CLIENT -> R.string.btclassic_profile_phonebook_client
    BtProfile.PHONEBOOK_SERVER -> R.string.btclassic_profile_phonebook_server
    BtProfile.PHONEBOOK -> R.string.btclassic_profile_phonebook
    BtProfile.MESSAGE_SERVER -> R.string.btclassic_profile_message_server
    BtProfile.MESSAGE_NOTIFICATION -> R.string.btclassic_profile_message_notification
    BtProfile.MESSAGE -> R.string.btclassic_profile_message
    BtProfile.GNSS, BtProfile.GNSS_SERVER -> R.string.btclassic_profile_gnss
    BtProfile.DEVICE_ID -> R.string.btclassic_profile_device_id
    BtProfile.GENERIC_NETWORKING -> R.string.btclassic_profile_generic_networking
    BtProfile.GENERIC_FILE_TRANSFER -> R.string.btclassic_profile_generic_file_transfer
    BtProfile.GENERIC_AUDIO -> R.string.btclassic_profile_generic_audio
    BtProfile.GENERIC_TELEPHONY -> R.string.btclassic_profile_generic_telephony
    BtProfile.VIDEO_SOURCE, BtProfile.VIDEO_SINK, BtProfile.VIDEO_DISTRIBUTION -> R.string.btclassic_profile_video
    BtProfile.HEALTH, BtProfile.HEALTH_SOURCE, BtProfile.HEALTH_SINK -> R.string.btclassic_profile_health
    BtProfile.GENERIC_ACCESS -> R.string.btclassic_profile_generic_access
    BtProfile.GENERIC_ATTRIBUTE -> R.string.btclassic_profile_generic_attribute
}

// ── 预览 ──

private val previewDevices: BtDevices = emptyMap<String, BtDevice>()
    .seen(BtSighting("00:11:22:33:3A:9F", "客厅音箱", cod = 0x240414, rssiDbm = -52, type = BtType.CLASSIC, bond = BtBond.BONDED), round = 3)
    .seen(BtSighting("00:11:22:33:C0:41", "车载蓝牙", cod = 0x200408, rssiDbm = -67, type = BtType.CLASSIC, bond = BtBond.NONE), round = 3)
    .seen(BtSighting("00:11:22:33:5E:07", "书房的电脑", cod = 0x2A010C, rssiDbm = -74, type = BtType.DUAL, bond = BtBond.NONE), round = 2)
    .seen(BtSighting("00:11:22:33:20:B2", null, cod = 0x002540, rssiDbm = -88, type = BtType.CLASSIC, bond = BtBond.NONE), round = 3)
    .withBonded(
        listOf(
            BtSighting(
                "00:11:22:33:3A:9F", "客厅音箱", cod = 0x240414, type = BtType.CLASSIC,
                uuids = listOf(
                    "0000110b-0000-1000-8000-00805f9b34fb",
                    "0000110e-0000-1000-8000-00805f9b34fb",
                    "0000111e-0000-1000-8000-00805f9b34fb",
                    "8ce255c0-200a-11e0-ac64-0800200c9a66",
                ),
            ),
            BtSighting("00:11:22:33:77:E3", "降噪耳机", cod = 0x240404, type = BtType.DUAL),
            BtSighting("00:11:22:33:12:6C", "旧手机", cod = 0x5A020C, type = BtType.DUAL),
        ),
    )

private val previewSession = BtSession(running = true, round = 3, roundsDone = 2, devices = previewDevices, connect = true)

@Composable
private fun BtClassicPreview(state: BtClassicUiState) {
    ToolboxTheme(reducedMotion = true) {
        BleScanScreen(
            state = BleScanUiState(),
            permission = PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.Granted),
            actions = BleScanActions(),
            tab = BleTab.PAIRABLE,
            pair = state,
        )
    }
}

@Preview(name = "蓝牙扫描 · 可配对 · 列表", widthDp = 390, heightDp = 1100)
@Composable
private fun BtClassicListPreview() = BtClassicPreview(previewSession.toUi())

@Preview(name = "蓝牙扫描 · 可配对 · 刚开始", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicStartingPreview() = BtClassicPreview(BtSession(running = true, round = 1).toUi())

@Preview(name = "蓝牙扫描 · 可配对 · 没开始、有已配对", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicIdlePreview() = BtClassicPreview(
    BtSession(connect = true, devices = emptyMap<String, BtDevice>().withBonded(listOf(BtSighting("00:11:22:33:77:E3", "降噪耳机", cod = 0x240404)))).toUi(),
)

@Preview(name = "蓝牙扫描 · 可配对 · 详情", widthDp = 390, heightDp = 1100)
@Composable
private fun BtClassicDetailPreview() = BtClassicPreview(previewSession.copy(selected = "00:11:22:33:3A:9F").toUi())

@Preview(name = "蓝牙扫描 · 可配对 · 详情、没有连接权限", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicDetailLimitedPreview() = BtClassicPreview(
    BtSession(
        running = true,
        round = 1,
        devices = emptyMap<String, BtDevice>().seen(BtSighting("00:11:22:33:C0:41", "车载蓝牙", cod = 0x200408, rssiDbm = -67), round = 1),
        selected = "00:11:22:33:C0:41",
    ).toUi(),
)

@Preview(name = "蓝牙扫描 · 可配对 · 蓝牙关着", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicOffPreview() = BtClassicPreview(BtClassicUiState(bluetoothOn = false))

@Preview(name = "蓝牙扫描 · 可配对 · 没能开始", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicFailedPreview() = BtClassicPreview(BtSession(failed = true).toUi())

@Preview(name = "蓝牙扫描 · 可配对 · 窄屏大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun BtClassicLargeFontPreview() = BtClassicPreview(previewSession.toUi())

@Preview(name = "蓝牙扫描 · 可配对 · 详情窄屏大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun BtClassicDetailLargeFontPreview() = BtClassicPreview(previewSession.copy(selected = "00:11:22:33:3A:9F").toUi())
