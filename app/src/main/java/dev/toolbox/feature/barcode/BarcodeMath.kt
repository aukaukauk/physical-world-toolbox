package dev.toolbox.feature.barcode

import dev.toolbox.core.fixed
import dev.toolbox.core.utf8ByteCount
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 生成哪种码。顺序就是页面上类型选项的顺序（`barcode_kinds`）。 */
enum class CodeKind {
    TEXT, EAN13, CODE128, WIFI;

    /** 文字和 Wi-Fi 编成二维码，另外两种是一维码。 */
    val isQr: Boolean get() = this == TEXT || this == WIFI
}

/** Wi-Fi 的加密方式。顺序同 `barcode_wifi_security`。WPA3 过渡模式也写 WPA，扫码端都认。 */
enum class WifiSecurity { WPA, WEP, OPEN }

/** 二维码纠错等级，从低到高。顺序同 `barcode_levels`。 */
enum class QrLevel { L, M, Q, H }

/** 内容为什么还不能生成。 */
enum class CodeIssue {
    /** 什么都没填。 */
    EMPTY,

    /** 超过上限；[CodeResult.Invalid.arg] 是上限（字节数或字符数）。 */
    TOO_LONG,

    /** Wi-Fi 名称超过 32 字节；arg 是上限。和整段内容超长分开，页面不必靠上限数值猜是哪一种。 */
    WIFI_SSID_TOO_LONG,

    /** EAN-13 不足 12 位；arg 是还差几位。 */
    EAN_NEED_DIGITS,

    /** EAN-13 输满 13 位但校验位不对；arg 是正确的校验位。 */
    EAN_BAD_CHECK,

    /** Code 128 里有 0x20–0x7E 以外的字符。 */
    CODE128_BAD_CHAR,

    /** Wi-Fi 名称为空。 */
    WIFI_NO_SSID,

    /** 选了 WPA / WEP 但密码为空。 */
    WIFI_NO_PASSWORD,
}

/**
 * 页面上的全部输入。只在 ViewModel 内存里，离开页面即丢；Wi-Fi 密码也不落盘（密码框不进 saved state）。
 * 四种类型各有各的输入，切换类型时别的类型填过的内容保留。
 * 当前类型什么都没填时，页面显示的是示例内容的码（[BarcodeMath.withSample]）。
 */
data class BarcodeInputs(
    val kind: CodeKind = CodeKind.TEXT,
    val ssid: String = "",
    val password: String = "",
    val security: WifiSecurity = WifiSecurity.WPA,
    val hidden: Boolean = false,
    val text: String = "",
    val ean: String = "",
    val code128: String = "",
    val level: QrLevel = QrLevel.M,
)

/** 编码结果。 */
sealed interface CodeResult {
    /** 二维码：[bytes] 是内容的 UTF-8 字节数。 */
    data class Qr(val grid: ModuleGrid, val version: Int, val bytes: Int) : CodeResult

    /** 一维码：[text] 是实际编进去的内容（EAN-13 补全后的 13 位）；[checkDigit] 只有 EAN-13 有。 */
    data class Linear(val grid: ModuleGrid, val text: String, val checkDigit: Int?) : CodeResult

    /** 不能生成；[arg] 的含义见 [CodeIssue] 各项。 */
    data class Invalid(val issue: CodeIssue, val arg: Int = 0) : CodeResult
}

/** 有效结果的模块阵；无效时为 null。 */
val CodeResult.grid: ModuleGrid?
    get() = when (this) {
        is CodeResult.Qr -> grid
        is CodeResult.Linear -> grid
        is CodeResult.Invalid -> null
    }

/** 输入、校验、拼内容的纯函数。 */
object BarcodeMath {

    /** 二维码内容的上限（UTF-8 字节）。再长格子太密，手机屏幕上很难扫出来。 */
    const val QR_MAX_BYTES = 512

    /** Wi-Fi 名称最长 32 字节（802.11 的 SSID 上限）。 */
    const val SSID_MAX_BYTES = 32

    /** Code 128 的字符上限：再长，一条线在手机屏幕上只剩一两个像素。 */
    const val CODE128_MAX_CHARS = 32

