package dev.toolbox.feature.barcode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BarcodeMathTest {

    @Test
    fun byteCountMatchesThePlatformEvenForMalformedText() {
        for (text in listOf("", "a\u007f\u0080\u07ff\u0800", "螺丝刀🍇", "🔍\uDC00", "\uD800x", "\uD800")) {
            assertEquals(text.toByteArray(Charsets.UTF_8).size, BarcodeMath.utf8Size(text))
        }
    }

    // ── EAN-13 ──

    @Test
    fun `ean check digits match known codes`() {
        assertEquals(2, BarcodeMath.eanCheckDigit("690123456789"))
        assertEquals(1, BarcodeMath.eanCheckDigit("400638133393"))
        assertEquals(7, BarcodeMath.eanCheckDigit("978030640615"))
        assertEquals(0, BarcodeMath.eanCheckDigit("000000000000"))
    }

    @Test
    fun `ean input is checked by length and check digit`() {
        assertEquals(null to CodeResult.Invalid(CodeIssue.EMPTY), BarcodeMath.checkEan(""))
        assertEquals(null to CodeResult.Invalid(CodeIssue.EAN_NEED_DIGITS, 1), BarcodeMath.checkEan("69012345678"))
        assertEquals(null to CodeResult.Invalid(CodeIssue.EMPTY), BarcodeMath.checkEan("abc"))
        assertEquals("6901234567892" to null, BarcodeMath.checkEan("690123456789"))
        assertEquals("6901234567892" to null, BarcodeMath.checkEan("6901234567892"))
        assertEquals(null to CodeResult.Invalid(CodeIssue.EAN_BAD_CHECK, 2), BarcodeMath.checkEan("6901234567893"))
        assertEquals(null to CodeResult.Invalid(CodeIssue.TOO_LONG, 13), BarcodeMath.checkEan("69012345678921"))
    }

    @Test
    fun `digits are sanitized, full width digits become ascii, at most thirteen`() {
        assertEquals("690123", BarcodeMath.sanitizeDigits("69 01-23"))
        assertEquals("690", BarcodeMath.sanitizeDigits("６９０"))
        assertEquals("1234567890123", BarcodeMath.sanitizeDigits("12345678901234567"))
    }

    @Test
    fun `ean is grouped one six six`() {
        assertEquals("6 901234 567892", BarcodeMath.groupEan("6901234567892"))
        assertEquals("690", BarcodeMath.groupEan("690"))
    }

    // ── Code 128 ──

    @Test
    fun `code 128 accepts printable ascii only, up to 32 chars`() {
        assertNull(BarcodeMath.checkCode128("ABC-123 ~"))
        assertEquals(CodeResult.Invalid(CodeIssue.EMPTY), BarcodeMath.checkCode128(""))
        assertEquals(CodeResult.Invalid(CodeIssue.CODE128_BAD_CHAR), BarcodeMath.checkCode128("café"))
        assertEquals(CodeResult.Invalid(CodeIssue.CODE128_BAD_CHAR), BarcodeMath.checkCode128("a\tb"))
        assertNull(BarcodeMath.checkCode128("x".repeat(32)))
        assertEquals(CodeResult.Invalid(CodeIssue.TOO_LONG, 32), BarcodeMath.checkCode128("x".repeat(33)))
    }

    @Test
    fun `code 128 of only spaces counts as empty`() {
        assertEquals(CodeResult.Invalid(CodeIssue.EMPTY), BarcodeMath.checkCode128("   "))
        assertEquals(CodeResult.Invalid(CodeIssue.EMPTY), BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.CODE128, code128 = " ")))
        assertNull(BarcodeMath.checkCode128(" A "))
    }

    // ── Wi-Fi ──

    @Test
    fun `wifi payload escapes special characters and marks hidden networks`() {
        assertEquals(
            "WIFI:T:WPA;S:My\\;Net\\:1;P:a\\\\b\\\"c\\,;H:true;;",
            BarcodeMath.wifiPayload("My;Net:1", "a\\b\"c,", WifiSecurity.WPA, hidden = true),
        )
    }

    @Test
    fun `open wifi has no password field`() {
        assertEquals("WIFI:T:nopass;S:Cafe;;", BarcodeMath.wifiPayload("Cafe", "ignored", WifiSecurity.OPEN, hidden = false))
        assertEquals("WIFI:T:WEP;S:Old;P:12345;;", BarcodeMath.wifiPayload("Old", "12345", WifiSecurity.WEP, hidden = false))
    }

    @Test
    fun `wifi input checks name and password`() {
        assertEquals(CodeResult.Invalid(CodeIssue.WIFI_NO_SSID), BarcodeMath.checkWifi("", "secret12", WifiSecurity.WPA))
        assertEquals(CodeResult.Invalid(CodeIssue.WIFI_SSID_TOO_LONG, 32), BarcodeMath.checkWifi("a".repeat(33), "secret12", WifiSecurity.WPA))
        // 11 个汉字 = 33 字节
        assertEquals(CodeResult.Invalid(CodeIssue.WIFI_SSID_TOO_LONG, 32), BarcodeMath.checkWifi("一二三四五六七八九十一", "secret12", WifiSecurity.WPA))
        assertNull(BarcodeMath.checkWifi("a".repeat(32), "secret12", WifiSecurity.WPA))
        assertEquals(CodeResult.Invalid(CodeIssue.WIFI_NO_PASSWORD), BarcodeMath.checkWifi("Home", "", WifiSecurity.WPA))
        assertEquals(CodeResult.Invalid(CodeIssue.WIFI_NO_PASSWORD), BarcodeMath.checkWifi("Home", "", WifiSecurity.WEP))
        assertNull(BarcodeMath.checkWifi("Home", "", WifiSecurity.OPEN))
    }

    @Test
    fun `short or very long wpa passwords are flagged but not blocked`() {
        val base = BarcodeInputs(kind = CodeKind.WIFI, ssid = "Home", security = WifiSecurity.WPA)
        assertTrue(BarcodeMath.wpaLengthSuspicious(base.copy(password = "1234567")))
        assertFalse(BarcodeMath.wpaLengthSuspicious(base.copy(password = "12345678")))
        assertFalse(BarcodeMath.wpaLengthSuspicious(base.copy(password = "x".repeat(63))))
        assertTrue(BarcodeMath.wpaLengthSuspicious(base.copy(password = "x".repeat(64))))
        assertFalse(BarcodeMath.wpaLengthSuspicious(base.copy(password = "123", security = WifiSecurity.WEP)))
        assertFalse(BarcodeMath.wpaLengthSuspicious(base.copy(password = "")))
    }

    // ── 显示 ──

    @Test
    fun `long text is shortened in the middle and flattened to one line`() {
        assertEquals("hello world", BarcodeMath.ellipsizeMiddle("hello\n  world"))
        val long = "a".repeat(30) + "b".repeat(30)
        val short = BarcodeMath.ellipsizeMiddle(long, max = 11)
        assertEquals("aaaaa…bbbbb", short)
        assertEquals(40, BarcodeMath.ellipsizeMiddle(long).length)
    }

    @Test
    fun `shortening never splits an emoji in half`() {
        // 61 个 UTF-16 单元：照数单元切，前半截停在高位代理上、后半截从低位代理开始
        val text = "a" + "\uD83D\uDE00".repeat(30)
        val short = BarcodeMath.ellipsizeMiddle(text)
        val (head, tail) = short.split("…")
        assertFalse(head.last().isHighSurrogate())
        assertFalse(tail.first().isLowSurrogate())
        assertEquals("a" + "\uD83D\uDE00".repeat(9), head)
        assertEquals("\uD83D\uDE00".repeat(9), tail)
    }

    @Test
    fun `sample fills only the untouched kind`() {
        // 每种类型的示例都能生成
        for (kind in CodeKind.entries) {
            val shown = BarcodeMath.withSample(BarcodeInputs(kind = kind))
            assertFalse("$kind", BarcodeEncoder.build(shown) is CodeResult.Invalid)
        }
        assertEquals(BarcodeMath.SAMPLE_EAN, BarcodeMath.checkEan(BarcodeMath.SAMPLE_EAN).first)
        // 填了内容就不动；只有空白也算填了
        val typed = BarcodeInputs(kind = CodeKind.TEXT, text = "hello")
        assertEquals(typed, BarcodeMath.withSample(typed))
        val blank = BarcodeInputs(kind = CodeKind.TEXT, text = " ")
        assertEquals(blank, BarcodeMath.withSample(blank))
        // 别的类型空着不影响当前类型
        assertEquals("", BarcodeMath.withSample(typed).ean)
        // Wi-Fi：名称、密码填了任何一个就不再用示例；加密方式照用户选的
        val open = BarcodeMath.withSample(BarcodeInputs(kind = CodeKind.WIFI, security = WifiSecurity.OPEN, hidden = true))
        assertEquals(BarcodeMath.SAMPLE_SSID, open.ssid)
        assertEquals(WifiSecurity.OPEN, open.security)
        assertTrue(open.hidden)
        val onlyPassword = BarcodeInputs(kind = CodeKind.WIFI, password = "secret12")
        assertEquals(onlyPassword, BarcodeMath.withSample(onlyPassword))
        // 摘要写的是示例内容
        val sample = BarcodeMath.withSample(BarcodeInputs(kind = CodeKind.WIFI))
        assertEquals(BarcodeMath.SAMPLE_SSID, BarcodeMath.summary(sample, BarcodeEncoder.build(sample)))
    }

    @Test
    fun `summary hides the wifi password and groups ean`() {
        val wifi = BarcodeInputs(kind = CodeKind.WIFI, ssid = "Home", password = "secret12")
        assertEquals("Home", BarcodeMath.summary(wifi, BarcodeEncoder.build(wifi)))
        val ean = BarcodeInputs(kind = CodeKind.EAN13, ean = "690123456789")
        assertEquals("6 901234 567892", BarcodeMath.summary(ean, BarcodeEncoder.build(ean)))
        val empty = BarcodeInputs(kind = CodeKind.TEXT)
        assertNull(BarcodeMath.summary(empty, BarcodeEncoder.build(empty)))
    }

    @Test
    fun `code 128 summary shows the spaces that are encoded`() {
        val inner = BarcodeInputs(kind = CodeKind.CODE128, code128 = "A  B")
        assertEquals("A  B", BarcodeMath.summary(inner, BarcodeEncoder.build(inner)))
        val padded = BarcodeInputs(kind = CodeKind.CODE128, code128 = "SN12345 ")
        assertEquals("SN12345 ", BarcodeMath.summary(padded, BarcodeEncoder.build(padded)))
    }

    @Test
    fun `physical size only with a plausible density`() {
        assertEquals(0.0593f, BarcodeMath.mmPerPx(428f)!!, 0.0001f)
        assertNull(BarcodeMath.mmPerPx(0f))
        assertNull(BarcodeMath.mmPerPx(5000f))
        assertEquals("0.71", BarcodeMath.formatMm(0.712f))
        assertEquals("1.3", BarcodeMath.formatMm(1.26f))
    }

    // ── 提示行 ──

    @Test
    fun `input hint priorities`() {
        val text = BarcodeInputs(kind = CodeKind.TEXT, text = "hello")
        val ok = BarcodeEncoder.build(text)
        // 离上限还远，平常不提示
        assertNull(InputHint.of(text, ok, fullscreenModulePx = 20))
        assertEquals(InputHint.ThinLines(2), InputHint.of(text, ok, fullscreenModulePx = 2))
        // 二维码 3 像素不算细，一维码 2 像素不算细
        assertNull(InputHint.of(text, ok, fullscreenModulePx = 3))
        val code = BarcodeInputs(kind = CodeKind.CODE128, code128 = "AB")
        assertNull(InputHint.of(code, BarcodeEncoder.build(code), 2))
        assertEquals(InputHint.ThinLines(1), InputHint.of(code, BarcodeEncoder.build(code), 1))

        val wifi = BarcodeInputs(kind = CodeKind.WIFI, ssid = "Home", password = "short")
        assertEquals(InputHint.WpaLength, InputHint.of(wifi, BarcodeEncoder.build(wifi), fullscreenModulePx = 1))

        val ean = BarcodeInputs(kind = CodeKind.EAN13, ean = "6901")
        assertNull(InputHint.of(ean, BarcodeEncoder.build(ean), null))
        // EAN-13 线太细时照样提醒
        assertEquals(InputHint.ThinLines(1), InputHint.of(ean.copy(ean = "690123456789"), BarcodeEncoder.build(ean.copy(ean = "690123456789")), 1))
        // 缺名称、缺密码的原因写在主读数区，这里不重复
        val noSsid = BarcodeInputs(kind = CodeKind.WIFI)
        assertNull(InputHint.of(noSsid, BarcodeEncoder.build(noSsid), null))
        val noPassword = BarcodeInputs(kind = CodeKind.WIFI, ssid = "Home")
        assertNull(InputHint.of(noPassword, BarcodeEncoder.build(noPassword), null))
    }

    @Test
    fun `usage hint shows from eighty percent of the limit`() {
        fun textHint(length: Int): InputHint? {
            val inputs = BarcodeInputs(kind = CodeKind.TEXT, text = "a".repeat(length))
            return InputHint.of(inputs, BarcodeEncoder.build(inputs), null)
        }
        assertNull(textHint(409))
        assertEquals(InputHint.Bytes(410, 512, alert = false), textHint(410))
        assertEquals(InputHint.Bytes(512, 512, alert = false), textHint(512))
        assertEquals(InputHint.Bytes(513, 512, alert = true), textHint(513))

        fun codeHint(length: Int): InputHint? {
            val inputs = BarcodeInputs(kind = CodeKind.CODE128, code128 = "A".repeat(length))
            return InputHint.of(inputs, BarcodeEncoder.build(inputs), null)
        }
        assertNull(codeHint(25))
        assertEquals(InputHint.Chars(26, 32, alert = false), codeHint(26))
    }

    // ── 版面 ──

    @Test
    fun `module width is a whole number of pixels`() {
        assertEquals(9, BarcodeLayout.modulePx(1080f, 95, 11))
        assertEquals(0, BarcodeLayout.modulePx(300f, 387, 10))
        assertEquals(4, BarcodeLayout.modulePx(1080f, 95, 11, maxPx = 4))
        assertEquals(0, BarcodeLayout.modulePx(0f, 21, 4))
    }

    @Test
    fun `linear line width is capped at twice the nominal width`() {
        // 428 dpi：0.66 mm ≈ 11.1 像素
        assertEquals(11, BarcodeLayout.linearMaxPx(428f))
        assertEquals(2, BarcodeLayout.linearMaxPx(100f))
        assertEquals(Int.MAX_VALUE, BarcodeLayout.linearMaxPx(0f))
        // 30 mm ≈ 505 像素 < 1080 × 0.7
        assertEquals(505.5f, BarcodeLayout.barLengthPx(1080f, 428f), 0.5f)
        assertEquals(756f, BarcodeLayout.barLengthPx(1080f, 0f), 0.01f)
    }

    @Test
    fun `fullscreen qr uses the short edge, linear the long edge`() {
        val screen = ScreenSpec(1080, 2400, 428f, 428f, 42)
        val qr = (BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = "hello")) as CodeResult.Qr).grid
        // (1080 − 84) / (21 + 8) = 34
        assertEquals(34, BarcodeLayout.fullscreenModulePx(CodeKind.TEXT, qr, screen))
        val ean = (BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.EAN13, ean = "690123456789")) as CodeResult.Linear).grid
        // (2400 − 84) / 117 = 19，被 11 像素封顶
        assertEquals(11, BarcodeLayout.fullscreenModulePx(CodeKind.EAN13, ean, screen))
        val wide = ScreenSpec(2400, 1080, 428f, 300f, 42)
        // 横放时长边是 x
        assertEquals(428f, wide.longEdgeDpi, 0f)
        assertEquals(300f, wide.shortEdgeDpi, 0f)
    }

    @Test
    fun `linear code along the long edge runs top to bottom, centered on whole pixels`() {
        val grid = ModuleGrid(3, 1, booleanArrayOf(true, false, true))
        val p = BarcodeLayout.place(grid, quiet = 1, widthPx = 100f, heightPx = 200f, alongLongEdge = true, barLengthPx = 60f)
        assertTrue(p.vertical)
        // 200 / (3 + 2) = 40
        assertEquals(40f, p.cell, 0f)
        assertEquals(20f, p.originX, 0f)
        assertEquals(40f, p.originY, 0f)
        assertEquals(60f, p.barLength, 0f)
        val flat = BarcodeLayout.place(grid, quiet = 1, widthPx = 100f, heightPx = 200f, alongLongEdge = false)
        assertFalse(flat.vertical)
        assertEquals(20f, flat.cell, 0f)
        assertEquals(20f, flat.originX, 0f)
        assertEquals(200f, flat.barLength, 0f)
    }

    @Test
    fun `too dense previews fall back to fractional cells`() {
        val grid = ModuleGrid(387, 1, BooleanArray(387))
        val p = BarcodeLayout.place(grid, quiet = 10, widthPx = 300f, heightPx = 100f, alongLongEdge = false)
        assertEquals(300f / 407f, p.cell, 1e-4f)
        assertTrue(BarcodeLayout.previewTooDense(CodeKind.CODE128, grid, 300f, 100f))
        assertFalse(BarcodeLayout.previewTooDense(CodeKind.CODE128, grid, 0f, 0f))
    }

    @Test
    fun `qr is centered as a square`() {
        val grid = ModuleGrid(21, 21, BooleanArray(21 * 21))
        val p = BarcodeLayout.place(grid, quiet = 4, widthPx = 300f, heightPx = 240f, alongLongEdge = true)
        // 240 / 29 = 8
        assertEquals(8f, p.cell, 0f)
        assertEquals(66f, p.originX, 0f)
        assertEquals(36f, p.originY, 0f)
    }
}
