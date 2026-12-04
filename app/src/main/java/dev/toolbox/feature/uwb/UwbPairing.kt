package dev.toolbox.feature.uwb

import java.security.MessageDigest
import java.util.Locale
import kotlin.random.Random

/**
 * 两台手机之间的人工配对（带外交换），纯函数，单元测试覆盖。
 *
 * 这一版不做自动发现：
 * - 发起方（controller）显示一串**配对码**：本机 UWB 地址 + 信道 + 前导码 + 4 位会话码，例如 `A1B2 0910 4821`；
 * - 响应方（controlee）显示本机地址，例如 `C3D4`；
 * - 两边互相输入对方显示的内容。会话号和会话密钥由会话码推导（[sessionId]、[sessionKeyInfo]），
 *   两边算出来的一样。这是固定的测试用法（静态 STS），不保密，只适合在自己的两台手机之间测试。
 *
 * 输入时忽略空格、`-`、`:`、`·`、`.`、`_` 和大小写。
 */
object UwbPairing {

    /** 会话码位数（十进制）。 */
    const val SESSION_CODE_DIGITS = 4
    const val SESSION_CODE_LIMIT = 10_000

    /** 短地址 2 字节、扩展地址 8 字节。Jetpack UWB 目前给的是短地址。 */
    val ADDRESS_LENGTHS = setOf(2, 8)

    /** UWB 信道号（IEEE 802.15.4z）。手机常用 5 和 9。 */
    val VALID_CHANNELS = setOf(5, 6, 8, 9, 10, 12, 13, 14)

    /** 前导码索引：BPRF 9–12，HPRF 25–32。 */
    fun isValidPreamble(index: Int): Boolean = index in 9..12 || index in 25..32

    /** 配对码里地址后面跟的十进制位数：信道 2 位、前导码 2 位、会话码 4 位。 */
    private const val PARAM_DIGITS = 2 + 2 + SESSION_CODE_DIGITS

    /** 静态 STS 的会话密钥信息前两个字节（厂商号）。两边一样即可，随便取的固定值。 */
    private val VENDOR_ID = byteArrayOf(0x08, 0x07)
    private const val STS_IV_BYTES = 6
    private const val DERIVE_PREFIX = "dev.toolbox.uwb/test-session/"

    private val SEPARATORS = setOf(' ', '-', ':', '·', '.', '_', '\u00A0')

    /** 输入的问题，界面按它给一句说明。 */
    enum class InputError { EMPTY, BAD_CHARACTERS, BAD_LENGTH, BAD_CHANNEL, BAD_PREAMBLE, SAME_AS_LOCAL }

    sealed interface Parsed<out T> {
        data class Ok<T>(val value: T) : Parsed<T>
        data class Invalid(val error: InputError) : Parsed<Nothing>
    }

    /** 发起方的配对码。地址存成大写十六进制，免得 `ByteArray` 的 equals 不按内容比。 */
    data class PairingCode(val addressHex: String, val channel: Int, val preamble: Int, val sessionCode: Int) {
        val address: ByteArray get() = hexToBytes(addressHex)
    }

    /** 去掉分隔符、转大写。 */
    fun normalize(text: String): String = buildString {
        text.forEach { c -> if (c !in SEPARATORS && !c.isWhitespace()) append(c.uppercaseChar()) }
    }

    /** 输入框里允许出现的字符（十六进制和分隔符），其余的不让输进去。 */
    fun isAllowedInputChar(c: Char): Boolean = c.isHexDigit() || c in SEPARATORS

    /** 输入框最多这么多字符（8 字节地址的配对码 24 位，再加分隔符）。 */
    const val MAX_INPUT_CHARS = 32

    /** 输入框的过滤：只留十六进制和分隔符、转大写、截到 [MAX_INPUT_CHARS]。 */
    fun filterInput(text: String): String =
        text.filter(::isAllowedInputChar).uppercase(Locale.ROOT).take(MAX_INPUT_CHARS)

