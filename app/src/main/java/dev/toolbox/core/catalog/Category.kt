package dev.toolbox.core.catalog

import androidx.annotation.StringRes
import dev.toolbox.R

/**
 * 工具层的七个分类，顺序即 PRD「信息架构」里的顺序，首页色块按这个顺序排。
 *
 * 分类色不放在这里：目录里不出现任何界面类型，颜色由 `ui/theme` 按分类映射。
 *
 * @property hasEmitColumn 分类页是否分「测量 / 发出」两栏（光与色、声音、无线信号）。
 */
enum class Category(
    @StringRes val title: Int,
    @StringRes val question: Int,
    val hasEmitColumn: Boolean,
) {
    LIGHT_COLOR(R.string.category_light_color, R.string.category_light_color_question, true),
    SOUND(R.string.category_sound, R.string.category_sound_question, true),
    MOTION(R.string.category_motion, R.string.category_motion_question, false),
    SIZE_ANGLE(R.string.category_size_angle, R.string.category_size_angle_question, false),
    POSITION(R.string.category_position, R.string.category_position_question, false),
    WIRELESS(R.string.category_wireless, R.string.category_wireless_question, true),
    DEVICE(R.string.category_device, R.string.category_device_question, false),
}

/** 工具的方向：测量还是输出。NFC 两者都有。 */
enum class Direction(@StringRes val title: Int) {
    MEASURE(R.string.direction_measure),
    EMIT(R.string.direction_emit),
}
