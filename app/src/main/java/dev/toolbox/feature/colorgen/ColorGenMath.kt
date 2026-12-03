package dev.toolbox.feature.colorgen

import dev.toolbox.core.camera.ColorMath
import dev.toolbox.core.camera.Rgb

/** RGB 三个通道。 */
enum class Channel { R, G, B }

/** 颜色发生器的纯计算：预设、通道调整、文字配色、亮度档。 */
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

    /** 和这个底色对比度更高的文字色：深色还是白色（WCAG 对比度）。 */
    fun textOnInk(background: Rgb): Boolean {
        val bg = ColorMath.relativeLuminance(background)
        val withInk = ColorMath.contrastRatio(bg, ColorMath.relativeLuminance(INK))
        val withWhite = ColorMath.contrastRatio(bg, ColorMath.relativeLuminance(WHITE))
        return withInk >= withWhite
    }

    /** 预设里和它完全一样的那个；没有时为 −1。 */
    fun presetIndex(c: Rgb): Int = PRESETS.indexOf(c)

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

    /** 亮度从「跟随系统」第一次调整时的起点：系统亮度（0..1，读不到为 null）四舍五入到整 10%。 */
    fun seedBrightness(system: Float?): Int {
        val p = ((system ?: 0.5f) * 100 / BRIGHTNESS_STEP).let { Math.round(it) } * BRIGHTNESS_STEP
        return p.coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX)
    }

    /** 亮度加减一档。[current] 为 null 表示还在跟随系统，从 [seed] 起算。 */
    fun stepBrightness(current: Int?, seed: Int, up: Boolean): Int {
        if (current == null) return seed
        val next = current + if (up) BRIGHTNESS_STEP else -BRIGHTNESS_STEP
        return next.coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX)
    }
}
