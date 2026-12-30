package dev.toolbox.feature.checkup

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.Tool
import dev.toolbox.core.catalog.ToolCatalog

/** 体检报告里硬件的分组，顺序即显示顺序。 */
enum class HardwareGroup(@StringRes val title: Int) {
    SENSORS(R.string.checkup_group_sensors),
    SOUND(R.string.checkup_group_sound),
    CAMERA(R.string.checkup_group_camera),
    RADIO(R.string.checkup_group_radio),
    BODY(R.string.checkup_group_body),
}

/** 一项硬件：本机有没有；没有的话哪些工具因此用不了。 */
data class CheckupItem(val hardware: Hardware, val present: Boolean, val blocked: List<Tool> = emptyList())

data class CheckupGroup(val group: HardwareGroup, val items: List<CheckupItem>) {
    val presentCount: Int get() = items.count { it.present }
}

/**
 * 体检结果。只看系统声明了哪些硬件（启动时 `HardwareProbe` 查到的），不打开任何硬件、不要权限。
 *
 * @property groups 目录里有工具用到的硬件，按组列出；没有工具用到的硬件不列。
 * @property totalTools 目录里的工具总数。
 * @property unsupported 本机缺硬件的工具，按目录顺序。
 */
data class CheckupReport(val groups: List<CheckupGroup>, val totalTools: Int, val unsupported: List<Tool>) {
    val supportedTools: Int get() = totalTools - unsupported.size

    /** 本机没有的硬件，按组的顺序。 */
    val missing: List<CheckupItem> get() = groups.flatMap { g -> g.items.filterNot { it.present } }
}

/** 从目录和本机硬件生成体检结果。纯函数，单元测试覆盖。 */
fun buildCheckupReport(catalog: ToolCatalog, present: Set<Hardware>): CheckupReport {
    // 每条要求只核对一次。按目录顺序把缺项记在对应的硬件下，多个备选项满足一项就不会阻挡工具。
    val used = BooleanArray(Hardware.entries.size)
    val blocked = arrayOfNulls<MutableList<Tool>>(Hardware.entries.size)
    val unsupported = mutableListOf<Tool>()
    for (tool in catalog.all) {
        var supported = true
        for (requirement in tool.requires) {
            val missing = !requirement.isMetBy(present)
            if (missing) supported = false
            for (hardware in requirement.anyOf) {
                val i = hardware.ordinal
                used[i] = true
                if (missing) {
                    val tools = blocked[i] ?: ArrayList<Tool>().also { blocked[i] = it }
                    if (tools.lastOrNull() !== tool) tools.add(tool)
                }
            }
        }
        if (!supported) unsupported.add(tool)
    }
    val groups = HardwareGroup.entries.mapNotNull { group ->
        val items = buildList {
            for (hardware in Hardware.entries) {
                val i = hardware.ordinal
                if (used[i] && hardware.group == group) {
                    add(CheckupItem(hardware, hardware in present, blocked[i] ?: emptyList()))
                }
            }
        }
        if (items.isEmpty()) null else CheckupGroup(group, items)
    }
    return CheckupReport(groups, catalog.all.size, unsupported)
}

internal val Hardware.group: HardwareGroup
    get() = when (this) {
        Hardware.ACCELEROMETER, Hardware.LINEAR_ACCELERATION, Hardware.GRAVITY, Hardware.GYROSCOPE,
        Hardware.ROTATION_VECTOR, Hardware.MAGNETOMETER, Hardware.LIGHT, Hardware.BAROMETER,
        Hardware.PROXIMITY, Hardware.TOF, Hardware.STEP_COUNTER, Hardware.VENDOR_SENSORS,
        -> HardwareGroup.SENSORS

        Hardware.MICROPHONE, Hardware.SPEAKER, Hardware.VIBRATOR -> HardwareGroup.SOUND

        Hardware.CAMERA, Hardware.BACK_CAMERA, Hardware.FLASH -> HardwareGroup.CAMERA

        Hardware.GNSS, Hardware.WIFI, Hardware.WIFI_RTT, Hardware.BLUETOOTH_LE, Hardware.BLUETOOTH_CLASSIC,
        Hardware.BLUETOOTH_CS, Hardware.NFC, Hardware.NFC_HCE, Hardware.CONSUMER_IR, Hardware.UWB,
        Hardware.TELEPHONY,
        -> HardwareGroup.RADIO

        Hardware.USB_HOST, Hardware.BATTERY -> HardwareGroup.BODY
    }