    const val EAN_DIGITS = 13

    /** WPA 密码（口令）的合法长度。 */
    val WPA_PASSWORD_LENGTH = 8..63

    // ── 示例内容 ──

    /** 文字二维码的示例：本项目的仓库地址。 */
    const val SAMPLE_TEXT = "https://github.com/aukaukauk/physical-world-toolbox"

    /** EAN-13 的示例：教材里常用的 690 开头的假商品码，校验位正确。 */
    const val SAMPLE_EAN = "6901234567892"

    const val SAMPLE_CODE128 = "TOOLBOX"
    const val SAMPLE_SSID = "Toolbox"
    const val SAMPLE_PASSWORD = "12345678"

    /**
     * 当前类型的内容一个字都没填时，换成示例内容，页面一打开就有一个能扫的码；填了任何内容就原样返回。
     * Wi-Fi 要名称和密码都空着才算没填（加密方式、是否隐藏照用户选的）。只有空白字符不算没填，仍按原样报「没有内容」。
     */
    fun withSample(inputs: BarcodeInputs): BarcodeInputs = when (inputs.kind) {
        CodeKind.TEXT -> if (inputs.text.isEmpty()) inputs.copy(text = SAMPLE_TEXT) else inputs
        CodeKind.EAN13 -> if (inputs.ean.isEmpty()) inputs.copy(ean = SAMPLE_EAN) else inputs
        CodeKind.CODE128 -> if (inputs.code128.isEmpty()) inputs.copy(code128 = SAMPLE_CODE128) else inputs
        CodeKind.WIFI ->
            if (inputs.ssid.isEmpty() && inputs.password.isEmpty()) {
                inputs.copy(ssid = SAMPLE_SSID, password = SAMPLE_PASSWORD)
            } else {
                inputs
            }
    }

    // ── EAN-13 ──

    /** 前 12 位算校验位：从左数第 1、3、5… 位乘 1，第 2、4、6… 位乘 3。 */
    fun eanCheckDigit(twelve: String): Int {
        require(twelve.length == 12 && twelve.all { it in '0'..'9' }) { "need 12 digits" }
        var sum = 0
        twelve.forEachIndexed { i, c -> sum += (c - '0') * if (i % 2 == 0) 1 else 3 }
        return (10 - sum % 10) % 10
    }

    /**
     * 校验 EAN-13 输入：12 位补校验位，13 位核对校验位。合规时返回 13 位字符串，否则返回问题。
     * 输入里的非数字字符先去掉（输入框已经过滤过，这里再保险一次）。
     */
    fun checkEan(input: String): Pair<String?, CodeResult.Invalid?> {
        val digits = sanitizeDigits(input, Int.MAX_VALUE)
        return when {
            digits.isEmpty() -> null to CodeResult.Invalid(CodeIssue.EMPTY)
            digits.length < 12 -> null to CodeResult.Invalid(CodeIssue.EAN_NEED_DIGITS, 12 - digits.length)
            digits.length == 12 -> digits + eanCheckDigit(digits) to null
            digits.length == EAN_DIGITS -> {
                val expected = eanCheckDigit(digits.substring(0, 12))
                if (digits.last() - '0' == expected) {
                    digits to null
                } else {
                    null to CodeResult.Invalid(CodeIssue.EAN_BAD_CHECK, expected)
                }
            }
            else -> null to CodeResult.Invalid(CodeIssue.TOO_LONG, EAN_DIGITS)
        }
    }

    /** 只留数字（全角数字转成半角，中文输入法常打出全角），最多 [max] 位。 */
    fun sanitizeDigits(input: String, max: Int = EAN_DIGITS): String = buildString {
        for (c in input) {
            if (length >= max) break
            when (c) {
                in '0'..'9' -> append(c)
                in '０'..'９' -> append('0' + (c - '０'))
            }
        }
    }

