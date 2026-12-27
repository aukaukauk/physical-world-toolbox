package dev.toolbox.feature.hid

/*
 * 按键脚本的解析：和 Flipper Zero 的 BadUSB 用同一种写法（DuckyScript 1.0 加它公开文档里列的扩展命令），同一个 .txt 两边都能用。
 * 照公开的格式说明写，没有用它的代码。纯函数，单元测试覆盖。
 *
 * 命令名区分大小写，和 Flipper 一样：小写的命令它不认，这里也不认，免得写出来的脚本拿过去跑不了。
 */

/** 脚本里一行要做的事。 */
sealed interface DuckyOp {
    /** 空行和 REM 注释。 */
    data object Note : DuckyOp

    /** 做不到、跑的时候跳过的命令（改设备身份的 ID、BLE_ID、BT_ID）。 */
    data object Skipped : DuckyOp

    /** 不认识的命令或写错的参数：整份脚本不能运行。 */
    data object Unknown : DuckyOp

    data class Delay(val millis: Long) : DuckyOp

    /** 之后每条命令前都等这么久。 */
    data class DefaultDelay(val millis: Long) : DuckyOp

    /** 字与字之间隔多久：[once] 时只管下一段文字，否则一直管下去。 */
    data class StringDelay(val millis: Long, val once: Boolean) : DuckyOp

    data class Type(val text: String, val enter: Boolean) : DuckyOp

    /** 修饰键加最多一个普通键，一起按下再松开。 */
    data class Press(val stroke: Keystroke) : DuckyOp

    data class Hold(val key: HeldKey) : DuckyOp
    data class Release(val key: HeldKey) : DuckyOp

    /** 上一条命令再做 [times] 遍。 */
    data class Repeat(val times: Long) : DuckyOp

    /** 按住 Alt 在小键盘上逐个输入字符编号（Windows）。每一项是一个字符的数字串。 */
    data class AltCodes(val codes: List<String>) : DuckyOp

    data class SysRq(val stroke: Keystroke) : DuckyOp
    data class Media(val usage: Int) : DuckyOp

    /** 按住 Globe（fn）再按一个键（Mac、iPad）。 */
    data class Globe(val stroke: Keystroke) : DuckyOp
    data class Click(val button: Int) : DuckyOp
    data class Move(val dx: Int, val dy: Int) : DuckyOp
    data class Scroll(val delta: Int) : DuckyOp

    /** 停下，等用户在手机上点「继续」。 */
    data object WaitForButton : DuckyOp
}

/** HOLD / RELEASE 管的一个键：键盘上的（修饰键或普通键），或者鼠标的（[button] 不为 0）。 */
data class HeldKey(val stroke: Keystroke = Keystroke(0, 0), val button: Int = 0)

/**
 * 脚本的一行。
 *
 * @property source 原文，去掉了行首缩进和行尾的回车。
 * @property partial 要打的文字里有发不出去的字符（中文等），那几个会被跳过。
 */
data class DuckyLine(val source: String, val op: DuckyOp, val partial: Boolean = false)

/** 把脚本拆成一行一行。末尾的空行不算。 */
fun parseDucky(text: String): List<DuckyLine> =
    text.removePrefix("\uFEFF").split('\n').map { parseDuckyLine(it.removeSuffix("\r")) }.dropLastWhile { it.source.isBlank() }

/** 第一个不认识的行的下标；都认识为 null。 */
fun firstUnknown(lines: List<DuckyLine>): Int? = lines.indexOfFirst { it.op == DuckyOp.Unknown }.takeIf { it >= 0 }

/** 有要做的事、又没有不认识的行，才能运行。 */
fun canRun(lines: List<DuckyLine>): Boolean = firstUnknown(lines) == null && lines.any { it.op != DuckyOp.Note && it.op != DuckyOp.Skipped }

/** 脚本只做一件事时那一行的原文（「GUI l」），列表里拿它当说明；否则为 null。 */
fun singleAction(lines: List<DuckyLine>): String? = lines.singleOrNull { it.op != DuckyOp.Note }?.takeIf { it.op is DuckyOp.Press }?.source

