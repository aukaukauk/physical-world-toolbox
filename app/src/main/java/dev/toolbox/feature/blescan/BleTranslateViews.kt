package dev.toolbox.feature.blescan

import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.toolbox.R
import dev.toolbox.feature.blescan.translate.BleFact
import dev.toolbox.feature.blescan.translate.BleKind
import dev.toolbox.feature.blescan.translate.BleKindGroup
import dev.toolbox.feature.blescan.translate.BleOrigin
import dev.toolbox.feature.blescan.translate.BleTranslation
import dev.toolbox.feature.blescan.translate.FactLabel
import dev.toolbox.feature.blescan.translate.FactUnit
import dev.toolbox.feature.blescan.translate.FactValue
import dev.toolbox.feature.blescan.translate.ValueCode
import dev.toolbox.feature.blescan.translate.formatDecimal
import dev.toolbox.ui.theme.ToolboxTheme

/*
 * 广播翻译在蓝牙扫描页上的样子：详情里「这是什么设备」那张卡、列表行里跟在名称后面的读数，
 * 以及翻译里各个枚举对应的文案。
 */

/**
 * 「这是什么设备」：认出来的每一种一块（名称、来源、「标签：值」各一行）；一样也没认出时一句说明。
 * 底部固定一行提醒格式可能对不上。
 */
