package dev.toolbox.core.nfc.apdu

/** TLV 编码不合法：长度越界、长度形式不认识、标签没写完。 */
class TlvFormatException(message: String) : Exception(message)

/**
 * 一个 BER-TLV。[raw] 是含标签和长度的整段原样字节（验签要原样的字节），值从 [valueOffset] 起到末尾。
 * 多字节标签按出现的顺序拼成整数（`9F38` → 0x9F38）。
 */
class Tlv(val tag: Int, val raw: ByteArray, val valueOffset: Int) {
    val value: ByteArray get() = raw.copyOfRange(valueOffset, raw.size)
    val length: Int get() = raw.size - valueOffset

    /** 构造型：值本身又是一串 TLV。 */
    val constructed: Boolean get() = (raw[0].toInt() and 0x20) != 0

    /** 构造型 TLV 里面的一层；不是构造型时为空。 */
    fun children(): List<Tlv> = if (constructed) parseTlvs(raw, valueOffset, raw.size) else emptyList()

    override fun toString(): String = "Tlv(${tag.toString(16).uppercase()}, $length bytes)"
}

/**
 * 解析 [bytes] 的 [from] 到 [to] 之间连续的一层 TLV。TLV 之间的 `00`、`FF` 填充跳过。
 * 标签首字节低 5 位全 1 时是多字节标签，后续字节最高位为 1 表示还有；长度只认 `<0x80`、`81 xx`、`82 xx xx`。
 */
fun parseTlvs(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): List<Tlv> {
    if (from < 0 || to > bytes.size || from > to) throw TlvFormatException("range out of bounds")
    val out = mutableListOf<Tlv>()
    var i = from
    while (i < to) {
        val first = bytes[i].toInt() and 0xFF
        if (first == 0x00 || first == 0xFF) {
            i++
            continue
        }
        val start = i
        var tag = first
        i++
        if ((first and 0x1F) == 0x1F) {
            var more = true
            var extra = 0
            while (more) {
                if (i >= to) throw TlvFormatException("tag runs past the end")
                if (++extra > 3) throw TlvFormatException("tag too long")
                val b = bytes[i].toInt() and 0xFF
                tag = (tag shl 8) or b
                more = (b and 0x80) != 0
                i++
            }
        }
        if (i >= to) throw TlvFormatException("missing length")
        val lead = bytes[i].toInt() and 0xFF
        i++
        val length = when {
            lead < 0x80 -> lead
            lead == 0x81 -> {
                if (i + 1 > to) throw TlvFormatException("length runs past the end")
                (bytes[i].toInt() and 0xFF).also { i += 1 }
            }
            lead == 0x82 -> {
                if (i + 2 > to) throw TlvFormatException("length runs past the end")
                (((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)).also { i += 2 }
            }
            else -> throw TlvFormatException("unsupported length form")
        }
        if (length > to - i) throw TlvFormatException("value runs past the end")
        val end = i + length
        out += Tlv(tag, bytes.copyOfRange(start, end), i - start)
        i = end
    }
    return out
}

fun List<Tlv>.first(tag: Int): Tlv? = firstOrNull { it.tag == tag }

/**
 * 解析数据对象列表（DOL，EMV 的 PDOL、日志格式用）：一串「标签 + 1 字节长度」，没有值。
 * 标签规则同 [parseTlvs]；编码不合法时抛 [TlvFormatException]。返回 (标签, 长度)。
 */
fun parseDol(bytes: ByteArray): List<Pair<Int, Int>> {
    val out = mutableListOf<Pair<Int, Int>>()
    var i = 0
    while (i < bytes.size) {
        val first = bytes[i].toInt() and 0xFF
        var tag = first
        i++
        if ((first and 0x1F) == 0x1F) {
            var more = true
            var extra = 0
            while (more) {
                if (i >= bytes.size) throw TlvFormatException("tag runs past the end")
                if (++extra > 3) throw TlvFormatException("tag too long")
                val b = bytes[i].toInt() and 0xFF
                tag = (tag shl 8) or b
                more = (b and 0x80) != 0
                i++
            }
        }
        if (i >= bytes.size) throw TlvFormatException("missing length")
        out += tag to (bytes[i].toInt() and 0xFF)
        i++
    }
    return out
}

/** 深找第一个 [tag] 的值：遇到构造型标签往里找，最多 8 层。编码不合法时当没找到。 */
fun findDeep(bytes: ByteArray, tag: Int): ByteArray? = findAllDeep(bytes, tag).firstOrNull()?.value

/** 按出现顺序深找全部 [tag]（找到的那一个不再往里找）。编码不合法的那一层当作没有。 */
fun findAllDeep(bytes: ByteArray, tag: Int): List<Tlv> {
    val out = mutableListOf<Tlv>()
    fun walk(level: List<Tlv>, depth: Int) {
        for (tlv in level) {
            if (tlv.tag == tag) {
                out += tlv
            } else if (tlv.constructed && depth < MAX_DEPTH) {
                val inner = try {
                    tlv.children()
                } catch (_: TlvFormatException) {
                    emptyList()
                }
                walk(inner, depth + 1)
            }
        }
    }
    val top = try {
        parseTlvs(bytes)
    } catch (_: TlvFormatException) {
        return emptyList()
    }
    walk(top, 1)
    return out
}

private const val MAX_DEPTH = 8