    /** EAN-13 分组显示：`6 901234 567892`（首位、左半 6 位、右半 6 位）。不是 13 位时原样返回。 */
    fun groupEan(thirteen: String): String =
        if (thirteen.length != EAN_DIGITS) thirteen else "${thirteen[0]} ${thirteen.substring(1, 7)} ${thirteen.substring(7)}"

    // ── Code 128 ──

    /** Code 128 只收可打印 ASCII（空格到 `~`），这里不做功能字符和扩展字符。 */
    fun isCode128Char(c: Char): Boolean = c.code in 0x20..0x7E

    /** 合规返回 null，否则返回问题。只有空格时也当没填：条码下面不印字，摘要里空格看不出来，用户无从核对。 */
    fun checkCode128(text: String): CodeResult.Invalid? = when {
        text.isBlank() -> CodeResult.Invalid(CodeIssue.EMPTY)
        !text.all(::isCode128Char) -> CodeResult.Invalid(CodeIssue.CODE128_BAD_CHAR)
        text.length > CODE128_MAX_CHARS -> CodeResult.Invalid(CodeIssue.TOO_LONG, CODE128_MAX_CHARS)
        else -> null
    }

    // ── Wi-Fi ──

    /**
     * 拼 Wi-Fi 二维码的内容：`WIFI:T:<WPA|WEP|nopass>;S:<名称>;P:<密码>;H:true;;`。
     * 隐藏网络才写 `H:true;`，无密码时不写 `P`。名称和密码里的 `\ ; , " :` 前面加反斜杠；不加引号，
     * 和安卓系统设置里分享 Wi-Fi 时生成的一致。
     */
    fun wifiPayload(ssid: String, password: String, security: WifiSecurity, hidden: Boolean): String = buildString {
        append("WIFI:T:")
        append(
            when (security) {
                WifiSecurity.WPA -> "WPA"
                WifiSecurity.WEP -> "WEP"
                WifiSecurity.OPEN -> "nopass"
            },
        )
        append(";S:").append(escapeWifi(ssid)).append(';')
        if (security != WifiSecurity.OPEN) append("P:").append(escapeWifi(password)).append(';')
        if (hidden) append("H:true;")
        append(';')
    }

    fun escapeWifi(value: String): String = buildString {
        for (c in value) {
            if (c == '\\' || c == ';' || c == ',' || c == '"' || c == ':') append('\\')
            append(c)
        }
    }

    /** 校验 Wi-Fi 输入；合规返回 null。内容总长由编码时再查。 */
    fun checkWifi(ssid: String, password: String, security: WifiSecurity): CodeResult.Invalid? = when {
        ssid.isEmpty() -> CodeResult.Invalid(CodeIssue.WIFI_NO_SSID)
        utf8Size(ssid) > SSID_MAX_BYTES -> CodeResult.Invalid(CodeIssue.WIFI_SSID_TOO_LONG, SSID_MAX_BYTES)
        security != WifiSecurity.OPEN && password.isEmpty() -> CodeResult.Invalid(CodeIssue.WIFI_NO_PASSWORD)
        else -> null
    }

    /** WPA 密码长度不在 8–63 个字符时照样生成，只提醒用户核对。 */
    fun wpaLengthSuspicious(inputs: BarcodeInputs): Boolean =
        inputs.kind == CodeKind.WIFI && inputs.security == WifiSecurity.WPA &&
            inputs.password.isNotEmpty() && inputs.password.length !in WPA_PASSWORD_LENGTH

    /** 只计 UTF-8 字节数，不为粘贴进来的长文本另建整份字节数组。孤立代理沿用平台的替换规则。 */
    fun utf8Size(s: String): Int = utf8ByteCount(s)

    private val whitespace = Regex("\\s+")

    // ── 显示 ──

    /** 过长的文字中间省略，换行换成空格，让摘要只占一行。切口不落在代理对中间，免得表情符号被切成半个。 */
    fun ellipsizeMiddle(text: String, max: Int = SUMMARY_MAX_CHARS): String {
        val flat = text.replace(whitespace, " ").trim()
        if (flat.length <= max) return flat
        var head = (max - 1) / 2 + (max - 1) % 2
        var tail = (max - 1) / 2
        if (head > 0 && flat[head - 1].isHighSurrogate()) head--
        if (tail > 0 && flat[flat.length - tail].isLowSurrogate()) tail--
        return flat.take(head) + "…" + flat.takeLast(tail)
    }