internal fun parseDuckyLine(raw: String): DuckyLine {
    val line = raw.trimStart(' ', '\t')
    if (line.isBlank()) return DuckyLine("", DuckyOp.Note)
    val name = line.takeWhile { it != ' ' }.trimEnd()
    // 只去掉命令后面的一个空格：要打的文字可能就是以空格开头的
    val rest = line.drop(name.length).removePrefix(" ")
    val op = when (name) {
        "REM" -> DuckyOp.Note
        "ID", "BLE_ID", "BT_ID" -> DuckyOp.Skipped
        "DELAY" -> number(rest) { DuckyOp.Delay(it) }
        "DEFAULT_DELAY", "DEFAULTDELAY" -> number(rest) { DuckyOp.DefaultDelay(it) }
        "STRING_DELAY", "STRINGDELAY" -> number(rest) { DuckyOp.StringDelay(it, once = true) }
        "DEFAULT_STRING_DELAY", "DEFAULTSTRINGDELAY" -> number(rest) { DuckyOp.StringDelay(it, once = false) }
        "STRING" -> DuckyOp.Type(rest, enter = false)
        "STRINGLN" -> DuckyOp.Type(rest, enter = true)
        "REPEAT" -> number(rest) { DuckyOp.Repeat(it) }
        "HOLD" -> heldKey(rest)?.let { DuckyOp.Hold(it) }
        "RELEASE" -> heldKey(rest)?.let { DuckyOp.Release(it) }
        "ALTCHAR" -> rest.trim().takeIf { it.isNotEmpty() && it.length <= MAX_ALT_DIGITS && it.all(::isDigit) }?.let { DuckyOp.AltCodes(listOf(it)) }
        "ALTSTRING", "ALTCODE" -> DuckyOp.AltCodes(rest.filter(::isPrintable).map { it.code.toString() })
        "SYSRQ" -> rest.trim().singleOrNull()?.let(::plainKeystroke)?.let { DuckyOp.SysRq(it) }
        "MEDIA" -> MEDIA_KEYS[rest.trim()]?.let { DuckyOp.Media(it) }
        "GLOBE" -> oneKey(rest.trim())?.let { DuckyOp.Globe(it) }
        "MOUSEMOVE", "MOUSE_MOVE" -> integers(rest, 2)?.let { (x, y) -> DuckyOp.Move(x, y) }
        "MOUSESCROLL", "MOUSE_SCROLL" -> integers(rest, 1)?.let { (d) -> DuckyOp.Scroll(d) }
        "WAIT_FOR_BUTTON_PRESS" -> DuckyOp.WaitForButton.takeIf { rest.isBlank() }
        in MOUSE_KEYS -> MOUSE_KEYS[name]?.takeIf { rest.isBlank() }?.let { DuckyOp.Click(it) }
        else -> combination(line.trim())?.let { DuckyOp.Press(it) }
    } ?: DuckyOp.Unknown
    val partial = when (op) {
        is DuckyOp.Type -> op.text.any { asciiKeystroke(it) == null }
        is DuckyOp.AltCodes -> name != "ALTCHAR" && !rest.all(::isPrintable)
        else -> false
    }
    return DuckyLine(line, op, partial)
}

private inline fun number(text: String, make: (Long) -> DuckyOp): DuckyOp? {
    val digits = text.trim()
    return digits.takeIf { it.length in 1..MAX_NUMBER_DIGITS && it.all(::isDigit) }?.let { make(it.toLong()) }
}

private fun integers(text: String, count: Int): List<Int>? {
    val parts = text.trim().split(BLANKS)
    if (parts.size != count) return null
    return parts.map { part -> part.toIntOrNull()?.takeIf { it in -MAX_MOUSE_TRAVEL..MAX_MOUSE_TRAVEL } ?: return null }
}

/** 「CTRL ALT DELETE」「CTRL-SHIFT s」「GUI」「F5」：若干修饰键，再加最多一个键。修饰键之间用空格或短横连。 */
private fun combination(text: String): Keystroke? {
    var rest = text
    var modifiers = 0
    while (true) {
        val word = rest.takeWhile { it != ' ' && it != '-' }
        val bit = MODIFIERS[word] ?: break
        modifiers = modifiers or bit
        rest = rest.drop(word.length)
        if (rest.isEmpty()) return Keystroke(modifiers, 0)
        rest = rest.drop(1).trimStart(' ')
    }
    // 没有修饰键时只认有名字的键：单独一个字母多半是写漏了命令
    if (modifiers == 0) return SPECIAL_KEYS[rest]?.let { Keystroke(0, it) }
    return oneKey(rest)?.let { Keystroke(modifiers or it.modifiers, it.usage) }
}

private fun oneKey(text: String): Keystroke? =
    SPECIAL_KEYS[text]?.let { Keystroke(0, it) } ?: text.singleOrNull()?.let(::plainKeystroke)

/** 组合键里的字母不分大小写：「GUI R」就是 Win 加 R，不带 Shift。符号要按 Shift 的照按。 */
private fun plainKeystroke(c: Char): Keystroke? = if (isPrintable(c)) asciiKeystroke(if (c in 'A'..'Z') c + ('a' - 'A') else c) else null

