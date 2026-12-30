package dev.toolbox.feature.barcode

import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.oned.Code128Writer
import com.google.zxing.oned.EAN13Writer
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

/**
 * 把输入编成模块阵。纯函数，不碰安卓，单元测试里能整条跑通「编码 → 画成灰度图 → 解码」。
 *
 * ZXing 的 [WriterException] 是受检异常，Kotlin 不提醒，这里自己接住。
 */
object BarcodeEncoder {

    /**
     * 首屏同步编码示例。只记工具内置的固定组合，惰性闭包只捕获枚举或布尔值，
     * 不让用户输入（尤其是其他标签的 Wi-Fi 密码）跟着缓存活到页面以外。
     */
    private object Examples {
        val text = QrLevel.entries.map { level -> lazy { qr(BarcodeMath.SAMPLE_TEXT, level) } }
        val wifi = WifiSecurity.entries.map { security ->
            listOf(false, true).map { hidden ->
                QrLevel.entries.map { level ->
                    lazy {
                        val content = BarcodeMath.wifiPayload(BarcodeMath.SAMPLE_SSID, BarcodeMath.SAMPLE_PASSWORD, security, hidden)
                        qr(content, level)
                    }
                }
            }
        }
        val ean by lazy { encode(BarcodeInputs(kind = CodeKind.EAN13, ean = BarcodeMath.SAMPLE_EAN)) }
        val code128 by lazy { encode(BarcodeInputs(kind = CodeKind.CODE128, code128 = BarcodeMath.SAMPLE_CODE128)) }
    }

    fun build(inputs: BarcodeInputs): CodeResult {
        when (inputs.kind) {
            CodeKind.TEXT -> if (inputs.text == BarcodeMath.SAMPLE_TEXT) return Examples.text[inputs.level.ordinal].value
            CodeKind.WIFI -> if (inputs.ssid == BarcodeMath.SAMPLE_SSID && inputs.password == BarcodeMath.SAMPLE_PASSWORD) {
                return Examples.wifi[inputs.security.ordinal][if (inputs.hidden) 1 else 0][inputs.level.ordinal].value
            }
            CodeKind.EAN13 -> if (inputs.ean == BarcodeMath.SAMPLE_EAN) return Examples.ean
            CodeKind.CODE128 -> if (inputs.code128 == BarcodeMath.SAMPLE_CODE128) return Examples.code128
        }
        return encode(inputs)
    }

    private fun encode(inputs: BarcodeInputs): CodeResult = when (inputs.kind) {
        CodeKind.WIFI -> BarcodeMath.checkWifi(inputs.ssid, inputs.password, inputs.security)
            ?: qr(wifiContent(inputs), inputs.level)
        // 只有空格、换行时也当没填：摘要压掉空白后什么都看不出，用户无从核对编进去的是什么
        CodeKind.TEXT -> if (inputs.text.isBlank()) CodeResult.Invalid(CodeIssue.EMPTY) else qr(inputs.text, inputs.level)
        CodeKind.EAN13 -> {
            val (thirteen, issue) = BarcodeMath.checkEan(inputs.ean)
            issue ?: linear(EAN13Writer().runCatchingEncode(thirteen!!), thirteen, thirteen.last() - '0')
        }
        CodeKind.CODE128 -> BarcodeMath.checkCode128(inputs.code128)
            ?: linear(Code128Writer().runCatchingEncode(inputs.code128), inputs.code128, null)
    }

    /** Wi-Fi 二维码里实际放的内容。 */
    fun wifiContent(inputs: BarcodeInputs): String =
        BarcodeMath.wifiPayload(inputs.ssid, inputs.password, inputs.security, inputs.hidden)

    /**
     * 编二维码。内容全是 ASCII 时不带提示（按 ZXing 默认的 ISO-8859-1 取字节，结果一样）；
     * 有别的字符时要声明 UTF-8，否则 ZXing 把中文编成「?」。带这个提示时它会写入 UTF-8 的 ECI 段。
     */
    fun qr(content: String, level: QrLevel): CodeResult {
        val bytes = BarcodeMath.utf8Size(content)
        if (bytes > BarcodeMath.QR_MAX_BYTES) return CodeResult.Invalid(CodeIssue.TOO_LONG, BarcodeMath.QR_MAX_BYTES)
        val hints = if (content.all { it.code < 0x80 }) null else mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")
        val code = try {
            Encoder.encode(content, level.zxing, hints)
        } catch (_: WriterException) {
            return CodeResult.Invalid(CodeIssue.TOO_LONG, BarcodeMath.QR_MAX_BYTES)
        }
        val matrix = code.matrix
        val w = matrix.width
        val h = matrix.height
        val cells = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) cells[y * w + x] = matrix.get(x, y).toInt() == 1
        return CodeResult.Qr(ModuleGrid(w, h, cells), code.version.versionNumber, bytes)
    }

    private fun linear(modules: BooleanArray?, text: String, checkDigit: Int?): CodeResult =
        if (modules == null || modules.isEmpty()) {
            CodeResult.Invalid(CodeIssue.CODE128_BAD_CHAR)
        } else {
            CodeResult.Linear(ModuleGrid(modules.size, 1, modules), text, checkDigit)
        }

    /** 输入已经校验过，ZXing 仍然拒绝时（不该发生）按不能生成处理，不让页面崩。 */
    private fun com.google.zxing.oned.OneDimensionalCodeWriter.runCatchingEncode(text: String): BooleanArray? =
        try {
            encode(text)
        } catch (_: IllegalArgumentException) {
            null
        }

    private val QrLevel.zxing: ErrorCorrectionLevel
        get() = when (this) {
            QrLevel.L -> ErrorCorrectionLevel.L
            QrLevel.M -> ErrorCorrectionLevel.M
            QrLevel.Q -> ErrorCorrectionLevel.Q
            QrLevel.H -> ErrorCorrectionLevel.H
        }
}
