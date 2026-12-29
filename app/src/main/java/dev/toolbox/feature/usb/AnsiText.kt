package dev.toolbox.feature.usb

/*
 * 终端控制码（ANSI / VT100 转义序列）的纯逻辑：把字节流里的控制码和文字分开，并算出文字该是什么颜色。
 * 只管一行之内用得上的那些；光标上下移动这类整屏的控制码认得出、吃掉，不执行。
 */

/** [AnsiScanner.next] 读完一个字符以后的结果。 */
sealed interface AnsiToken {
    /** 普通字符，照常处理。 */
    data class Text(val char: Char) : AnsiToken

    /** 一条完整的 CSI 控制码（`ESC [ 参数 结尾字母`）。 */
    data class Control(val params: String, val final: Char) : AnsiToken

    /** 控制码还没收完，或者是不处理的一种。 */
    data object Pending : AnsiToken
}

/** 逐个字符地读，控制码被拆在两次接收里也认得出来。 */
class AnsiScanner {
    private enum class State { TEXT, ESCAPE, CSI, STRING, STRING_ESCAPE }

    private var state = State.TEXT
    private val params = StringBuilder()

    fun reset() {
        state = State.TEXT
        params.clear()
    }

    /** 不在控制码里、[c] 也不是控制码的开头：照字面显示就行，不用交给 [next]。 */
    fun isPlain(c: Char): Boolean = state == State.TEXT && c != ESC

    fun next(c: Char): AnsiToken = when (state) {
        State.TEXT -> if (c == ESC) begin() else AnsiToken.Text(c)
        State.ESCAPE -> escape(c)
        State.CSI -> csi(c)
        State.STRING -> string(c)
        State.STRING_ESCAPE -> {
            // 「ESC \」结束；跟的是别的就当新的控制码
            state = State.ESCAPE
            if (c == '\\') end() else escape(c)
        }
    }

    private fun begin(): AnsiToken {
        state = State.ESCAPE
        params.clear()
        return AnsiToken.Pending
    }

    private fun end(): AnsiToken {
        state = State.TEXT
        return AnsiToken.Pending
    }

    private fun escape(c: Char): AnsiToken = when {
        c == '[' -> AnsiToken.Pending.also { state = State.CSI }
        // 设置标题这类带一长串文字的：吃到结束符为止
        c == ']' || c == 'P' || c == 'X' || c == '^' || c == '_' -> AnsiToken.Pending.also { state = State.STRING }
        c in ' '..'/' -> AnsiToken.Pending
        c == ESC -> begin()
        c.isISOControl() -> abort(c)
        else -> end()
    }

    private fun csi(c: Char): AnsiToken = when {
        c in '0'..'?' || c in ' '..'/' -> if (params.length < MAX_PARAMS) AnsiToken.Pending.also { params.append(c) } else end()
        c in '@'..'~' -> AnsiToken.Control(params.toString(), c).also { state = State.TEXT }
        c == ESC -> begin()
        else -> abort(c)
    }

    private fun string(c: Char): AnsiToken = when (c) {
        '\u0007' -> end()
        ESC -> AnsiToken.Pending.also { state = State.STRING_ESCAPE }
        // 没有结束符就换行了：不是真的控制码，别把后面的内容都吃掉
        '\r', '\n' -> abort(c)
        else -> AnsiToken.Pending
    }

    private fun abort(c: Char): AnsiToken {
        state = State.TEXT
        return AnsiToken.Text(c)
    }

    private companion object {
        const val ESC = '\u001B'
        const val MAX_PARAMS = 64
    }
}

/** 文字颜色的状态。背景色、下划线这些读得懂、不画。 */
class AnsiStyle {
    private var index = NONE
    private var rgb = NONE
    private var bold = false

    /** 现在的文字颜色 `0xRRGGBB`；用终端默认色时为 [NONE]。加粗的 8 种基本色按惯例用亮的那一组。 */
    val color: Int
        get() = when {
            rgb != NONE -> rgb
            index == NONE -> NONE
            else -> AnsiColors.indexed(if (bold && index < 8) index + 8 else index)
        }

    fun reset() {
        index = NONE
        rgb = NONE
        bold = false
    }

    /** 执行一条「m」控制码，[params] 是它的参数。 */
    fun apply(params: String) {
        val parts = params.split(';')
        var i = 0
        while (i < parts.size) {
            val part = parts[i++]
            if (':' in part) {
                val sub = part.split(':')
                if (sub[0] == "38") extended(sub.drop(1).filter { it.isNotEmpty() }, foreground = true)
                continue
            }
            when (val code = part.toIntOrNull() ?: if (part.isEmpty()) 0 else return) {
                0 -> reset()
                1 -> bold = true
                22 -> bold = false
                in 30..37 -> set(index = code - 30)
                39 -> set()
                in 90..97 -> set(index = code - 90 + 8)
                38, 48 -> i += extended(parts.subList(i, parts.size), foreground = code == 38)
            }
        }
    }

    /** 「5;n」或「2;r;g;b」。返回用掉了几个参数；背景色也要数，不然后面的参数会错位。 */
    private fun extended(rest: List<String>, foreground: Boolean): Int {
        fun at(i: Int) = rest.getOrNull(i)?.toIntOrNull()?.takeIf { it in 0..255 }
        return when (at(0)) {
            5 -> {
                val n = at(1)
                if (foreground && n != null) set(index = n)
                2
            }
            2 -> {
                val r = at(1)
                val g = at(2)
                val b = at(3)
                if (foreground && r != null && g != null && b != null) set(rgb = (r shl 16) or (g shl 8) or b)
                4
            }
            else -> rest.size
        }
    }

    private fun set(index: Int = NONE, rgb: Int = NONE) {
        this.index = index
        this.rgb = rgb
    }