    const val SUMMARY_MAX_CHARS = 40

    /**
     * 读数区里那行内容摘要；结果无效时为 null（页面改写原因）。[inputs] 传实际编码的那份（示例内容已经填进去）。
     * Wi-Fi 只给名称（页面再加「Wi-Fi：」前缀），不显示密码；EAN-13 写补全后的 13 位并分组；
     * Code 128 照原样写（最多 32 个可打印字符，放得下一行，空格也要看得出）；其余写原文，过长中间省略。
     */
    fun summary(inputs: BarcodeInputs, result: CodeResult): String? = when (result) {
        is CodeResult.Invalid -> null
        is CodeResult.Linear -> if (inputs.kind == CodeKind.EAN13) groupEan(result.text) else result.text
        is CodeResult.Qr -> ellipsizeMiddle(if (inputs.kind == CodeKind.WIFI) inputs.ssid else inputs.text)
    }

    /** 物理尺寸：系统报的密度在合理范围里才换算，否则 null（只写像素）。 */
    fun mmPerPx(dpi: Float): Float? = if (dpi in 100f..1000f) 25.4f / dpi else null

    /** 毫米数：小于 1 mm 留两位小数，否则一位。 */
    fun formatMm(mm: Float): String =
        if (mm < 1f) fixed(mm, 2) else fixed(mm, 1)
}

/**
 * 输入框下面那一行提示。页面按种类取文案；[alert] 时用警示色。平常不写提示；内容不合规的原因写在主读数区。
 */
sealed interface InputHint {
    val alert: Boolean

    /** 二维码内容用了多少字节。 */
    data class Bytes(val used: Int, val max: Int, override val alert: Boolean) : InputHint

    /** Code 128：用了几个字符。 */
    data class Chars(val used: Int, val max: Int, override val alert: Boolean) : InputHint

    /** WPA 密码长度不常见。 */
    data object WpaLength : InputHint {
        override val alert: Boolean get() = true
    }

    /** 全屏时一个模块只有 [px] 像素，可能扫不出。 */
    data class ThinLines(val px: Int) : InputHint {
        override val alert: Boolean get() = true
    }

    companion object {
        /**
         * 取哪条提示：WPA 密码长度可疑 > 全屏线太细 > 用量快到上限（超出时标成警示色）。都没有时返回 null，页面不留这一行。
         * [inputs] 传用户实际填的（不带示例内容）。[fullscreenModulePx] 是全屏时每个模块的像素数，不知道时传 null。
         */
        fun of(inputs: BarcodeInputs, result: CodeResult, fullscreenModulePx: Int?): InputHint? {
            if (result !is CodeResult.Invalid && BarcodeMath.wpaLengthSuspicious(inputs)) return WpaLength
            if (result !is CodeResult.Invalid && fullscreenModulePx != null &&
                fullscreenModulePx < BarcodeLayout.thinThreshold(inputs.kind)
            ) {
                return ThinLines(fullscreenModulePx)
            }
            return when (inputs.kind) {
                CodeKind.WIFI -> bytes(if (inputs.ssid.isEmpty()) 0 else BarcodeMath.utf8Size(BarcodeEncoder.wifiContent(inputs)))
                CodeKind.TEXT -> bytes(BarcodeMath.utf8Size(inputs.text))
                CodeKind.EAN13 -> null
                CodeKind.CODE128 -> {
                    val used = inputs.code128.length
                    val max = BarcodeMath.CODE128_MAX_CHARS
                    if (nearLimit(used, max)) Chars(used, max, alert = used > max) else null
                }
            }
        }

        private fun bytes(used: Int): Bytes? {
            val max = BarcodeMath.QR_MAX_BYTES
            return if (nearLimit(used, max)) Bytes(used, max, alert = used > max) else null
        }

        /** 用到八成才算快到上限。 */
        private fun nearLimit(used: Int, max: Int): Boolean = used * 5 >= max * 4
    }
}

