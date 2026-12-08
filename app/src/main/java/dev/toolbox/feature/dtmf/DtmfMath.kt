package dev.toolbox.feature.dtmf

/**
 * 十六个按键，按键盘上的位置排：一行四个，[ordinal] = 行 × 4 + 列。
 * 每个键是两个音叠在一起：行定低频（[lowHz]），列定高频（[highHz]）。
 */
enum class DtmfKey(val label: Char) {
    ONE('1'), TWO('2'), THREE('3'), A('A'),
    FOUR('4'), FIVE('5'), SIX('6'), B('B'),
    SEVEN('7'), EIGHT('8'), NINE('9'), C('C'),
    STAR('*'), ZERO('0'), HASH('#'), D('D'),
    ;

    val row: Int get() = ordinal / DtmfMath.COLUMNS
    val column: Int get() = ordinal % DtmfMath.COLUMNS
    val lowHz: Int get() = DtmfMath.LOW_HZ[row]
    val highHz: Int get() = DtmfMath.HIGH_HZ[column]

    companion object {
        fun of(label: Char): DtmfKey? = entries.firstOrNull { it.label == label }
    }
}

/** 按键音的频率表和按键串的增删。纯函数，单元测试覆盖。 */
object DtmfMath {
    const val COLUMNS = 4

    /** 四行的低频，Hz。 */
    val LOW_HZ = intArrayOf(697, 770, 852, 941)

    /** 四列的高频，Hz。 */
    val HIGH_HZ = intArrayOf(1209, 1336, 1477, 1633)

    /** 按键串最多这么长，再按不再加。 */
    const val MAX_LENGTH = 40

    /** 听到的两个键隔了这么久，中间空一格，当成两串。 */
    const val GROUP_GAP_SECONDS = 2.0

    /** 按顺序播放：每个音这么长，音和音之间停这么长（常见的拨号节奏）。 */
    const val SEQUENCE_TONE_SECONDS = 0.1
    const val SEQUENCE_GAP_SECONDS = 0.1

    /** 点一下也至少响这么久，短了对方认不出来。 */
    const val MIN_TONE_SECONDS = 0.08

    /** 串里各段之间的空格。 */
    const val SEPARATOR = ' '

    /**
     * 在 [text] 后面加一个键；已经到 [MAX_LENGTH] 时不变。
     * [gapSeconds] 是离上一个键过了多久：超过 [GROUP_GAP_SECONDS] 先空一格（串是空的时候不空）。自己按的键不传。
     */
    fun append(text: String, key: DtmfKey, gapSeconds: Double = 0.0): String {
        val spaced = if (gapSeconds > GROUP_GAP_SECONDS && text.isNotEmpty() && text.last() != SEPARATOR) text + SEPARATOR else text
        return if (spaced.length >= MAX_LENGTH) text else spaced + key.label
    }

    /** 删掉最后一个键，连同它前面的空格。 */
    fun backspace(text: String): String = text.dropLast(1).trimEnd(SEPARATOR)

    /** 串里的键，按顺序；空格跳过。 */
    fun keysOf(text: String): List<DtmfKey> = text.mapNotNull(DtmfKey::of)

    /**
     * 显示用：[text] 放不下时只留末尾，最前面是省略号。[fits] 说一段字放不放得下（页面按实际排版量）；
     * 整串放得下就原样返回，否则返回放得下的最长的末尾（至少留一个字符），开头的空格去掉。
     */
    fun tailThatFits(text: String, fits: (String) -> Boolean): String {
        if (text.isEmpty() || fits(text)) return text
        var low = 1
        var high = text.length - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (fits(ELLIPSIS + text.takeLast(mid).trimStart())) low = mid else high = mid - 1
        }
        return ELLIPSIS + text.takeLast(low).trimStart()
    }

    private const val ELLIPSIS = "\u2026"
}
