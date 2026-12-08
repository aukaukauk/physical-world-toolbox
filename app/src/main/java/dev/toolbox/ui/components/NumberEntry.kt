package dev.toolbox.ui.components

import androidx.compose.runtime.Immutable

/**
 * 用 [NumberPad] 改一个数字时，正在输入的那串字符。纯数据、纯函数，单元测试覆盖。
 *
 * 刚点开时 [fresh] 为 true：[text] 是原来的值，像占位字一样等着被换掉，第一下按数字直接替换、按删除清空，
 * 不会接在「440.0」后面。之后按一下加一位、删一位，光标始终在末尾。
 * 这里只管字符怎么增减；范围、取整由调用方在按「完成」时处理。
 *
 * @property text 现在显示的字符，只含数字和最多一个小数点；可能为空（全删掉了）。
 * @property maxDecimals 小数点后最多几位；0 是整数，小数点键不起作用。
 * @property maxLength 最多几个字符，小数点算一个。
 */
@Immutable
data class NumberEntry(
    val text: String,
    val fresh: Boolean = true,
    val maxDecimals: Int = 0,
    val maxLength: Int = 7,
) {
    /** 整段替换时从空的开始，否则接在后面。 */
    private val base: String get() = if (fresh) "" else text

    /** 按了数字键 [d]（0–9）。放不下、小数位够了时不变。 */
    fun digit(d: Int): NumberEntry {
        require(d in 0..9)
        val current = base
        // 开头的「0」后面再按数字：换掉，不留「05」
        if (current == "0") return typed(d.toString())
        val dot = current.indexOf('.')
        if (dot >= 0 && current.length - dot - 1 >= maxDecimals) return this
        if (current.length >= maxLength) return this
        return typed(current + d)
    }

    /** 按了小数点。不许小数、已经有小数点、放不下时不变；开头直接按小数点得「0.」。 */
    fun dot(): NumberEntry {
        if (maxDecimals <= 0) return this
        val current = base
        if ('.' in current) return this
        val next = current.ifEmpty { "0" } + "."
        if (next.length > maxLength) return this
        return typed(next)
    }

    /** 按了删除：刚点开时整段清空，之后删最后一位。 */
    fun back(): NumberEntry = typed(base.dropLast(1))

    private fun typed(next: String) = copy(text = next, fresh = false)
}