/**
 * 版面：按整数像素算模块宽度，让模块边缘落在像素上、不发虚。
 */
object BarcodeLayout {
    /** 静区（模块数）：二维码四周 4 个，EAN-13 两侧各 11 个，Code 128 两侧各 10 个。 */
    const val QR_QUIET = 4
    const val EAN_QUIET = 11
    const val CODE128_QUIET = 10

    /** 一维码全屏时线宽的上限：EAN-13 标称 0.33 mm，最多放大到 200%。 */
    private const val LINEAR_MAX_MM = 0.66f

    /** 全屏一维码条的长度上限（毫米）和占短边的比例。 */
    private const val BAR_MAX_MM = 30f
    private const val BAR_SHORT_EDGE_FRACTION = 0.7f

    fun quietFor(kind: CodeKind): Int = when (kind) {
        CodeKind.TEXT, CodeKind.WIFI -> QR_QUIET
        CodeKind.EAN13 -> EAN_QUIET
        CodeKind.CODE128 -> CODE128_QUIET
    }

    /** 少于这么多像素就提醒线太细：一维码 2，二维码 3。 */
    fun thinThreshold(kind: CodeKind): Int = if (kind.isQr) 3 else 2

    /** 在 [availablePx] 里放 [modules] 个模块加两侧各 [quiet] 个静区，每个模块几整像素；放不下一像素时为 0。 */
    fun modulePx(availablePx: Float, modules: Int, quiet: Int, maxPx: Int = Int.MAX_VALUE): Int {
        val total = modules + 2 * quiet
        if (total <= 0 || availablePx <= 0f) return 0
        return floor(availablePx / total).toInt().coerceAtMost(maxPx)
    }

    /** 预览框里放不下每模块一整像素（只能按小数宽度画、会发虚）。 */
    fun previewTooDense(kind: CodeKind, grid: ModuleGrid, widthPx: Float, heightPx: Float): Boolean {
        if (widthPx <= 0f || heightPx <= 0f) return false
        val along = if (kind.isQr) min(widthPx, heightPx) else widthPx
        return modulePx(along, grid.width, quietFor(kind)) < 1
    }

    /** 一维码全屏时每个模块的像素上限；密度不可信时不设上限。 */
    fun linearMaxPx(dpi: Float): Int {
        val mmPerPx = BarcodeMath.mmPerPx(dpi) ?: return Int.MAX_VALUE
        return max(2, floor(LINEAR_MAX_MM / mmPerPx).toInt())
    }

    /** 一维码全屏时条的长度（像素）：短边的 70% 和 30 mm 取小的；密度不可信时只按短边。 */
    fun barLengthPx(shortEdgePx: Float, shortEdgeDpi: Float): Float {
        val byEdge = shortEdgePx * BAR_SHORT_EDGE_FRACTION
        val mmPerPx = BarcodeMath.mmPerPx(shortEdgeDpi) ?: return byEdge
        return min(byEdge, BAR_MAX_MM / mmPerPx)
    }

    /**
     * 全屏时每个模块几像素：二维码按短边放；一维码沿长边排、受 [linearMaxPx] 限制。
     * [marginPx] 是四周留白（安全区之外再留的一圈）。
     */
    fun fullscreenModulePx(kind: CodeKind, grid: ModuleGrid, screen: ScreenSpec): Int {
        val quiet = quietFor(kind)
        return if (kind.isQr) {
            modulePx(min(screen.widthPx, screen.heightPx) - 2f * screen.marginPx, grid.width, quiet)
        } else {
            modulePx(screen.longEdgePx - 2f * screen.marginPx, grid.width, quiet, linearMaxPx(screen.longEdgeDpi))
        }
    }

    /**
     * Canvas 里怎么摆：模块宽 [cell]（整数像素，放不下一像素时是小数），码区左上角 ([originX], [originY])。
     * [vertical] 为 true 时一维码的模块从上往下排（每个模块是一条横向的带），条的长度沿 x。
     * 二维码两个方向都是 [cell]；一维码条的长度是 [barLength]。
     */
    data class Placement(
        val cell: Float,
        val originX: Float,
        val originY: Float,
        val vertical: Boolean,
        val barLength: Float,
    )

