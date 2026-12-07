package dev.toolbox.feature.colorgen

import dev.toolbox.core.camera.ColorMath
import dev.toolbox.core.camera.Rgb
import kotlin.math.abs
import kotlin.math.roundToInt

/** RGB 三个通道。 */
enum class Channel { R, G, B }

/** 一个通道输入框里的内容。 */
sealed interface ChannelInput {
    /** 空着：还在输入，不改颜色，也不提示。 */
    data object Empty : ChannelInput

    /** 0–255 之间的数。 */
    data class Value(val value: Int) : ChannelInput

    /** 不是 0–255 之间的整数：不改颜色，就地提示范围。 */
    data object Invalid : ChannelInput
}

/** 在 HEX 输入框里按完成键时怎么处理。 */
sealed interface HexCommit {
    /** 6 位或 3 位：换成这个颜色。 */
    data class Apply(val color: Rgb) : HexCommit

    /** 一位都没填：当作放弃，恢复成当前颜色。 */
    data object Revert : HexCommit

    /** 其他位数：不改颜色，就地提示要 3 位或 6 位。 */
    data object Invalid : HexCommit
}

/**
 * 调色板用的 HSV：[h] 色相 0–360（不含 360），[s] 饱和度、[v] 明度都是 0–1。
 * 用浮点存，拖动时不会因为每次取整到 RGB 而漂移。
 */
data class Hsv(val h: Float, val s: Float, val v: Float)

/** 颜色发生器的纯计算：预设、粘贴和输入框的解析、输入框和当前颜色的同步、文字配色、亮度档。 */
internal object ColorGenMath {

    /** 十二个预设色（设计稿的顺序）。 */
    val PRESETS: List<Rgb> = listOf(
        "#FFFFFF", "#FF3B30", "#34C759", "#0A84FF", "#FFD60A", "#FF9F0A",
        "#BF5AF2", "#64D2FF", "#8E8E93", "#1C1C1E", "#FFB3C1", "#A2845E",
    ).map { ColorMath.parseHex(it)!! }

    /** 文字用的深色（ToolboxColors.ink）。 */
    private val INK = Rgb(0x14, 0x18, 0x1F)
    private val WHITE = Rgb(255, 255, 255)

    /** 亮度档：10%–100%，每档 10%。 */
    const val BRIGHTNESS_MIN = 10
    const val BRIGHTNESS_MAX = 100
    const val BRIGHTNESS_STEP = 10

    fun channel(c: Rgb, ch: Channel): Int = when (ch) {
        Channel.R -> c.r
        Channel.G -> c.g
        Channel.B -> c.b
    }

    fun withChannel(c: Rgb, ch: Channel, value: Int): Rgb {
        val v = value.coerceIn(0, 255)
        return when (ch) {
            Channel.R -> c.copy(r = v)
            Channel.G -> c.copy(g = v)
            Channel.B -> c.copy(b = v)
        }
    }

