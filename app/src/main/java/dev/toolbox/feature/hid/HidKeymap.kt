package dev.toolbox.feature.hid

/*
 * 字符到键盘用途编号（HID Usage Tables 第 10 章，美式键盘布局）的映射，以及翻页、触摸板手势、多媒体用到的几个编号。
 * 纯函数，单元测试覆盖。只映射可打印 ASCII、回车和 Tab；组合键和别的功能键在脚本里（DuckyScript）。
 */

/** 一次按键：修饰键位和按键的用途编号。 */
data class Keystroke(val modifiers: Int, val usage: Int)

/** 键盘页里用到的几个功能键。 */
object HidKeys {
    const val D = 0x07
    const val ENTER = 0x28
    const val ESCAPE = 0x29
    const val TAB = 0x2B
    const val SPACE = 0x2C
    const val MINUS = 0x2D
    const val EQUALS = 0x2E
    const val PERIOD = 0x37
    const val F5 = 0x3E
    const val PRINT_SCREEN = 0x46
    const val PAGE_UP = 0x4B
    const val PAGE_DOWN = 0x4E
    const val ARROW_RIGHT = 0x4F
    const val ARROW_LEFT = 0x50
    const val ARROW_DOWN = 0x51
    const val ARROW_UP = 0x52
}

/** 多媒体键（Consumer 页）的用途编号。 */
object ConsumerKeys {
    const val PLAY_PAUSE = 0xCD
    const val NEXT_TRACK = 0xB5
    const val PREVIOUS_TRACK = 0xB6
    const val VOLUME_UP = 0xE9
    const val VOLUME_DOWN = 0xEA
    const val MUTE = 0xE2

    /** Mac、iPad 键盘上的 Globe（fn）。 */
    const val GLOBE = 0x29D
}

/** 一次最多发多少个字符。 */
const val MAX_TYPING_CHARS = 500

/**
 * 符号键：不按 Shift 时的字符、按 Shift 时的字符、用途编号。顺序同美式键盘从左到右、从上到下。
 */
private val SYMBOL_KEYS = listOf(
    Triple('-', '_', 0x2D),
    Triple('=', '+', 0x2E),
    Triple('[', '{', 0x2F),
    Triple(']', '}', 0x30),
    Triple('\\', '|', 0x31),
    Triple(';', ':', 0x33),
    Triple('\'', '"', 0x34),
    Triple('`', '~', 0x35),
    Triple(',', '<', 0x36),
    Triple('.', '>', 0x37),
    Triple('/', '?', 0x38),
)

/** 数字键上按 Shift 得到的符号，下标 0 是数字 1 那个键，最后一个是 0。 */
private const val SHIFTED_DIGITS = "!@#$%^&*()"

/** 字符在美式键盘上怎么按出来；发不了的（中文、控制字符、0x7F 以上）为 null。 */
fun asciiKeystroke(c: Char): Keystroke? {
    when (c) {
        in 'a'..'z' -> return Keystroke(0, 0x04 + (c - 'a'))
        in 'A'..'Z' -> return Keystroke(MODIFIER_LEFT_SHIFT, 0x04 + (c - 'A'))
        in '1'..'9' -> return Keystroke(0, 0x1E + (c - '1'))
        '0' -> return Keystroke(0, 0x27)
        ' ' -> return Keystroke(0, HidKeys.SPACE)
        '\n' -> return Keystroke(0, HidKeys.ENTER)
        '\t' -> return Keystroke(0, HidKeys.TAB)
    }
    val digit = SHIFTED_DIGITS.indexOf(c)
    if (digit >= 0) return Keystroke(MODIFIER_LEFT_SHIFT, 0x1E + digit)
    for ((plain, shifted, usage) in SYMBOL_KEYS) {
        if (c == plain) return Keystroke(0, usage)
        if (c == shifted) return Keystroke(MODIFIER_LEFT_SHIFT, usage)
    }
    return null
}

/** 一次按键的两条键盘报告：按下、松开。 */
fun keystrokeReports(stroke: Keystroke): List<ByteArray> =
    listOf(keyboardReport(stroke.modifiers, stroke.usage), keyboardReport(0, 0))

/** 一段文字要发的全部键盘报告，每个字符一按一松；发不了的字符跳过。 */
fun typingReports(text: String): List<ByteArray> =
    text.mapNotNull(::asciiKeystroke).flatMap(::keystrokeReports)

/** 一段文字里有几个字符发得出去。 */
fun typeableCount(text: String): Int = text.count { asciiKeystroke(it) != null }
