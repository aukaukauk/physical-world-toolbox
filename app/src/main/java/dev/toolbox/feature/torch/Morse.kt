package dev.toolbox.feature.torch

import dev.toolbox.core.camera.LightEdge

/**
 * 要发的一个「字」：显示的文字和它的点划（「.」点、「-」划）。空格是词间隔，[code] 为空。
 */
data class MorseSymbol(val text: String, val code: String) {
    val isSpace: Boolean get() = code.isEmpty()
}

/**
 * 国际摩尔斯码（ITU-R M.1677-1）。时长都以「一个点」为单位：
 * 点 1、划 3；同一个字里点划之间 1；字与字之间 3；词与词之间 7。
 * 速度按 PARIS 标准：一个词 50 个单位，每分钟 W 个词时一个单位 = 1200 / W 毫秒。
 */
object Morse {

    private val TABLE: Map<Char, String> = mapOf(
        'A' to ".-", 'B' to "-...", 'C' to "-.-.", 'D' to "-..", 'E' to ".", 'F' to "..-.", 'G' to "--.",
        'H' to "....", 'I' to "..", 'J' to ".---", 'K' to "-.-", 'L' to ".-..", 'M' to "--", 'N' to "-.",
        'O' to "---", 'P' to ".--.", 'Q' to "--.-", 'R' to ".-.", 'S' to "...", 'T' to "-", 'U' to "..-",
        'V' to "...-", 'W' to ".--", 'X' to "-..-", 'Y' to "-.--", 'Z' to "--..",
        '0' to "-----", '1' to ".----", '2' to "..---", '3' to "...--", '4' to "....-",
        '5' to ".....", '6' to "-....", '7' to "--...", '8' to "---..", '9' to "----.",
        '.' to ".-.-.-", ',' to "--..--", '?' to "..--..", '\'' to ".----.", '/' to "-..-.", '(' to "-.--.",
        ')' to "-.--.-", ':' to "---...", '=' to "-...-", '+' to ".-.-.", '-' to "-....-", '"' to ".-..-.",
        '@' to ".--.-.", '&' to ".-...", ';' to "-.-.-.", '!' to "-.-.--", '_' to "..--.-",
    )

    /**
     * SOS 遇险信号：按规定是一个连续的「…———…」（三个字母之间不留字间隔），不是 S、O、S 三个字。
     */
    val SOS: List<MorseSymbol> = listOf(MorseSymbol("SOS", "...---..."))

    /**
     * 要发的内容 → 要发的字。内容正好是「SOS」时按遇险信号 [SOS] 发（不留字间隔），其他内容按 [encode] 逐字发。
     */
    fun message(text: String): List<MorseSymbol> =
        if (sanitize(text).trim() == "SOS") SOS else encode(text)

    /** 支持的字符（大写字母、数字、常用标点、空格）。 */
    fun isSupported(c: Char): Boolean = c == ' ' || TABLE.containsKey(c.uppercaseChar())

    /** 输入框过滤：转大写，去掉不支持的字符，连续空格并成一个，最长 [maxLength]。 */
    fun sanitize(text: String, maxLength: Int = MAX_LENGTH): String {
        val sb = StringBuilder()
        for (c in text.uppercase()) {
            if (!isSupported(c)) continue
            if (c == ' ' && (sb.isEmpty() || sb.last() == ' ')) continue
            sb.append(c)
            if (sb.length >= maxLength) break
        }
        return sb.toString()
    }

    /** 文字 → 要发的字。不支持的字符跳过，首尾空格去掉。 */
    fun encode(text: String): List<MorseSymbol> =
        sanitize(text).trim().map { c -> MorseSymbol(c.toString(), if (c == ' ') "" else TABLE.getValue(c)) }

    /** 每分钟 [wpm] 个词时一个点的时长（纳秒）。 */
    fun unitNanos(wpm: Int): Long = 1_200_000_000L / wpm

    /** 一段内容（不重复）占多少个单位，含最后的词间隔（重复发送时一轮的长度）。 */
    fun lengthUnits(symbols: List<MorseSymbol>): Int = timeline(symbols) { _, _, _ -> }

    /**
     * 按时间排好的亮灭边沿。[LightEdge.index] 是正在发的字在 [symbols] 里的下标。
     * [repeat] 为 true 时无限循环，每轮之间隔一个词间隔（7 个单位）。
     */
    fun edges(symbols: List<MorseSymbol>, unitNanos: Long, repeat: Boolean): Sequence<LightEdge> {
        if (symbols.none { !it.isSpace }) return emptySequence()
        val roundUnits = lengthUnits(symbols)
        return sequence {
            var round = 0L
            do {
                val base = round * roundUnits
                val list = ArrayList<LightEdge>()
                timeline(symbols) { startUnit, endUnit, index ->
                    list += LightEdge((base + startUnit) * unitNanos, on = true, index = index)
                    list += LightEdge((base + endUnit) * unitNanos, on = false, index = index)
                }
                yieldAll(list)
                round++
            } while (repeat)
        }
    }

    /**
     * 走一遍时间线：每个点或划回调一次（开始、结束的单位数和字的下标），返回总长度（单位）。
     * 字间隔、词间隔都加在后面，所以总长度包含结尾的一个词间隔。
     */
    private inline fun timeline(symbols: List<MorseSymbol>, onElement: (Int, Int, Int) -> Unit): Int {
        var t = 0
        var lastWasGap = true
        symbols.forEachIndexed { index, s ->
            if (s.isSpace) {
                // 字间隔 3 已经加过，再补 4 成为词间隔 7
                if (!lastWasGap) t += WORD_GAP - LETTER_GAP
                lastWasGap = true
                return@forEachIndexed
            }
            s.code.forEachIndexed { i, el ->
                val len = if (el == '-') DASH else DOT
                onElement(t, t + len, index)
                t += len
                if (i < s.code.lastIndex) t += ELEMENT_GAP
            }
            t += LETTER_GAP
            lastWasGap = false
        }
        // 一轮结束：补成词间隔，下一轮从新词开始
        if (!lastWasGap) t += WORD_GAP - LETTER_GAP
        return t
    }

    const val DOT = 1
    const val DASH = 3
    const val ELEMENT_GAP = 1
    const val LETTER_GAP = 3
    const val WORD_GAP = 7
    const val MAX_LENGTH = 40

    /** 点划的显示写法：「· −」。 */
    fun display(code: String): String = code.map { if (it == '-') '−' else '·' }.joinToString(" ")
}