    fun place(
        grid: ModuleGrid,
        quiet: Int,
        widthPx: Float,
        heightPx: Float,
        alongLongEdge: Boolean,
        maxModulePx: Int = Int.MAX_VALUE,
        barLengthPx: Float? = null,
    ): Placement {
        val linear = grid.height == 1
        val vertical = linear && alongLongEdge && heightPx > widthPx
        val along = when {
            !linear -> min(widthPx, heightPx)
            vertical -> heightPx
            else -> widthPx
        }
        val total = grid.width + 2 * quiet
        val whole = modulePx(along, grid.width, quiet, maxModulePx)
        val cell = if (whole >= 1) whole.toFloat() else along / total
        val codeAlong = cell * grid.width
        return if (!linear) {
            val side = cell * grid.width
            Placement(cell, floor((widthPx - side) / 2f), floor((heightPx - grid.height * cell) / 2f), false, cell)
        } else if (vertical) {
            val bar = min(barLengthPx ?: widthPx, widthPx)
            Placement(cell, floor((widthPx - bar) / 2f), floor((heightPx - codeAlong) / 2f), true, bar)
        } else {
            val bar = min(barLengthPx ?: heightPx, heightPx)
            Placement(cell, floor((widthPx - codeAlong) / 2f), floor((heightPx - bar) / 2f), false, bar)
        }
    }
}

/**
 * 一个码此刻摆在哪：中心、沿模块方向多长、另一个方向多长、转了多少度（一维码全屏时竖着，是 90）。
 * 从面板走到全屏，途中就在两个之间取。
 */
data class CodeSpot(val centerX: Float, val centerY: Float, val along: Float, val across: Float, val turn: Float) {
    /** 走到 [to]：正中走了 [moved]，大小和方向走了 [grown]。框的位置和形状各走各的，码要跟着框。 */
    fun towards(to: CodeSpot, moved: Float, grown: Float): CodeSpot {
        fun mix(a: Float, b: Float, share: Float) = a + (b - a) * share
        return CodeSpot(
            mix(centerX, to.centerX, moved),
            mix(centerY, to.centerY, moved),
            mix(along, to.along, grown),
            mix(across, to.across, grown),
            mix(turn, to.turn, grown),
        )
    }

    /** 转到一半时斜着，比框还宽：缩到 [width] × [height] 放得下。 */
    fun within(width: Float, height: Float): CodeSpot {
        val angle = turn / 180f * PI.toFloat()
        val c = abs(cos(angle))
        val s = abs(sin(angle))
        val scale = minOf(1f, width / (along * c + across * s), height / (along * s + across * c))
        return copy(along = along * scale, across = across * scale)
    }

    companion object {
        /** [placement] 摆在左上角 ([left], [top]) 的区域里时的位置。 */
        fun of(grid: ModuleGrid, placement: BarcodeLayout.Placement, left: Float, top: Float): CodeSpot {
            val along = placement.cell * grid.width
            val across = if (grid.height == 1) placement.barLength else placement.cell * grid.height
            val wide = if (placement.vertical) across else along
            val high = if (placement.vertical) along else across
            return CodeSpot(left + placement.originX + wide / 2, top + placement.originY + high / 2, along, across, if (placement.vertical) 90f else 0f)
        }
    }
}

/** 屏幕尺寸和密度（全屏版面用）。 */
data class ScreenSpec(
    val widthPx: Int,
    val heightPx: Int,
    val xdpi: Float,
    val ydpi: Float,
    val marginPx: Int,
) {
    val longEdgePx: Int get() = max(widthPx, heightPx)
    val shortEdgePx: Int get() = min(widthPx, heightPx)

    /** 长边方向的密度：竖屏时长边是 y。 */
    val longEdgeDpi: Float get() = if (heightPx >= widthPx) ydpi else xdpi
    val shortEdgeDpi: Float get() = if (heightPx >= widthPx) xdpi else ydpi
}