    companion object {
        const val NONE = -1
    }
}

/** 终端的颜色表，都是 `0xRRGGBB`。 */
object AnsiColors {

    /** 256 色表：前 16 个是基本色（按深底调过，暗的那几个不会看不见），中间是 6×6×6 的色块，最后 24 级灰。 */
    fun indexed(n: Int): Int = when (n) {
        in 0..15 -> BASIC[n]
        in 16..231 -> {
            val v = n - 16
            (level(v / 36) shl 16) or (level(v / 6 % 6) shl 8) or level(v % 6)
        }
        else -> (8 + (n.coerceAtMost(255) - 232) * 10).let { (it shl 16) or (it shl 8) or it }
    }

    /** 和底色 [ground] 太接近的颜色往白里提，直到对比度够 [MIN_CONTRAST]；本来就看得清的原样用。 */
    fun readable(rgb: Int, ground: Int): Int {
        val g = ground and 0xFFFFFF
        val c = rgb and 0xFFFFFF
        var cache = groundCache
        if (cache == null || cache.ground != g) {
            cache = GroundCache(g)
            groundCache = cache
        }
        val slot = (c * HASH_MULT) ushr HASH_SHIFT
        val tag = (c.toLong() or VALID_BIT) shl 24
        val entry = cache.slots.get(slot)
        if ((entry and TAG_MASK) == tag) return (entry and 0xFFFFFFL).toInt()
        val base = luminance(g)
        var result = WHITE
        for (step in 0..10) {
            val mixed = towardsWhite(c, step / 10f)
            if (contrast(luminance(mixed), base) >= MIN_CONTRAST) {
                result = mixed
                break
            }
        }
        cache.slots.set(slot, tag or (result.toLong() and 0xFFFFFFL))
        return result
    }

    fun contrast(a: Double, b: Double): Double = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)

    /** WCAG 的相对亮度，按 256 级查表避免逐次做三次 Math.pow。 */
    fun luminance(rgb: Int): Double =
        0.2126 * LINEAR_LUT[rgb shr 16 and 0xFF] +
            0.7152 * LINEAR_LUT[rgb shr 8 and 0xFF] +
            0.0722 * LINEAR_LUT[rgb and 0xFF]

    private class GroundCache(val ground: Int) {
        val slots = java.util.concurrent.atomic.AtomicLongArray(CACHE_SIZE)
    }

    private val LINEAR_LUT = DoubleArray(256) { v ->
        val s = v / 255.0
        if (s <= 0.04045) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
    }
    private const val CACHE_SIZE = 512
    private const val HASH_MULT = 0x9E3779B1.toInt()
    private const val HASH_SHIFT = 23
    private const val VALID_BIT = 1L shl 24
    private const val TAG_MASK = 0x1FFFFFFL shl 24

    @Volatile
    private var groundCache: GroundCache? = null

    private fun towardsWhite(rgb: Int, t: Float): Int {
        fun mix(v: Int) = (v + (255 - v) * t).toInt()
        return (mix(rgb shr 16 and 0xFF) shl 16) or (mix(rgb shr 8 and 0xFF) shl 8) or mix(rgb and 0xFF)
    }

    private fun level(i: Int) = if (i == 0) 0 else 55 + i * 40

    const val MIN_CONTRAST = 3.0
    private const val WHITE = 0xFFFFFF
    private val BASIC = intArrayOf(
        0x9AA3BA, 0xF58A8A, 0x8FD99A, 0xF0CF7A, 0x9DBBFF, 0xE0A6EE, 0x86DCEB, 0xE4E4E4,
        0xB9C0D2, 0xFFA8A8, 0xAEEBB6, 0xFFE29A, 0xBDD1FF, 0xEFC2F8, 0xAEEBF5, 0xFFFFFF,
    )
}

/** 终端按多少列排版。 */
object TerminalFit {

    /** 最多缩到放得下这么多列（命令行程序默认的宽度），再长的行折行。 */
    const val MAX_COLUMNS = 80

    /**
     * 排成几列：最长的一行有 [longest] 列、原来的字号放得下 [base] 列。
     * 按 [STEP] 列一档往上取整：一行字是一截一截收到的，不分档字号会跟着连变好几次。
     */
    fun columns(longest: Int, base: Int): Int =
        if (longest <= base) base else ((longest + STEP - 1) / STEP * STEP).coerceIn(base, maxOf(base, MAX_COLUMNS))

    /**
     * 字号缩到几倍放得下：从 1 倍起每次小 0.01，取第一个 [fits] 的；一个都放不下时是最后那一档（0.2 倍左右）。
     * 字越小占得越窄，所以对半找，不从头一档一档排。
     */
    fun scale(fits: (Float) -> Boolean): Float {
        var lo = 0
        var hi = SCALES.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (fits(SCALES[mid])) hi = mid else lo = mid + 1
        }
        return SCALES[lo]
    }

    /** 1 倍、小 0.01、再小 0.01……到不大于 0.2 为止。 */
    private val SCALES: List<Float> = generateSequence(1f) { if (it > 0.2f) it - 0.01f else null }.toList()

    /** 一行占几列：汉字、全角符号占两列，行末的空格不算。 */
    fun width(text: String): Int = text.trimEnd().let { it.length + it.count(::isWide) }

    private fun isWide(c: Char): Boolean =
        c in '\u1100'..'\u115F' || c in '\u2E80'..'\uA4CF' || c in '\uAC00'..'\uD7A3' ||
            c in '\uF900'..'\uFAFF' || c in '\uFE30'..'\uFE4F' || c in '\uFF00'..'\uFF60' || c in '\uFFE0'..'\uFFE6'

    private const val STEP = 8
}
