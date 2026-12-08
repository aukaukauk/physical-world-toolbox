package dev.toolbox.core.catalog

import androidx.annotation.StringRes
import dev.toolbox.R

/**
 * 工具层的七个分类，顺序即首页色块的顺序（两列排，设备本体单独一行横跨两列放在最后，
 * 所以「综合」落在网格的右下角）。
 *
 * 分类按手机上的硬件和物理通道分，名字也照这个取：光学、声学、惯性、定位、射频。惯性传感器的工具都在「惯性」，
 * 靠声音、无线电测距的跟着「声学」「射频」走；不归哪一种硬件的（屏幕上的尺子、随机数这类）放在「综合」。
 *
 * 分类色不放在这里：目录里不出现任何界面类型，颜色由 `ui/theme` 按分类映射。
 * 分类页怎么分栏见 [ToolCatalog.sections]。
 */
enum class Category(@StringRes val title: Int) {
    LIGHT_COLOR(R.string.category_light_color),
    SOUND(R.string.category_sound),
    MOTION(R.string.category_motion),
    POSITION(R.string.category_position),
    WIRELESS(R.string.category_wireless),
    OTHER(R.string.category_other),
    DEVICE(R.string.category_device),
}

/** 工具的方向：测量还是输出。NFC 两者都有。 */
enum class Direction(@StringRes val title: Int) {
    MEASURE(R.string.direction_measure),
    EMIT(R.string.direction_emit),
}
