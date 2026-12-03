package dev.toolbox.core.catalog

import androidx.annotation.StringRes
import dev.toolbox.R

/**
 * 工具层的七个分类，顺序即 PRD「信息架构」里的顺序，首页色块按这个顺序排。
 *
 * 分类色不放在这里：目录里不出现任何界面类型，颜色由 `ui/theme` 按分类映射。
 * 分类页怎么分栏见 [ToolCatalog.sections]。
 */
enum class Category(@StringRes val title: Int) {
    LIGHT_COLOR(R.string.category_light_color),
    SOUND(R.string.category_sound),
    MOTION(R.string.category_motion),
    SIZE_ANGLE(R.string.category_size_angle),
    POSITION(R.string.category_position),
    WIRELESS(R.string.category_wireless),
    DEVICE(R.string.category_device),
}

/** 工具的方向：测量还是输出。NFC 两者都有。 */
enum class Direction(@StringRes val title: Int) {
    MEASURE(R.string.direction_measure),
    EMIT(R.string.direction_emit),
}
