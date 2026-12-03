package dev.toolbox.core.catalog

import androidx.annotation.StringRes
import dev.toolbox.core.permission.AppPermission

/** 47 个工具的标识，顺序即 PRD「功能清单」表格里的顺序。 */
enum class ToolId {
    // 光与色
    LIGHT_METER, COLOR_PICKER, COLOR_TEMPERATURE, EXPOSURE, FLICKER_DETECTOR, MAGNIFIER,
    FLASHLIGHT, COLOR_GENERATOR, STROBE,

    // 声音
    SOUND_LEVEL, PITCH, OSCILLOSCOPE, SPECTRUM, ACOUSTIC_STOPWATCH, REVERB_RT60, TIMEGRAPHER,
    TONE_GENERATOR, NOISE_GENERATOR, METRONOME,

    // 运动与振动
    G_METER, ATTITUDE, VIBRATION_SPECTRUM, PEDOMETER,

    // 尺寸与角度
    RULER, PROTRACTOR, LEVEL, AR_MEASURE, HEIGHT_METER, SONAR, WIFI_RTT, UWB_RANGING,

    // 位置与导航
    COMPASS, GPS, SKY_VIEW, SPEEDOMETER, ALTITUDE_PRESSURE, SUN_MOON, TRACK,

    // 无线信号
    CELLULAR, WIFI_SIGNAL, BLE_SCAN, GATT_BROWSER, NFC, IR_REMOTE,

    // 设备本体
    BATTERY, USB, SENSOR_LIST,
}

/**
 * 工具目录里的一条。只有数据，不含任何界面类型。
 *
 * @property directions 测量 / 输出；NFC 两者都有。分类页分栏用 [primaryDirection]。
 * @property permissions 进入工具就需要的权限。
 * @property optionalPermissions 只有用到某个功能时才需要的权限（例如指南针的真北需要大致位置）。
 * @property sources 读取的数据源，工具页的「原始数据」和数据源页的「用到它的工具」都来自这里。
 * @property requires 硬件要求，全部满足才算本机支持；见 [HardwareRequirement]。
 * @property implemented v0.0.1 是否已实现。没实现的在分类页标「待做」，不可点。
 */
data class Tool(
    val id: ToolId,
    @StringRes val name: Int,
    @StringRes val blurb: Int,
    val category: Category,
    val directions: Set<Direction>,
    val permissions: Set<AppPermission> = emptySet(),
    val optionalPermissions: Set<AppPermission> = emptySet(),
    val sources: List<DataSourceId> = emptyList(),
    val requires: List<HardwareRequirement> = emptyList(),
    val implemented: Boolean = false,
) {
    /** 分类页把工具放进哪一栏：只要能测量就放「测量」栏。 */
    val primaryDirection: Direction
        get() = if (Direction.MEASURE in directions) Direction.MEASURE else Direction.EMIT

    /** 在给定的硬件集合上是否可用。 */
    fun isSupportedOn(present: Set<Hardware>): Boolean = requires.all { it.isMetBy(present) }
}