@get:StringRes
internal val Hardware.label: Int
    get() = when (this) {
        Hardware.ACCELEROMETER -> R.string.checkup_hardware_accelerometer
        Hardware.LINEAR_ACCELERATION -> R.string.checkup_hardware_linear_acceleration
        Hardware.GRAVITY -> R.string.checkup_hardware_gravity
        Hardware.GYROSCOPE -> R.string.checkup_hardware_gyroscope
        Hardware.ROTATION_VECTOR -> R.string.checkup_hardware_rotation_vector
        Hardware.MAGNETOMETER -> R.string.checkup_hardware_magnetometer
        Hardware.LIGHT -> R.string.checkup_hardware_light
        Hardware.BAROMETER -> R.string.checkup_hardware_barometer
        Hardware.PROXIMITY -> R.string.checkup_hardware_proximity
        Hardware.TOF -> R.string.checkup_hardware_tof
        Hardware.STEP_COUNTER -> R.string.checkup_hardware_step_counter
        Hardware.VENDOR_SENSORS -> R.string.checkup_hardware_vendor_sensors
        Hardware.MICROPHONE -> R.string.checkup_hardware_microphone
        Hardware.SPEAKER -> R.string.checkup_hardware_speaker
        Hardware.VIBRATOR -> R.string.checkup_hardware_vibrator
        Hardware.CAMERA -> R.string.checkup_hardware_camera
        Hardware.BACK_CAMERA -> R.string.checkup_hardware_back_camera
        Hardware.FLASH -> R.string.checkup_hardware_flash
        Hardware.GNSS -> R.string.checkup_hardware_gnss
        Hardware.WIFI -> R.string.checkup_hardware_wifi
        Hardware.WIFI_RTT -> R.string.checkup_hardware_wifi_rtt
        Hardware.BLUETOOTH_LE -> R.string.checkup_hardware_bluetooth_le
        Hardware.BLUETOOTH_CLASSIC -> R.string.checkup_hardware_bluetooth_classic
        Hardware.BLUETOOTH_CS -> R.string.checkup_hardware_bluetooth_cs
        Hardware.NFC -> R.string.checkup_hardware_nfc
        Hardware.NFC_HCE -> R.string.checkup_hardware_nfc_hce
        Hardware.CONSUMER_IR -> R.string.checkup_hardware_consumer_ir
        Hardware.UWB -> R.string.checkup_hardware_uwb
        Hardware.TELEPHONY -> R.string.checkup_hardware_telephony
        Hardware.USB_HOST -> R.string.checkup_hardware_usb_host
        Hardware.BATTERY -> R.string.checkup_hardware_battery
    }

/**
 * 图标格子里的一格。同一块硬件的几种说法并成一格：重力、旋转向量是加速度计和陀螺仪算出来的，不单列；
 * 低功耗蓝牙和经典蓝牙是同一颗芯片，卡模拟是 NFC 的一项功能。缺了哪一样、挡住哪些工具，看 [CheckupReport.missing]，那里不合并。
 */
enum class HardwareCell(@StringRes val label: Int, val anyOf: Set<Hardware>) {
    ACCELEROMETER(R.string.checkup_cell_accelerometer, setOf(Hardware.ACCELEROMETER)),
    GYROSCOPE(R.string.checkup_hardware_gyroscope, setOf(Hardware.GYROSCOPE)),
    MAGNETOMETER(R.string.checkup_cell_magnetometer, setOf(Hardware.MAGNETOMETER)),
    LIGHT(R.string.checkup_cell_light, setOf(Hardware.LIGHT)),
    BAROMETER(R.string.checkup_cell_barometer, setOf(Hardware.BAROMETER)),
    STEP_COUNTER(R.string.checkup_cell_step_counter, setOf(Hardware.STEP_COUNTER)),
    TOF(R.string.checkup_cell_tof, setOf(Hardware.TOF)),
    MICROPHONE(R.string.checkup_hardware_microphone, setOf(Hardware.MICROPHONE)),
    SPEAKER(R.string.checkup_hardware_speaker, setOf(Hardware.SPEAKER)),
    VIBRATOR(R.string.checkup_cell_vibrator, setOf(Hardware.VIBRATOR)),
    CAMERA(R.string.checkup_hardware_camera, setOf(Hardware.BACK_CAMERA)),
    GNSS(R.string.checkup_cell_gnss, setOf(Hardware.GNSS)),
    TELEPHONY(R.string.checkup_cell_telephony, setOf(Hardware.TELEPHONY)),
    WIFI(R.string.checkup_hardware_wifi, setOf(Hardware.WIFI)),
    WIFI_RTT(R.string.checkup_cell_wifi_rtt, setOf(Hardware.WIFI_RTT)),
    BLUETOOTH(R.string.checkup_cell_bluetooth, setOf(Hardware.BLUETOOTH_LE, Hardware.BLUETOOTH_CLASSIC)),
    NFC(R.string.checkup_hardware_nfc, setOf(Hardware.NFC)),
    CONSUMER_IR(R.string.checkup_cell_consumer_ir, setOf(Hardware.CONSUMER_IR)),
    USB_HOST(R.string.checkup_cell_usb_host, setOf(Hardware.USB_HOST)),
    BATTERY(R.string.checkup_hardware_battery, setOf(Hardware.BATTERY)),
}

/** 格子里要画的和本机有没有，本机没有的排在最后，两边各自按 [HardwareCell] 的顺序。没有工具用到的硬件不画，和报告一致。 */
fun CheckupReport.cells(): List<Pair<HardwareCell, Boolean>> {
    val items = arrayOfNulls<CheckupItem>(Hardware.entries.size)
    for (group in groups) for (item in group.items) items[item.hardware.ordinal] = item

    // 按枚举顺序分两组，先有后缺，省去每格的小列表和最后的排序。
    val present = ArrayList<Pair<HardwareCell, Boolean>>()
    val missing = ArrayList<Pair<HardwareCell, Boolean>>()
    for (cell in HardwareCell.entries) {
        var used = false
        var found = false
        for (hardware in cell.anyOf) {
            val item = items[hardware.ordinal] ?: continue
            used = true
            if (item.present) {
                found = true
                break
            }
        }
        if (found) present.add(cell to true) else if (used) missing.add(cell to false)
    }
    present.addAll(missing)
    return present
}

/** 硬件体检页的两栏。 */
enum class CheckupTab { HARDWARE, SOUND }

/** 首次启动流程的三步。 */
enum class OnboardingPhase { INTRO, CHECKING, REPORT }

/**
 * @property checkedGroups 体检中已经查完的组数（报告里从前往后数），界面一组一组亮出结果。
 */
data class OnboardingUiState(
    val phase: OnboardingPhase,
    val report: CheckupReport,
    val checkedGroups: Int = 0,
)