private fun heldKey(text: String): HeldKey? {
    val key = text.trim()
    MOUSE_KEYS[key]?.let { return HeldKey(button = it) }
    MODIFIERS[key]?.let { return HeldKey(Keystroke(it, 0)) }
    // 按住的单个字母分大小写：大写的连 Shift 一起按住
    val stroke = SPECIAL_KEYS[key]?.let { Keystroke(0, it) } ?: key.singleOrNull()?.takeIf(::isPrintable)?.let(::asciiKeystroke)
    return stroke?.let { HeldKey(it) }
}

private fun isDigit(c: Char) = c in '0'..'9'
private fun isPrintable(c: Char) = c in ' '..'~'

private val BLANKS = Regex("[ \t]+")

/** 数字参数最多几位：十位以内的毫秒数已经是一百多天。 */
private const val MAX_NUMBER_DIGITS = 10
private const val MAX_ALT_DIGITS = 5

/** 鼠标一次最多移动、滚动多少。 */
private const val MAX_MOUSE_TRAVEL = 32_767

private val MODIFIERS = mapOf(
    "CTRL" to MODIFIER_LEFT_CTRL,
    "CONTROL" to MODIFIER_LEFT_CTRL,
    "SHIFT" to MODIFIER_LEFT_SHIFT,
    "ALT" to MODIFIER_LEFT_ALT,
    "GUI" to MODIFIER_LEFT_GUI,
    "WINDOWS" to MODIFIER_LEFT_GUI,
)

private val MOUSE_KEYS = mapOf(
    "LEFTCLICK" to MOUSE_LEFT,
    "LEFT_CLICK" to MOUSE_LEFT,
    "RIGHTCLICK" to MOUSE_RIGHT,
    "RIGHT_CLICK" to MOUSE_RIGHT,
)

/** 有名字的键 → 键盘页的用途编号（HID Usage Tables 第 10 章）。 */
private val SPECIAL_KEYS: Map<String, Int> = buildMap {
    put("ENTER", HidKeys.ENTER)
    put("ESCAPE", HidKeys.ESCAPE)
    put("ESC", HidKeys.ESCAPE)
    put("BACKSPACE", 0x2A)
    put("TAB", HidKeys.TAB)
    put("SPACE", HidKeys.SPACE)
    put("CAPSLOCK", 0x39)
    put("PRINTSCREEN", HidKeys.PRINT_SCREEN)
    put("SCROLLLOCK", 0x47)
    put("PAUSE", 0x48)
    put("BREAK", 0x48)
    put("INSERT", 0x49)
    put("HOME", 0x4A)
    put("PAGEUP", HidKeys.PAGE_UP)
    put("DELETE", 0x4C)
    put("END", 0x4D)
    put("PAGEDOWN", HidKeys.PAGE_DOWN)
    for (suffix in listOf("", "ARROW")) {
        put("RIGHT$suffix", 0x4F)
        put("LEFT$suffix", 0x50)
        put("DOWN$suffix", 0x51)
        put("UP$suffix", 0x52)
    }
    put("NUMLOCK", 0x53)
    put("MENU", 0x65)
    put("APP", 0x65)
    for (n in 1..12) put("F$n", 0x3A + n - 1)
    for (n in 13..24) put("F$n", 0x68 + n - 13)
}

/** MEDIA 后面的名字 → Consumer 页的用途编号（HID Usage Tables 第 15 章）。 */
private val MEDIA_KEYS = mapOf(
    "POWER" to 0x30,
    "REBOOT" to 0x31,
    "SLEEP" to 0x32,
    "LOGOFF" to 0x19C,
    "EXIT" to 0x204,
    "HOME" to 0x223,
    "BACK" to 0x224,
    "FORWARD" to 0x225,
    "REFRESH" to 0x227,
    "SNAPSHOT" to 0x65,
    "PLAY" to 0xB0,
    "PAUSE" to 0xB1,
    "PLAY_PAUSE" to ConsumerKeys.PLAY_PAUSE,
    "NEXT_TRACK" to ConsumerKeys.NEXT_TRACK,
    "PREV_TRACK" to ConsumerKeys.PREVIOUS_TRACK,
    "STOP" to 0xB7,
    "EJECT" to 0xB8,
    "MUTE" to ConsumerKeys.MUTE,
    "VOLUME_UP" to ConsumerKeys.VOLUME_UP,
    "VOLUME_DOWN" to ConsumerKeys.VOLUME_DOWN,
    "FN" to ConsumerKeys.GLOBE,
    "BRIGHT_UP" to 0x6F,
    "BRIGHT_DOWN" to 0x70,
)