@Composable
internal fun TranslationCard(translations: List<BleTranslation>) {
    WhiteCard {
        Header(stringResource(R.string.blescan_tr_card_title), null)
        if (translations.isEmpty()) {
            EmptyLine(stringResource(R.string.blescan_tr_none))
        } else {
            translations.forEach { t ->
                val lines = buildList {
                    t.facts.forEach { add(stringResource(R.string.blescan_tr_line, stringResource(labelRes(it.label)), factValueText(it.value))) }
                    if (t.unreadable) add(stringResource(R.string.blescan_tr_encrypted))
                }
                ItemBlock(t.title, stringResource(originRes(t.origin)), lines)
                if (t.kind == BleKind.AURACAST) EmptyLine(stringResource(R.string.blescan_aura_listen_note))
            }
        }
        Text(stringResource(R.string.blescan_tr_footnote), style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
    }
}

/** 列表行里的一项读数：「左 90%」「温度 23.4 °C」；跟踪器状态只写状态本身。 */
@Composable
internal fun rowFactText(fact: BleFact): String {
    val value = factValueText(fact.value)
    if (fact.label == FactLabel.BROADCAST_NAME) return stringResource(R.string.blescan_aura_row_name, value)
    val label = rowLabelRes(fact.label) ?: return value
    return stringResource(R.string.blescan_tr_row_fact, stringResource(label), value)
}

@Composable
internal fun factValueText(value: FactValue): String = when (value) {
    is FactValue.Text -> value.text
    is FactValue.Code -> stringResource(codeRes(value.code))
    is FactValue.Quantity -> stringResource(unitRes(value.unit), formatDecimal(value.value, value.decimals))
    is FactValue.Level -> {
        val level = value.percent?.let { stringResource(R.string.blescan_tr_percent, it) } ?: stringResource(R.string.blescan_tr_unknown)
        if (value.charging) stringResource(R.string.blescan_tr_charging, level) else level
    }
}

/** 「种类」筛选每一档的文案；null 是「全部」。不在筛选里的组为 null。 */
@StringRes
internal fun groupRes(group: BleKindGroup?): Int? = when (group) {
    null -> R.string.blescan_all
    BleKindGroup.AUDIO -> R.string.blescan_tr_group_audio
    BleKindGroup.TRACKER -> R.string.blescan_tr_group_tracker
    BleKindGroup.SENSOR -> R.string.blescan_tr_group_sensor
    BleKindGroup.BROADCAST_AUDIO -> R.string.blescan_aura_group
    BleKindGroup.OTHER -> null
}

@StringRes
internal fun originRes(origin: BleOrigin): Int = when (origin) {
    BleOrigin.APPLE -> R.string.blescan_tr_origin_apple
    BleOrigin.GOOGLE -> R.string.blescan_tr_origin_google
    BleOrigin.MICROSOFT -> R.string.blescan_tr_origin_microsoft
    BleOrigin.SAMSUNG -> R.string.blescan_tr_origin_samsung
    BleOrigin.XIAOMI -> R.string.blescan_tr_origin_xiaomi
    BleOrigin.BTHOME -> R.string.blescan_tr_origin_bthome
    BleOrigin.BLUETOOTH_SIG -> R.string.blescan_tr_origin_sig
    BleOrigin.DULT -> R.string.blescan_tr_origin_dult
    BleOrigin.TILE -> R.string.blescan_tr_origin_tile
    BleOrigin.CHIPOLO -> R.string.blescan_tr_origin_chipolo
    BleOrigin.PEBBLEBEE -> R.string.blescan_tr_origin_pebblebee
    BleOrigin.APPLE_GOOGLE -> R.string.blescan_tr_origin_apple_google
    BleOrigin.DRONE_ID -> R.string.blescan_tr_origin_drone
}

@StringRes
internal fun labelRes(label: FactLabel): Int = when (label) {
    FactLabel.LEFT -> R.string.blescan_tr_label_left
    FactLabel.RIGHT -> R.string.blescan_tr_label_right
    FactLabel.CASE -> R.string.blescan_tr_label_case
    FactLabel.BATTERY -> R.string.blescan_tr_label_battery
    FactLabel.STATE -> R.string.blescan_tr_label_state
    FactLabel.MODEL -> R.string.blescan_tr_label_model
    FactLabel.MODEL_NAME -> R.string.blescan_tr_label_model_name
    FactLabel.PAIRING -> R.string.blescan_tr_label_pairing
    FactLabel.NAME -> R.string.blescan_tr_label_name
    FactLabel.ADVERT_TYPE -> R.string.blescan_tr_label_advert_type
    FactLabel.PRODUCT_ID -> R.string.blescan_tr_label_product
    FactLabel.TEMPERATURE -> R.string.blescan_tr_label_temperature
    FactLabel.HUMIDITY -> R.string.blescan_tr_label_humidity
    FactLabel.PRESSURE -> R.string.blescan_tr_label_pressure
    FactLabel.ILLUMINANCE -> R.string.blescan_tr_label_illuminance
    FactLabel.VOLTAGE -> R.string.blescan_tr_label_voltage
    FactLabel.CO2 -> R.string.blescan_tr_label_co2
    FactLabel.PM25 -> R.string.blescan_tr_label_pm25
    FactLabel.DOOR -> R.string.blescan_tr_label_door
    FactLabel.WINDOW -> R.string.blescan_tr_label_window
    FactLabel.OPENING -> R.string.blescan_tr_label_opening
    FactLabel.MOTION -> R.string.blescan_tr_label_motion
    FactLabel.OCCUPANCY -> R.string.blescan_tr_label_occupancy
    FactLabel.BUTTON -> R.string.blescan_tr_label_button
    FactLabel.URL -> R.string.blescan_tr_label_url
    FactLabel.FRAME -> R.string.blescan_tr_label_frame
    FactLabel.UUID -> R.string.blescan_tr_label_uuid
    FactLabel.MAJOR -> R.string.blescan_tr_label_major
    FactLabel.MINOR -> R.string.blescan_tr_label_minor
    FactLabel.MEASURED_POWER -> R.string.blescan_tr_label_measured_power
    FactLabel.NETWORK_ID -> R.string.blescan_tr_label_network
    FactLabel.DATA -> R.string.blescan_tr_label_data
    FactLabel.DETAILS -> R.string.blescan_tr_label_details
    FactLabel.BROADCAST_NAME -> R.string.blescan_aura_name
    FactLabel.ENCRYPTED -> R.string.blescan_aura_encrypted
    FactLabel.QUALITY -> R.string.blescan_aura_quality
    FactLabel.BROADCAST_ID -> R.string.blescan_aura_id
    FactLabel.PROGRAM -> R.string.blescan_aura_program
    FactLabel.LANGUAGE -> R.string.blescan_aura_language
    FactLabel.PERIODIC_INTERVAL -> R.string.blescan_aura_interval
}

/** 行里的标签：耳机电量用短的「左 / 右 / 盒」，跟踪器状态不带标签（null），其余同详情。 */
@StringRes
internal fun rowLabelRes(label: FactLabel): Int? = when (label) {
    FactLabel.LEFT -> R.string.blescan_tr_row_left
    FactLabel.RIGHT -> R.string.blescan_tr_row_right
    FactLabel.CASE -> R.string.blescan_tr_row_case
    FactLabel.STATE -> null
    else -> labelRes(label)
}

@StringRes
internal fun codeRes(code: ValueCode): Int = when (code) {
    ValueCode.YES -> R.string.blescan_tr_yes
    ValueCode.NO -> R.string.blescan_tr_no
    ValueCode.OPEN -> R.string.blescan_tr_open
    ValueCode.CLOSED -> R.string.blescan_tr_closed
    ValueCode.DETECTED -> R.string.blescan_tr_detected
    ValueCode.CLEAR -> R.string.blescan_tr_clear
    ValueCode.PRESSED -> R.string.blescan_tr_pressed
    ValueCode.SEPARATED -> R.string.blescan_tr_separated
    ValueCode.NEAR_OWNER -> R.string.blescan_tr_near_owner
    ValueCode.STATE_UNKNOWN -> R.string.blescan_tr_state_unknown
    ValueCode.BATTERY_FULL -> R.string.blescan_tr_battery_full
    ValueCode.BATTERY_MEDIUM -> R.string.blescan_tr_battery_medium
    ValueCode.BATTERY_LOW -> R.string.blescan_tr_battery_low
    ValueCode.BATTERY_CRITICAL -> R.string.blescan_tr_battery_critical
    ValueCode.NEEDS_NETWORK -> R.string.blescan_tr_needs_network
    ValueCode.SEE_DRONE_ID -> R.string.blescan_tr_see_drone_id
    ValueCode.UNKNOWN -> R.string.blescan_tr_unknown
    ValueCode.QUALITY_STANDARD -> R.string.blescan_aura_quality_standard
    ValueCode.QUALITY_HIGH -> R.string.blescan_aura_quality_high
    ValueCode.QUALITY_BOTH -> R.string.blescan_aura_quality_both
    ValueCode.QUALITY_NONE -> R.string.blescan_aura_quality_none
}

@StringRes
internal fun unitRes(unit: FactUnit): Int = when (unit) {
    FactUnit.CELSIUS -> R.string.blescan_tr_unit_celsius
    FactUnit.PERCENT -> R.string.blescan_tr_unit_percent
    FactUnit.HECTOPASCAL -> R.string.blescan_tr_unit_hpa
    FactUnit.LUX -> R.string.blescan_tr_unit_lux
    FactUnit.VOLT -> R.string.blescan_tr_unit_volt
    FactUnit.PPM -> R.string.blescan_tr_unit_ppm
    FactUnit.MICROGRAM_PER_M3 -> R.string.blescan_tr_unit_ugm3
    FactUnit.DBM -> R.string.blescan_tr_unit_dbm
    FactUnit.MILLISECOND_APPROX -> R.string.blescan_aura_interval_value
}
