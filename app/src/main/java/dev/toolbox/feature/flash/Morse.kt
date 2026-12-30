package dev.toolbox.feature.flash

import dev.toolbox.core.camera.LightEdge

/**
 * 要发的一个「字」：显示的文字和它的点划（「.」点、「-」划）。空格是词间隔，[code] 为空。
 */
data class MorseSymbol(val text: String, val code: String) {
    val isSpace: Boolean get() = code.isEmpty()
}

/** 一个点或划：属于第 [letter] 个字（[MorseMessage.letters] 的下标），从第 [start] 个单位开始，长 [length] 个单位。 */
data class MorseMark(val letter: Int, val start: Int, val length: Int)

/**
 * 一段排好时间的内容，循环发送。
 *
 * @property letters 页面上显示的字，空格也占一个。
 * @property marks 按时间排好的点划。
 * @property units 一轮多长（单位），含结尾的一个词间隔。
 */
class MorseMessage(val letters: List<MorseSymbol>, val marks: List<MorseMark>, val units: Int)

/**
 * 国际摩斯电码（ITU-R M.1677-1）。时长都以「一个点」为单位：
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

    /**
     * 要发的内容 → 排好时间的点划。
     *
     * 内容正好是「SOS」时是遇险信号：按规定是一个连续的「…———…」，三个字母之间不留字间隔，只隔一个单位。
     */
    fun compose(text: String): MorseMessage {
        val letters = encode(text)
        val letterGap = if (sanitize(text).trim() == "SOS") ELEMENT_GAP else LETTER_GAP
        val marks = ArrayList<MorseMark>()
        var t = 0
        letters.forEachIndexed { index, letter ->
            // 前一个字后面已经留过字间隔，空格把它补成词间隔
            if (letter.isSpace) t += WORD_GAP - letterGap
            for (element in letter.code) {
                val length = if (element == '-') DASH else DOT
                marks += MorseMark(index, t, length)
                t += length + ELEMENT_GAP
            }
            if (!letter.isSpace) t += letterGap - ELEMENT_GAP
        }
        // 一轮结束也补成词间隔，下一轮从新词开始
        if (marks.isNotEmpty()) t += WORD_GAP - letterGap
        return MorseMessage(letters, marks, t)
    }

    /** 按时间排好的亮灭边沿，无限循环。[LightEdge.index] 是点划在 [MorseMessage.marks] 里的下标。 */
    fun edges(message: MorseMessage, unitNanos: Long): Sequence<LightEdge> {
        if (message.marks.isEmpty()) return emptySequence()
        return sequence {
            var base = 0L
            while (true) {
                for (index in message.marks.indices) {
                    val m = message.marks[index]
                    yield(LightEdge((base + m.start) * unitNanos, on = true, index = index))
                    yield(LightEdge((base + m.start + m.length) * unitNanos, on = false, index = index))
                }
                base += message.units
            }
        }
    }

    const val DOT = 1
    const val DASH = 3
    const val ELEMENT_GAP = 1
    const val LETTER_GAP = 3
    const val WORD_GAP = 7
    const val MAX_LENGTH = 40
}
