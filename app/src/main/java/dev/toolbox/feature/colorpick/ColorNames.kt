package dev.toolbox.feature.colorpick

import dev.toolbox.core.camera.ColorMath
import dev.toolbox.core.camera.Lab
import dev.toolbox.core.camera.Rgb
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 色名表：日常说法里的颜色名和一个代表色。名字在 `strings_colorpick.xml` 的 `colorpick_names` 里，
 * 顺序和 [COLORS] 一一对应（单元测试检查两边条数一致）。
 *
 * 代表色是按日常印象自己定的 sRGB 值，不来自任何色卡或标准色名表；「≈ 名字」只是帮助描述，
 * 不是颜色标准。找最近的名字用 CIEDE2000 色差。
 */
internal object ColorNames {

    val COLORS: List<Rgb> = listOf(
        // 黑白灰
        Rgb(20, 20, 22), // 黑色
        Rgb(54, 56, 58), // 炭灰
        Rgb(92, 94, 98), // 深灰
        Rgb(128, 130, 132), // 灰色
        Rgb(176, 178, 180), // 银灰
        Rgb(212, 213, 214), // 浅灰
        Rgb(250, 250, 248), // 白色
        Rgb(246, 240, 224), // 米白
        Rgb(104, 128, 156), // 灰蓝
        // 红、粉
        Rgb(214, 36, 40), // 红色
        Rgb(140, 22, 32), // 深红
        Rgb(112, 46, 56), // 酒红
        Rgb(172, 72, 52), // 砖红
        Rgb(240, 92, 42), // 橘红
        Rgb(248, 128, 112), // 珊瑚色
        Rgb(222, 46, 122), // 玫红
        Rgb(244, 162, 182), // 粉红
        Rgb(250, 214, 218), // 浅粉
        Rgb(150, 34, 90), // 紫红
        // 橙、棕、黄
        Rgb(244, 142, 32), // 橙色
        Rgb(250, 202, 152), // 杏色
        Rgb(236, 192, 160), // 肉粉色
        Rgb(210, 172, 60), // 金色
        Rgb(188, 148, 62), // 土黄
        Rgb(140, 82, 40), // 棕色
        Rgb(100, 66, 42), // 咖啡色
        Rgb(68, 44, 30), // 深棕
        Rgb(190, 150, 110), // 驼色
        Rgb(196, 178, 142), // 卡其色
        Rgb(128, 112, 92), // 灰褐
        Rgb(230, 216, 182), // 米色
        Rgb(250, 218, 36), // 黄色
        Rgb(236, 236, 84), // 柠檬黄
        Rgb(254, 238, 150), // 鹅黄
        Rgb(128, 124, 44), // 橄榄色
        // 绿
        Rgb(162, 200, 52), // 黄绿
        Rgb(100, 168, 62), // 草绿
        Rgb(42, 156, 72), // 绿色
        Rgb(22, 92, 46), // 深绿
        Rgb(30, 60, 46), // 墨绿
        Rgb(86, 96, 56), // 军绿
        Rgb(152, 220, 182), // 薄荷绿
        Rgb(0, 156, 138), // 青绿
        // 青、蓝
        Rgb(0, 178, 200), // 青色
        Rgb(40, 148, 200), // 湖蓝
        Rgb(122, 190, 234), // 天蓝
        Rgb(184, 216, 240), // 浅蓝
        Rgb(30, 92, 200), // 蓝色
        Rgb(24, 62, 168), // 宝蓝
        Rgb(22, 40, 108), // 深蓝
        Rgb(30, 38, 66), // 藏青
        // 紫
        Rgb(62, 52, 140), // 靛蓝
        Rgb(132, 62, 170), // 紫色
        Rgb(76, 32, 100), // 深紫
        Rgb(200, 172, 222), // 淡紫
    )

    private val labs: List<Lab> = COLORS.map(ColorMath::rgbToLab)

    private val chroma = DoubleArray(labs.size) { hypot(labs[it].a, labs[it].b) }

    /** 和 [c] 色差最小的名字在表里的位置。 */
    fun nearestIndex(c: Rgb): Int {
        val lab = ColorMath.rgbToLab(c)
        // 先按普通 Lab 距离选一个起点，尽早拿到较小的上界。最终仍按 CIEDE2000，比出并列时取原表靠前的。
        var best = 0
        var nearest = Double.POSITIVE_INFINITY
        for (i in labs.indices) {
            val ref = labs[i]
            val dl = lab.l - ref.l
            val da = lab.a - ref.a
            val db = lab.b - ref.b
            val d = dl * dl + da * da + db * db
            if (d < nearest) {
                best = i
                nearest = d
            }
        }
        val cp = hypot(lab.a, lab.b)
        var bestDe = ColorMath.deltaE2000(lab, labs[best], cp, chroma[best])
        val first = best
        for (i in labs.indices) {
            if (i == first) continue
            val ref = labs[i]
            // 色差的色度项非负（|RT| ≤ 2），SL ≤ 1 + 0.015·|平均亮度 − 50|。
            // 分母再放大一点留出浮点余量，只有光靠亮度差就不可能更近的颜色才能排除。
            val limit = 1.0000001 + 0.015 * abs((lab.l + ref.l) / 2 - 50)
            if (abs(lab.l - ref.l) > bestDe * limit) continue
            val de = ColorMath.deltaE2000(lab, ref, cp, chroma[i])
            if (de < bestDe || (de == bestDe && i < best)) {
                bestDe = de
                best = i
            }
        }
        return best
    }
}
