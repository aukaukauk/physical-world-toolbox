package dev.toolbox.core.measure

import kotlin.math.abs
import kotlin.math.max

/**
 * 一处读数的数字最快多久换一次。图形照旧每帧跟着读数走，只有数字放慢：跳得比眼睛认得出的还快，只剩下闪。
 *
 * @param fastSteps 离正显示的数差了最后一位的这么多步，就算变得快；null 是不分快慢。
 */
enum class DigitPace(internal val fastSteps: Int?) {
    /** 主读数：慢慢变时一秒最多 4 次，变得快时一秒 10 次，跟得上手。 */
    MAIN(5),

    /** 本来就抖得厉害的主读数（声级）：差得更多才算变得快。 */
    NOISY(30),

    /** 旁边的小读数：一秒最多 4 次。 */
    CALM(null),

    /** 不放慢：秒表这种每一位都要走的。 */
    DIRECT(null),
}

/**
 * 决定新的数字现在写，还是再等等。只看写出来的字，不管读数是什么量。
 *
 * - 隔得够久了，新的数字马上写：停了一阵突然一变，立刻看得到；
 * - 最后一位在两个数之间来回跳时，跳回去的那一下要稳住 [HOLD_MILLIS] 毫秒才写；
 * - 等着的时候总是记最新的，停下来以后写的一定是最后的数。
 *
 * 只用于显示。录制、统计、峰值和曲线用原来的读数。不是线程安全的。
 */
class DigitPacer(private val pace: DigitPace) {
    /** 现在写着什么；null 是还没有读数。 */
    var shown: String? = null
        private set
    private var before: String? = null
    private var shownAt = 0L
    private val old = Digits()
    private val new = Digits()

    /** 来了新的读数 [text]，返回还要等几毫秒才能写，到时候再问一次；0 是不用等，[shown] 已经是它。null 是读数没了，下一个马上写。 */
    fun offer(text: String?, nowMillis: Long): Long {
        val current = shown
        if (text == current) return 0L
        if (text == null || current == null || pace == DigitPace.DIRECT) {
            put(text, nowMillis)
            before = null
            return 0L
        }
        val wait = interval(current, text) - (nowMillis - shownAt)
        if (wait > 0L) return wait
        put(text, nowMillis)
        return 0L
    }

    private fun put(text: String?, nowMillis: Long) {
        before = shown
        shown = text
        shownAt = nowMillis
    }

    private fun interval(from: String, to: String): Long {
        old.read(from)
        new.read(to)
        val step = 1.0 / TENS[old.decimals]
        val change = abs(new.value - old.value)
        val sameWords = old.sameWordsAs(new)
        if (to == before && sameWords && change < 1.5 * step) return HOLD_MILLIS
        val fastSteps = pace.fastSteps ?: return SLOW_MILLIS
        // 数以外的字变了（「9990」变「10.0k」，「A4」变「B4」），也算变得快
        val fast = !sameWords || change > max((fastSteps - 0.5) * step, abs(old.value) * FAST_SHARE)
        return if (fast) FAST_MILLIS else SLOW_MILLIS
    }

    /** 一段字里的第一个数，不新建对象。 */
    private class Digits {
        var value = 0.0
        var decimals = 0
        private var text = ""
        private var start = 0
        private var end = 0

        fun read(from: String) {
            text = from
            value = 0.0
            decimals = 0
            start = from.indexOfFirst { it in '0'..'9' }
            if (start < 0) {
                start = from.length
                end = from.length
                return
            }
            var i = start
            var point = false
            while (i < from.length && decimals < TENS.lastIndex) {
                val c = from[i]
                if (c in '0'..'9') {
                    value = value * 10 + (c - '0')
                    if (point) decimals++
                } else if (c == '.' && !point && i + 1 < from.length && from[i + 1] in '0'..'9') {
                    point = true
                } else {
                    break
                }
                i++
            }
            end = i
            value /= TENS[decimals]
            if (start > 0 && (from[start - 1] == '−' || from[start - 1] == '-')) {
                start--
                value = -value
            }
        }

        /** 数前后的字一样。 */
        fun sameWordsAs(other: Digits): Boolean =
            start == other.start && text.length - end == other.text.length - other.end &&
                text.regionMatches(0, other.text, 0, start) &&
                text.regionMatches(end, other.text, other.end, text.length - end)
    }

    companion object {
        const val SLOW_MILLIS = 250L
        const val FAST_MILLIS = 100L
        const val HOLD_MILLIS = 750L

        /** 数很大时，几步还不到它的千分之五，看着没怎么变，不算快。 */
        private const val FAST_SHARE = 0.005

        private val TENS = doubleArrayOf(1.0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9)
    }
}