    /** ARGB 整数（主题色 `Color.toArgb()`）里的 RGB，透明度不管。 */
    fun rgbOf(argb: Int): Rgb = Rgb((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)

    /** 和这个底色对比度更高的文字色：深色还是白色（WCAG 对比度）。 */
    fun textOnInk(background: Rgb): Boolean {
        val bg = ColorMath.relativeLuminance(background)
        val withInk = ColorMath.contrastRatio(bg, ColorMath.relativeLuminance(INK))
        val withWhite = ColorMath.contrastRatio(bg, ColorMath.relativeLuminance(WHITE))
        return withInk >= withWhite
    }

    /** 预设里和它完全一样的那个；没有时为 −1。 */
    fun presetIndex(c: Rgb): Int = PRESETS.indexOf(c)

    // ── 粘贴 ──

    /** 粘贴的文字去掉首尾空白后超过这么长就不看：一个颜色写不了这么长，也免得对很长的剪贴板内容跑正则。 */
    private const val PASTE_MAX_CHARS = 64

    private val HEX_TEXT = Regex("#?([0-9A-Fa-f]+)")

    /** rgb(…)，不分大小写，括号可以是全角。 */
    private val RGB_FUNCTION = Regex("rgb\\s*[(\\uFF08](.*)[)\\uFF09]", RegexOption.IGNORE_CASE)

    /** 三个十进制数，用逗号（半角、全角都行，前后可以有空白）或空白隔开。 */
    private val DECIMAL_TRIPLE = run {
        val sep = "(?:[\\s\\u3000]*[,\\uFF0C][\\s\\u3000]*|[\\s\\u3000]+)"
        Regex("([0-9]+)$sep([0-9]+)$sep([0-9]+)")
    }

    /**
     * 从粘贴来的文字里认出颜色；认不出时为 null。整段文字（去掉首尾空白）必须就是一个颜色，夹在别的字里的不认。
     *
     * - HEX：`#RRGGBB`、`RRGGBB`、`#RGB`、`RGB`，不分大小写。不带「#」的 3 位、6 位十六进制也按颜色认，
     *   所以「bad」「decade」这种恰好全是十六进制字母的词也会被认成颜色。
     * - 8 位带透明度：见 [opaqueOfEight]，只认能确定是不透明的。4 位（`#RGBA` / `#ARGB`）不认。
     * - 十进制：`rgb(r, g, b)`（也可以不带逗号写成 `rgb(r g b)`）和 `r, g, b`、`r g b`；每个数都要是 0–255 的整数，
     *   越界、小数、百分数、负数都不认。带透明度的 `rgba(…)` 和四个数的写法不认：屏幕上显示的是不透明的颜色。
     */
    fun parseColorText(text: String): Rgb? {
        val s = text.trim()
        if (s.isEmpty() || s.length > PASTE_MAX_CHARS) return null
        HEX_TEXT.matchEntire(s)?.let { return hexDigits(it.groupValues[1]) }
        val inner = RGB_FUNCTION.matchEntire(s)?.groupValues?.get(1)?.trim() ?: s
        val m = DECIMAL_TRIPLE.matchEntire(inner) ?: return null
        val values = m.groupValues.drop(1).map { it.toIntOrNull()?.takeIf { v -> v in 0..255 } ?: return null }
        return Rgb(values[0], values[1], values[2])
    }

    private fun hexDigits(digits: String): Rgb? = when (digits.length) {
        3, 6 -> ColorMath.parseHex(digits)
        8 -> opaqueOfEight(digits)
        else -> null
    }

    /**
     * 8 位十六进制带透明度：CSS 的写法是 RRGGBBAA，Android 的是 AARRGGBB，光看文字分不出哪两位是透明度。
     * 屏幕上显示的是不透明的颜色，所以只认不透明（透明度为 FF）的：两种读法里只有一种不透明时按那一种
     * （`FF2196F3` 按 Android 读、`2196F3FF` 按 CSS 读）；两种读法都不透明、颜色却不同（`FF0000FF` 既是红也是蓝），
     * 或者两种都半透明，都认不出。
     */
    private fun opaqueOfEight(digits: String): Rgb? {
        val css = if (digits.endsWith("FF", ignoreCase = true)) ColorMath.parseHex(digits.substring(0, 6)) else null
        val android = if (digits.startsWith("FF", ignoreCase = true)) ColorMath.parseHex(digits.substring(2)) else null
        return if (css != null && android != null) css.takeIf { it == android } else css ?: android
    }

    // ── 输入框 ──

    /** 通道输入框最多留几个字符：多留一位，粘贴「1000」时提示越界，而不是悄悄截成 100。 */
    private const val CHANNEL_MAX_CHARS = 4

    /** 通道输入框只留数字（全角转半角），最多 [CHANNEL_MAX_CHARS] 位。 */
    fun sanitizeChannelInput(text: String): String = buildString {
        for (c in text) {
            if (length >= CHANNEL_MAX_CHARS) break
            when (c) {
                in '0'..'9' -> append(c)
                in '０'..'９' -> append('0' + (c - '０'))
                else -> Unit
            }
        }
    }

    fun channelInput(text: String): ChannelInput = when {
        text.isEmpty() -> ChannelInput.Empty
        text.all { it in '0'..'9' } -> text.toIntOrNull()?.takeIf { it in 0..255 }?.let(ChannelInput::Value) ?: ChannelInput.Invalid
        else -> ChannelInput.Invalid
    }

    /**
     * 输入框里的文字：只留十六进制数字，最多 6 位，大写，前面带「#」。
     * 粘贴「ff00aa」「#FF00AA」「 #ff 00 aa」都能接住。
     */
    fun sanitizeHexInput(text: String): String {
        val digits = text.filter { it.digitToIntOrNull(16) != null }.take(6).uppercase()
        return "#$digits"
    }

    /** 输入完整（6 位，或确认时的 3 位）时的颜色；不完整为 null。 */
    fun parseInput(text: String, final: Boolean): Rgb? {
        val digits = text.removePrefix("#")
        return when {
            digits.length == 6 -> ColorMath.parseHex(digits)
            final && digits.length == 3 -> ColorMath.parseHex(digits)
            else -> null
        }
    }

    fun commitHex(text: String): HexCommit {
        if (text.removePrefix("#").isEmpty()) return HexCommit.Revert
        return parseInput(text, final = true)?.let(HexCommit::Apply) ?: HexCommit.Invalid
    }

    /**
     * 当前颜色变了以后，通道输入框里该换成什么；null 表示不动。规则见 [resync]。
     */
    fun resyncChannel(text: String, focused: Boolean, value: Int): String? =
        resync(text, focused, (channelInput(text) as? ChannelInput.Value)?.value, value, value.toString())

    /** 当前颜色变了以后，HEX 输入框里该换成什么；null 表示不动。规则见 [resync]。 */
    fun resyncHex(text: String, focused: Boolean, color: Rgb): String? =
        resync(text, focused, parseInput(text, final = false), color, color.hex)

    /**
     * 输入框和当前颜色的同步：颜色变了（点预设、粘贴、在另一个框里改）时，
     * - 没在输入的框一律换成新值的写法；
     * - 正在输入的框，里面的内容已经就是这个值（颜色正是这个框刚改出来的）时不动，
     *   这样「007」不会被改成「7」，光标也不会跳；
     * - 正在输入、内容却不是这个值（越界的数、没输完的 HEX，或者用户在别处点了预设），换成新值：以最后一次操作为准。
     *
     * 颜色没变时不调用：用户在框里删成空、输到一半，都不会被打断。
     */
    private fun <T> resync(text: String, focused: Boolean, typed: T?, value: T, formatted: String): String? = when {
        text == formatted -> null
        focused && typed == value -> null
        else -> formatted
    }

    // ── 亮度 ──

    /**
     * 从「跟随系统」第一次按加 / 减时用的固定档位。不从系统亮度设置推：Android 9 起设置值和亮度滑条不是线性关系，
     * 有的厂商范围大于 255，自动亮度开着时也对不上，推出来的起点可能突然很亮或很暗。
     */
    const val BRIGHTNESS_START = 50

    /** 亮度加减一档。[current] 为 null 表示还在跟随系统，这时不论加减都先到 [BRIGHTNESS_START]。 */
    fun stepBrightness(current: Int?, up: Boolean): Int {
        if (current == null) return BRIGHTNESS_START
        val next = current + if (up) BRIGHTNESS_STEP else -BRIGHTNESS_STEP
        return next.coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX)
    }