    /** 大写十六进制，不分组：`A1B2`。 */
    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(Locale.ROOT, it.toInt() and 0xFF) }

    /** 显示用：每 4 个字符一组，空格分开（`A1B2`、`0011 2233 4455 6677`）。 */
    fun group(text: String): String = text.chunked(4).joinToString(" ")

    /** 解析对端地址（发起方输入响应方的地址）。 */
    fun parseAddress(text: String, local: ByteArray? = null): Parsed<ByteArray> {
        val s = normalize(text)
        return when {
            s.isEmpty() -> Parsed.Invalid(InputError.EMPTY)
            !s.all { it.isHexDigit() } -> Parsed.Invalid(InputError.BAD_CHARACTERS)
            s.length % 2 != 0 || s.length / 2 !in ADDRESS_LENGTHS -> Parsed.Invalid(InputError.BAD_LENGTH)
            local != null && hexToBytes(s).contentEquals(local) -> Parsed.Invalid(InputError.SAME_AS_LOCAL)
            else -> Parsed.Ok(hexToBytes(s))
        }
    }

    /** 发起方显示的配对码：地址 + 两位信道 + 两位前导码 + 四位会话码，每 4 个字符一组。 */
    fun formatPairingCode(code: PairingCode): String =
        group(code.addressHex + "%02d%02d%04d".format(Locale.ROOT, code.channel, code.preamble, code.sessionCode))

    /** 解析配对码（响应方输入发起方的配对码）。 */
    fun parsePairingCode(text: String, local: ByteArray? = null): Parsed<PairingCode> {
        val s = normalize(text)
        if (s.isEmpty()) return Parsed.Invalid(InputError.EMPTY)
        if (!s.all { it.isHexDigit() }) return Parsed.Invalid(InputError.BAD_CHARACTERS)
        val addressChars = s.length - PARAM_DIGITS
        if (addressChars <= 0 || addressChars % 2 != 0 || addressChars / 2 !in ADDRESS_LENGTHS) {
            return Parsed.Invalid(InputError.BAD_LENGTH)
        }
        val addressHex = s.substring(0, addressChars)
        val digits = s.substring(addressChars)
        if (!digits.all { it in '0'..'9' }) return Parsed.Invalid(InputError.BAD_CHARACTERS)
        val channel = digits.substring(0, 2).toInt()
        val preamble = digits.substring(2, 4).toInt()
        val sessionCode = digits.substring(4).toInt()
        return when {
            channel !in VALID_CHANNELS -> Parsed.Invalid(InputError.BAD_CHANNEL)
            !isValidPreamble(preamble) -> Parsed.Invalid(InputError.BAD_PREAMBLE)
            local != null && hexToBytes(addressHex).contentEquals(local) -> Parsed.Invalid(InputError.SAME_AS_LOCAL)
            else -> Parsed.Ok(PairingCode(addressHex, channel, preamble, sessionCode))
        }
    }

    /** 新的 4 位会话码（0000–9999）。 */
    fun randomSessionCode(random: Random = Random.Default): Int = random.nextInt(0, SESSION_CODE_LIMIT)

    /** 会话码的显示：补足 4 位。 */
    fun formatSessionCode(code: Int): String = "%04d".format(Locale.ROOT, code)

    /** 会话号：由会话码推导，两边一样；正数、不为 0。 */
    fun sessionId(sessionCode: Int): Int {
        val d = digest(sessionCode)
        val v = ((d[0].toInt() and 0xFF) shl 24) or ((d[1].toInt() and 0xFF) shl 16) or
            ((d[2].toInt() and 0xFF) shl 8) or (d[3].toInt() and 0xFF)
        val positive = v and 0x7FFF_FFFF
        return if (positive == 0) 1 else positive
    }

    /**
     * 静态 STS 的会话密钥信息，8 字节：前 2 字节厂商号、后 6 字节 STS IV（由会话码推导）。
     * 两边一样才能测距；任何知道会话码的人都能算出来，所以只是测试用法。
     */
    fun sessionKeyInfo(sessionCode: Int): ByteArray =
        VENDOR_ID + digest(sessionCode).copyOfRange(4, 4 + STS_IV_BYTES)

    private fun digest(sessionCode: Int): ByteArray =
        MessageDigest.getInstance("SHA-256").digest((DERIVE_PREFIX + formatSessionCode(sessionCode)).toByteArray(Charsets.US_ASCII))

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'A'..'F' || this in 'a'..'f'
}
