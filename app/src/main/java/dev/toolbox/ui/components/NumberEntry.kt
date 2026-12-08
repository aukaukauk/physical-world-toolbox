package dev.toolbox.ui.components

import androidx.compose.runtime.Immutable

/**
 * 用 [NumberPad] 改一个数字时，正在输入的那串字符。纯数据、纯函数，单元测试覆盖。
 *
 * 刚点开时 [fresh] 为 true：[text] 是原来的值，像占位字一样等着被换掉，第一下按数字直接替换、按删除清空，
 * 不会接在「440.0」后面。之后按一下加一位、删一位，光标始终在末尾。
 * 这里只管字符怎么增减；范围、取整由调用方在按「完成」时处理。
 *
 * 正负号不在 [text] 里，单独记在 [negative]：
 * - 范围全在零以下的量（相对满幅的电平 −36…0 dB）固定是负的，键盘上没有正负号键，输「20」就是 −20；
 * - 正负都可能的量把 [signed] 设为 true，键盘上多一个正负号键（[toggleSign]）。
 *
 * @property text 现在显示的数字部分，只含数字和最多一个小数点，不含负号；可能为空（全删掉了）。
 * @property maxDecimals 小数点后最多几位；0 是整数，小数点键不起作用。
 * @property maxLength 最多几个字符，小数点算一个，负号不算。
 * @property negative 这个数是负的。
 * @property signed 可以用正负号键改 [negative]。
 */
@Immutable
data class NumberEntry(
    val text: String,
    val fresh: Boolean = true,
    val maxDecimals: Int = 0,
    val maxLength: Int = 7,
    val negative: Boolean = false,
    val signed: Boolean = false,
) {
    /** 整段替换时从空的开始，否则接在后面。 */
    private val base: String get() = if (fresh) "" else text

    /** 显示出来的样子：负数前面加「−」（U+2212）。 */
    val display: String get() = if (negative) MINUS + text else text

    /** 输入的数；空的、只有一个小数点这类认不出来的是 null。「−0」算 0。 */
    val value: Double?
        get() {
            val magnitude = text.toDoubleOrNull() ?: return null
            if (!magnitude.isFinite()) return null
            return if (negative && magnitude != 0.0) -magnitude else magnitude
        }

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

    /** 按了正负号键：只换符号，数字不动，也不算开始输入。[signed] 为 false 时不变。 */
    fun toggleSign(): NumberEntry = if (signed) copy(negative = !negative) else this

    private fun typed(next: String) = copy(text = next, fresh = false)

    companion object {
        /** 负号：U+2212，和读数里的一样。 */
        const val MINUS = "−"

        /**
         * 从一个范围在 [min]..[max] 里的值开始输入：[shown] 是它现在显示的数字（可以带「−」或「-」，这里拆掉）。
         * 范围全在零以下时固定为负；跨零时给正负号键。
         */
        fun of(shown: String, min: Double, max: Double, maxDecimals: Int = 0, maxLength: Int = 7): NumberEntry {
            val minus = shown.startsWith(MINUS) || shown.startsWith("-")
            val crossesZero = min < 0 && max > 0
            return NumberEntry(
                text = if (minus) shown.drop(1) else shown,
                maxDecimals = maxDecimals,
                maxLength = maxLength,
                negative = if (crossesZero) minus else max <= 0 && min < 0,
                signed = crossesZero,
            )
        }
    }
}