    // ── 调色板（HSV） ──

    /** RGB → HSV。灰色（没有色相）时色相为 0。 */
    fun hsvOf(c: Rgb): Hsv {
        val r = c.r / 255f
        val g = c.g / 255f
        val b = c.b / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val h = when {
            d == 0f -> 0f
            max == r -> 60f * (((g - b) / d) % 6f)
            max == g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        return Hsv(if (h < 0f) h + 360f else h, if (max == 0f) 0f else d / max, max)
    }

    /** HSV → RGB，各通道四舍五入。 */
    fun rgbOf(hsv: Hsv): Rgb {
        val h = ((hsv.h % 360f) + 360f) % 360f / 60f
        val s = hsv.s.coerceIn(0f, 1f)
        val v = hsv.v.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - abs(h % 2f - 1f))
        val m = v - c
        val (r, g, b) = when (h.toInt()) {
            0 -> Triple(c, x, 0f)
            1 -> Triple(x, c, 0f)
            2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c)
            4 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun ch(f: Float) = ((f + m) * 255f).roundToInt().coerceIn(0, 255)
        return Rgb(ch(r), ch(g), ch(b))
    }

    /**
     * 当前颜色换成了 [c]（点预设、手动输入、粘贴）时调色板该显示的 HSV。
     * [previous] 换算出来正好是 [c] 时原样保留（拖动时不来回跳）；
     * 新颜色是灰色时保留原来的色相，是黑色时保留原来的色相和饱和度，色相条和方块不会突然跳到红色。
     */
    fun follow(c: Rgb, previous: Hsv): Hsv {
        if (rgbOf(previous) == c) return previous
        val next = hsvOf(c)
        return when {
            next.v == 0f -> next.copy(h = previous.h, s = previous.s)
            next.s == 0f -> next.copy(h = previous.h)
            else -> next
        }
    }
}
