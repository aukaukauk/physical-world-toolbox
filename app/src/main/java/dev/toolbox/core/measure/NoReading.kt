package dev.toolbox.core.measure

/**
 * 纯计算的格式化函数遇到 NaN / 无穷大时返回的文字，表示「无读数」。
 * 和界面上的 `R.string.value_missing` 一致；纯函数里拿不到资源，所以在这里写一份。
 */
const val NO_READING_TEXT = "—"
