package dev.toolbox.feature.colorgen

import androidx.compose.ui.graphics.toArgb
import dev.toolbox.core.camera.Rgb
import dev.toolbox.ui.theme.DefaultCategoryColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorGenMathTest {

    @Test
    fun presetsMatchDesignOrder() {
        assertEquals(12, ColorGenMath.PRESETS.size)
        assertEquals("#FFFFFF", ColorGenMath.PRESETS.first().hex)
        assertEquals("#A2845E", ColorGenMath.PRESETS.last().hex)
        assertEquals(3, ColorGenMath.presetIndex(Rgb(0x0A, 0x84, 0xFF)))
        assertEquals(-1, ColorGenMath.presetIndex(Rgb(1, 2, 3)))
    }

    @Test
    fun channelEditsAreClamped() {
        val c = Rgb(10, 20, 30)
        assertEquals(Rgb(255, 20, 30), ColorGenMath.withChannel(c, Channel.R, 300))
        assertEquals(Rgb(10, 0, 30), ColorGenMath.withChannel(c, Channel.G, -5))
        assertEquals(30, ColorGenMath.channel(c, Channel.B))
    }

    @Test
    fun textColorFollowsContrast() {
        assertTrue(ColorGenMath.textOnInk(Rgb(255, 255, 255)))
        assertTrue(ColorGenMath.textOnInk(Rgb(255, 214, 10)))
        assertFalse(ColorGenMath.textOnInk(Rgb(0x1C, 0x1C, 0x1E)))
        assertFalse(ColorGenMath.textOnInk(Rgb(0x0A, 0x40, 0xA0)))
        // 中等亮度的红色：白字对比度不够，用深色字
        assertTrue(ColorGenMath.textOnInk(Rgb(0xFF, 0x3B, 0x30)))
    }

    @Test
    fun hexInputIsSanitized() {
        assertEquals("#FF00AA", ColorGenMath.sanitizeHexInput("ff00aa"))
        assertEquals("#FF00AA", ColorGenMath.sanitizeHexInput(" #ff 00 aa "))
        assertEquals("#ABC", ColorGenMath.sanitizeHexInput("#abcxyz"))
        assertEquals("#123456", ColorGenMath.sanitizeHexInput("#1234567"))
        assertEquals("#", ColorGenMath.sanitizeHexInput("#"))
    }

    @Test
    fun hexInputAppliesOnlyWhenComplete() {
        assertEquals(Rgb(255, 0, 170), ColorGenMath.parseInput("#FF00AA", final = false))
        assertNull(ColorGenMath.parseInput("#F0A", final = false))
        assertEquals(Rgb(255, 0, 170), ColorGenMath.parseInput("#F0A", final = true))
        assertNull(ColorGenMath.parseInput("#F0", final = true))
    }

    @Test
    fun brightnessSteps() {
        // 第一次调整：不论加减都先到固定的起点档，不从系统亮度设置推
        assertEquals(ColorGenMath.BRIGHTNESS_START, ColorGenMath.stepBrightness(null, up = true))
        assertEquals(ColorGenMath.BRIGHTNESS_START, ColorGenMath.stepBrightness(null, up = false))
        assertEquals(70, ColorGenMath.stepBrightness(60, up = true))
        assertEquals(50, ColorGenMath.stepBrightness(60, up = false))
        assertEquals(100, ColorGenMath.stepBrightness(100, up = true))
        assertEquals(10, ColorGenMath.stepBrightness(10, up = false))
    }

    @Test
    fun uiStateDerivations() {
        val s = ColorGenUiState(color = Rgb(1, 2, 3))
        assertEquals(2, ColorGenMath.channel(s.color, Channel.G))
        assertEquals(-1, s.presetIndex)
        assertEquals(0, ColorGenUiState(color = ColorGenMath.PRESETS.first()).presetIndex)
    }

    // ── 粘贴 ──

    @Test
    fun pasteAcceptsHex() {
        val c = Rgb(0xE8, 0xD3, 0x97)
        assertEquals(c, ColorGenMath.parseColorText("#E8D397"))
        assertEquals(c, ColorGenMath.parseColorText("e8d397"))
        assertEquals(c, ColorGenMath.parseColorText("  #e8D397\n"))
        // 全角空格、不换行空格也当空白去掉
        assertEquals(c, ColorGenMath.parseColorText("\u3000#E8D397\u00A0"))
        assertEquals(Rgb(0xAA, 0xBB, 0xCC), ColorGenMath.parseColorText("#abc"))
        assertEquals(Rgb(0xAA, 0xBB, 0xCC), ColorGenMath.parseColorText("ABC"))
        // 不带「#」的 3 位、6 位都按十六进制认：恰好全是十六进制字母的词也会被认成颜色（说明里写明了）
        assertEquals(Rgb(0xBB, 0xAA, 0xDD), ColorGenMath.parseColorText("bad"))
        assertEquals(Rgb(0x12, 0x34, 0x56), ColorGenMath.parseColorText("123456"))
    }

    @Test
    fun pasteAcceptsDecimal() {
        val c = Rgb(232, 211, 151)
        listOf(
            "rgb(232, 211, 151)",
            "RGB(232,211,151)",
            "rgb (232 211 151)",
            "rgb( 232 , 211 , 151 )",
            "232, 211, 151",
            "232,211,151",
            "232 211 151",
            "232  211\t151",
            "232，211，151",
            "rgb（232，211，151）",
            "232\u3000211\u3000151",
            "  rgb(232, 211, 151)\n",
            "232, 211 151",
        ).forEach { assertEquals(it, c, ColorGenMath.parseColorText(it)) }
        assertEquals(Rgb(0, 0, 0), ColorGenMath.parseColorText("0 0 0"))
        assertEquals(Rgb(255, 255, 255), ColorGenMath.parseColorText("255,255,255"))
        assertEquals(Rgb(7, 8, 9), ColorGenMath.parseColorText("007, 008, 009"))
    }

    @Test
    fun pasteRejectsOutOfRange() {
        listOf("256, 0, 0", "rgb(0, 0, 300)", "1000 0 0", "-1, 0, 0", "rgb(0, -5, 0)", "99999999999, 0, 0")
            .forEach { assertNull(it, ColorGenMath.parseColorText(it)) }
    }

    @Test
    fun pasteRejectsGarbage() {
        listOf(
            "", "   ", "\n", "hello", "颜色", "#GGHHII", "#12345", "#1234567", "1234567",
            // 4 位带透明度的简写不认
            "#F00F", "F00F",
            // 少一个、多一个数，带透明度，小数、百分数
            "rgb(1, 2)", "1 2", "rgb(1, 2, 3, 4)", "1, 2, 3, 4", "rgba(1, 2, 3, 0.5)", "rgba(1, 2, 3)",
            "1.5, 2, 3", "rgb(100%, 0%, 0%)",
            // 夹在别的字里、多了标点
            "color: #FF0000", "#FF0000;", "1,2,3,", ",1,2,3", "1,,2,3", "rgb(1, 2, 3))", "rgb 1 2 3",
            "hsl(0, 100%, 50%)",
            // 太长
            "1" + " ".repeat(70) + "2 3",
        ).forEach { assertNull(it, ColorGenMath.parseColorText(it)) }
    }

    @Test
    fun pasteEightDigitHexOnlyWhenOpaqueEitherWay() {
        val blue = Rgb(0x21, 0x96, 0xF3)
        // Android 的 AARRGGBB：开头 FF，结尾不是
        assertEquals(blue, ColorGenMath.parseColorText("#FF2196F3"))
        assertEquals(blue, ColorGenMath.parseColorText("ff2196f3"))
        // CSS 的 RRGGBBAA：结尾 FF，开头不是
        assertEquals(blue, ColorGenMath.parseColorText("#2196F3FF"))
        // 两种读法都不透明，颜色也一样
        assertEquals(Rgb(255, 255, 255), ColorGenMath.parseColorText("#FFFFFFFF"))
        // 两种读法都不透明、颜色不同：既是红也是蓝，不猜
        assertNull(ColorGenMath.parseColorText("#FF0000FF"))
        // 半透明：屏幕上显示不出来
        assertNull(ColorGenMath.parseColorText("#80FF0000"))
        assertNull(ColorGenMath.parseColorText("#2196F380"))
        assertNull(ColorGenMath.parseColorText("#00000000"))
    }

    @Test
    fun copiedHexAndRgbPasteBack() {
        val all = ColorGenMath.PRESETS + listOf(Rgb(0, 0, 0), Rgb(1, 2, 3), Rgb(0xE8, 0xD3, 0x97))
        for (c in all) {
            assertEquals(c, ColorGenMath.parseColorText(c.hex))
            assertEquals(c, ColorGenMath.parseColorText("rgb(${c.r}, ${c.g}, ${c.b})"))
            assertEquals(c, ColorGenMath.parseColorText("${c.r} ${c.g} ${c.b}"))
        }
    }

    // ── 输入框 ──

    @Test
    fun channelInputParsing() {
        assertEquals(ChannelInput.Empty, ColorGenMath.channelInput(""))
        assertEquals(ChannelInput.Value(0), ColorGenMath.channelInput("0"))
        assertEquals(ChannelInput.Value(255), ColorGenMath.channelInput("255"))
        assertEquals(ChannelInput.Value(7), ColorGenMath.channelInput("007"))
        assertEquals(ChannelInput.Invalid, ColorGenMath.channelInput("256"))
        assertEquals(ChannelInput.Invalid, ColorGenMath.channelInput("1000"))
        assertEquals(ChannelInput.Invalid, ColorGenMath.channelInput("12a"))
        assertEquals(ChannelInput.Invalid, ColorGenMath.channelInput("-1"))
    }

    @Test
    fun channelInputIsSanitized() {
        assertEquals("255", ColorGenMath.sanitizeChannelInput("２５５"))
        assertEquals("123", ColorGenMath.sanitizeChannelInput(" 1a2-3 "))
        // 多留一位：粘贴「1000」提示越界，而不是悄悄变成 100
        assertEquals("1000", ColorGenMath.sanitizeChannelInput("1000"))
        assertEquals("1234", ColorGenMath.sanitizeChannelInput("123456"))
        assertEquals("", ColorGenMath.sanitizeChannelInput("abc"))
    }

    @Test
    fun hexCommit() {
        assertEquals(HexCommit.Revert, ColorGenMath.commitHex("#"))
        assertEquals(HexCommit.Revert, ColorGenMath.commitHex(""))
        assertEquals(HexCommit.Apply(Rgb(255, 0, 170)), ColorGenMath.commitHex("#F0A"))
        assertEquals(HexCommit.Apply(Rgb(255, 0, 170)), ColorGenMath.commitHex("#FF00AA"))
        assertEquals(HexCommit.Invalid, ColorGenMath.commitHex("#F"))
        assertEquals(HexCommit.Invalid, ColorGenMath.commitHex("#F0"))
        assertEquals(HexCommit.Invalid, ColorGenMath.commitHex("#F0A1"))
        assertEquals(HexCommit.Invalid, ColorGenMath.commitHex("#F0A12"))
    }

    @Test
    fun channelFieldFollowsColorWhenNotTyping() {
        // 点了预设、粘贴、在别的框里改了：没在输入的框跟着变
        assertEquals("34", ColorGenMath.resyncChannel("12", focused = false, value = 34))
        // 离开输入框时，越界的、空着的都恢复成当前值；前导零也规整掉
        assertEquals("30", ColorGenMath.resyncChannel("300", focused = false, value = 30))
        assertEquals("30", ColorGenMath.resyncChannel("", focused = false, value = 30))
        assertEquals("7", ColorGenMath.resyncChannel("007", focused = false, value = 7))
        // 已经一样就不动
        assertNull(ColorGenMath.resyncChannel("34", focused = false, value = 34))
    }

    @Test
    fun channelFieldKeepsWhatUserIsTyping() {
        // 颜色正是这个框刚改出来的：框里的写法不动（不把「007」改成「7」，光标不跳）
        assertNull(ColorGenMath.resyncChannel("007", focused = true, value = 7))
        assertNull(ColorGenMath.resyncChannel("25", focused = true, value = 25))
        // 正在输入时别处改了颜色（点了预设、粘贴）：以新颜色为准
        assertEquals("255", ColorGenMath.resyncChannel("25", focused = true, value = 255))
        assertEquals("255", ColorGenMath.resyncChannel("300", focused = true, value = 255))
        assertEquals("40", ColorGenMath.resyncChannel("", focused = true, value = 40))
    }

    @Test
    fun hexFieldSync() {
        val yellow = Rgb(0xE8, 0xD3, 0x97)
        val red = Rgb(0xFF, 0x3B, 0x30)
        assertEquals("#E8D397", ColorGenMath.resyncHex("#FF00AA", focused = false, color = yellow))
        assertEquals("#E8D397", ColorGenMath.resyncHex("#E8D", focused = false, color = yellow))
        assertNull(ColorGenMath.resyncHex("#E8D397", focused = false, color = yellow))
        // 正在输入：刚输满 6 位、颜色就是它，不动
        assertNull(ColorGenMath.resyncHex("#E8D397", focused = true, color = yellow))
        // 正在输入、还没输完时点了预设：换成新颜色
        assertEquals("#FF3B30", ColorGenMath.resyncHex("#E8D3", focused = true, color = red))
        assertEquals("#FF3B30", ColorGenMath.resyncHex("#E8D397", focused = true, color = red))
    }

    // ── 分类主题色 ──

    @Test
    fun rgbOfArgb() {
        assertEquals(Rgb(0xE8, 0xD3, 0x97), ColorGenMath.rgbOf(0xFFE8D397.toInt()))
        // 透明度不管
        assertEquals(Rgb(0x12, 0x34, 0x56), ColorGenMath.rgbOf(0x00123456))
        for (c in ColorGenMath.PRESETS) assertEquals(c, ColorGenMath.rgbOf(c.argb))
    }

    @Test
    fun categoryColorsComeFromThemeAndStandApart() {
        val theme = DefaultCategoryColors.all.map { ColorGenMath.rgbOf(it.container.toArgb()) }
        // 默认的光与色（首页那块黄色）
        assertEquals(Rgb(0xE8, 0xD3, 0x97), ColorGenMath.rgbOf(DefaultCategoryColors.light.container.toArgb()))
        assertEquals(7, theme.size)
        // 七个各不相同，也不和常用色重复：选中时只有一格亮
        assertEquals(7, theme.toSet().size)
        assertTrue(theme.none { it in ColorGenMath.PRESETS })
        // 进页面时（光的黄色）读数用深色字
        assertTrue(ColorGenMath.textOnInk(theme.first()))
    }

    @Test
    fun hsvRoundTripsEveryPreset() {
        for (c in ColorGenMath.PRESETS) assertEquals(c, ColorGenMath.rgbOf(ColorGenMath.hsvOf(c)))
        assertEquals(Rgb(255, 0, 0), ColorGenMath.rgbOf(Hsv(0f, 1f, 1f)))
        assertEquals(Rgb(0, 255, 0), ColorGenMath.rgbOf(Hsv(120f, 1f, 1f)))
        assertEquals(Rgb(0, 0, 255), ColorGenMath.rgbOf(Hsv(240f, 1f, 1f)))
        assertEquals(Rgb(255, 0, 255), ColorGenMath.rgbOf(Hsv(300f, 1f, 1f)))
        assertEquals(Rgb(255, 0, 0), ColorGenMath.rgbOf(Hsv(360f, 1f, 1f)))
        assertEquals(Hsv(240f, 1f, 1f), ColorGenMath.hsvOf(Rgb(0, 0, 255)))
        assertEquals(Hsv(0f, 0f, 1f), ColorGenMath.hsvOf(Rgb(255, 255, 255)))
    }

    @Test
    fun followKeepsHueForGrayAndBlack() {
        val blue = Hsv(220f, 0.8f, 0.9f)
        // 拖出来的颜色回到这里：原样保留
        assertEquals(blue, ColorGenMath.follow(ColorGenMath.rgbOf(blue), blue))
        // 灰色：色相不跳
        assertEquals(Hsv(220f, 0f, 0.5019608f), ColorGenMath.follow(Rgb(128, 128, 128), blue))
        // 黑色：色相和饱和度都留着
        assertEquals(Hsv(220f, 0.8f, 0f), ColorGenMath.follow(Rgb(0, 0, 0), blue))
        // 有颜色的：直接换
        assertEquals(Hsv(0f, 1f, 1f), ColorGenMath.follow(Rgb(255, 0, 0), blue))
    }
}
