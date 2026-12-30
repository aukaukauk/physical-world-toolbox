package dev.toolbox.feature.barcode

import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BarcodeEncoderTest {

    @Test
    fun builtInQrExamplesKeepAllOptionsAndIgnoreInactiveSecrets() {
        for (level in QrLevel.entries) {
            val text = BarcodeInputs(text = BarcodeMath.SAMPLE_TEXT, level = level)
            val expected = BarcodeEncoder.qr(text.text, level).grid!!
            assertTrue(expected.cells.contentEquals(BarcodeEncoder.build(text.copy(password = "另一个标签")).grid!!.cells))
            for (security in WifiSecurity.entries) for (hidden in listOf(true, false)) {
                val wifi = BarcodeInputs(
                    kind = CodeKind.WIFI,
                    ssid = BarcodeMath.SAMPLE_SSID,
                    password = BarcodeMath.SAMPLE_PASSWORD,
                    level = level,
                    security = security,
                    hidden = hidden,
                )
                val raw = BarcodeEncoder.qr(BarcodeEncoder.wifiContent(wifi), level).grid!!
                assertTrue(raw.cells.contentEquals(BarcodeEncoder.build(wifi).grid!!.cells))
                val other = wifi.copy(ssid = "工作室")
                val once = BarcodeEncoder.build(other).grid!!
                assertTrue(!raw.cells.contentEquals(once.cells))
                assertTrue(once !== BarcodeEncoder.build(other).grid)
            }
        }
    }

    /** 把模块阵画成灰度图（黑 0、白 255），四周留 [quiet] 个模块的静区；一维码画 [rows] 行高。 */
    private fun render(grid: ModuleGrid, quiet: Int, scale: Int, rows: Int = 0): PlanarYUVLuminanceSource {
        val linear = grid.height == 1
        val w = (grid.width + 2 * quiet) * scale
        val h = if (linear) rows else (grid.height + 2 * quiet) * scale
        val pixels = ByteArray(w * h) { 0xFF.toByte() }
        for (py in 0 until h) {
            for (px in 0 until w) {
                val mx = px / scale - quiet
                val my = if (linear) 0 else py / scale - quiet
                if (mx in 0 until grid.width && my in 0 until grid.height && grid[mx, my]) pixels[py * w + px] = 0
            }
        }
        return PlanarYUVLuminanceSource(pixels, w, h, 0, 0, w, h, false)
    }

    private fun decodeQr(result: CodeResult): String {
        val qr = result as CodeResult.Qr
        val source = render(qr.grid, BarcodeLayout.QR_QUIET, scale = 6)
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    }

    private fun decodeLinear(result: CodeResult, quiet: Int): String {
        val linear = result as CodeResult.Linear
        val source = render(linear.grid, quiet, scale = 3, rows = 60)
        return MultiFormatReader().decode(BinaryBitmap(GlobalHistogramBinarizer(source))).text
    }

    // ── 二维码 ──

    @Test
    fun `short ascii text is a version 1 qr code that decodes back`() {
        val result = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = "hello"))
        val qr = result as CodeResult.Qr
        assertEquals(1, qr.version)
        assertEquals(21, qr.grid.width)
        assertEquals(21, qr.grid.height)
        assertEquals(5, qr.bytes)
        assertEquals("hello", decodeQr(result))
    }

    @Test
    fun `chinese text round trips as utf-8`() {
        val text = "你好，世界"
        val result = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = text))
        assertEquals(15, (result as CodeResult.Qr).bytes)
        assertEquals(text, decodeQr(result))
    }

    @Test
    fun `wifi payload round trips`() {
        val inputs = BarcodeInputs(kind = CodeKind.WIFI, ssid = "My;Net", password = "pa:ss,word", hidden = true)
        assertEquals("WIFI:T:WPA;S:My\\;Net;P:pa\\:ss\\,word;H:true;;", decodeQr(BarcodeEncoder.build(inputs)))
    }

    @Test
    fun `higher error correction needs more modules`() {
        val text = "https://example.com/some/longer/path?with=query"
        val low = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = text, level = QrLevel.L)) as CodeResult.Qr
        val high = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = text, level = QrLevel.H)) as CodeResult.Qr
        assertTrue(high.version > low.version)
        assertEquals(text, decodeQr(high))
    }

    @Test
    fun `qr content is limited to 512 bytes`() {
        val ok = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = "a".repeat(512), level = QrLevel.H))
        assertTrue(ok is CodeResult.Qr)
        assertEquals(
            CodeResult.Invalid(CodeIssue.TOO_LONG, 512),
            BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = "a".repeat(513))),
        )
        // 171 个汉字 = 513 字节
        assertEquals(
            CodeResult.Invalid(CodeIssue.TOO_LONG, 512),
            BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = "码".repeat(171))),
        )
    }

    @Test
    fun `wifi with a valid name but an overlong password is limited by total bytes`() {
        val inputs = BarcodeInputs(kind = CodeKind.WIFI, ssid = "Home", password = "p".repeat(500))
        assertEquals(CodeResult.Invalid(CodeIssue.TOO_LONG, 512), BarcodeEncoder.build(inputs))
    }

    @Test
    fun `overlong wifi name has its own issue separate from total length`() {
        val inputs = BarcodeInputs(kind = CodeKind.WIFI, ssid = "a".repeat(33), password = "secret12")
        assertEquals(CodeResult.Invalid(CodeIssue.WIFI_SSID_TOO_LONG, 32), BarcodeEncoder.build(inputs))
    }

    @Test
    fun `text of only spaces and line breaks counts as empty`() {
        assertEquals(CodeResult.Invalid(CodeIssue.EMPTY), BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = "   ")))
        assertEquals(CodeResult.Invalid(CodeIssue.EMPTY), BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = " \n\t\n")))
        // 前后带空白但有可见字符时照常生成，空白原样编进去
        val padded = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT, text = " hi "))
        assertEquals(" hi ", decodeQr(padded))
    }

    @Test
    fun `empty or incomplete input does not reach the encoder`() {
        assertEquals(CodeResult.Invalid(CodeIssue.EMPTY), BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.TEXT)))
        assertEquals(CodeResult.Invalid(CodeIssue.WIFI_NO_SSID), BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.WIFI)))
        assertEquals(
            CodeResult.Invalid(CodeIssue.WIFI_NO_PASSWORD),
            BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.WIFI, ssid = "Home")),
        )
        assertTrue(BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.WIFI, ssid = "Home", security = WifiSecurity.OPEN)) is CodeResult.Qr)
    }

    // ── 一维码 ──

    @Test
    fun `ean-13 from 12 or 13 digits gives the same 95 modules`() {
        val fromTwelve = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.EAN13, ean = "690123456789")) as CodeResult.Linear
        val fromThirteen = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.EAN13, ean = "6901234567892")) as CodeResult.Linear
        assertEquals("6901234567892", fromTwelve.text)
        assertEquals(2, fromTwelve.checkDigit)
        assertEquals(95, fromTwelve.grid.width)
        assertEquals(1, fromTwelve.grid.height)
        assertTrue(fromTwelve.grid.cells.contentEquals(fromThirteen.grid.cells))
        val cells = fromTwelve.grid.cells
        // 起始符、中间分隔符、终止符
        assertEquals(listOf(true, false, true), cells.slice(0..2))
        assertEquals(listOf(false, true, false, true, false), cells.slice(45..49))
        assertEquals(listOf(true, false, true), cells.slice(92..94))
    }

    @Test
    fun `ean-13 round trips`() {
        val result = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.EAN13, ean = "6901234567892"))
        assertEquals("6901234567892", decodeLinear(result, BarcodeLayout.EAN_QUIET))
    }

    @Test
    fun `wrong ean check digit is reported with the right one`() {
        assertEquals(
            CodeResult.Invalid(CodeIssue.EAN_BAD_CHECK, 2),
            BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.EAN13, ean = "6901234567893")),
        )
        assertEquals(
            CodeResult.Invalid(CodeIssue.EAN_NEED_DIGITS, 1),
            BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.EAN13, ean = "69012345678")),
        )
    }

    @Test
    fun `code 128 round trips and has the expected module count`() {
        val result = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.CODE128, code128 = "ABC-123"))
        val linear = result as CodeResult.Linear
        // 起始符、数据、校验符各 11 个模块，终止符 13 个
        assertEquals(2, linear.grid.width % 11)
        assertEquals(null, linear.checkDigit)
        assertEquals("ABC-123", decodeLinear(result, BarcodeLayout.CODE128_QUIET))
    }

    @Test
    fun `code 128 digits only also round trips`() {
        val result = BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.CODE128, code128 = "0123456789"))
        assertEquals("0123456789", decodeLinear(result, BarcodeLayout.CODE128_QUIET))
    }

    @Test
    fun `code 128 rejects non ascii`() {
        assertEquals(
            CodeResult.Invalid(CodeIssue.CODE128_BAD_CHAR),
            BarcodeEncoder.build(BarcodeInputs(kind = CodeKind.CODE128, code128 = "café")),
        )
    }
}
