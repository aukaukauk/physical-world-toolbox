package dev.toolbox.core

/** 只计从 [from] 到 [until] 之前的 UTF-8 字节数。遇到孤立代理时使用当前平台编码器的替换规则。 */
internal fun utf8ByteCount(text: String, from: Int = 0, until: Int = text.length): Int {
    var total = 0
    var i = from
    while (i < until) {
        val c = text[i++]
        total += when {
            c.code < 0x80 -> 1
            c.code < 0x800 -> 2
            !c.isSurrogate() -> 3
            c.isHighSurrogate() && i < until && text[i].isLowSurrogate() -> {
                i++
                4
            }
            else -> return text.substring(from, until).toByteArray(Charsets.UTF_8).size
        }
    }
    return total
}

/**
 * 首尾增删时沿用已核对部分的字节数。接缝处可能重组代理对时，整段重算。
 * [previousBytes] 须对应 [previous] 的实际编码长度。
 */
internal fun editedUtf8Size(previous: String, previousBytes: Int, text: String): Int {
    val added = text.length > previous.length
    val short = if (added) previous else text
    val long = if (added) text else previous
    if (short.length < 128 || short.length == long.length) return utf8ByteCount(text)
    val changed = when {
        !short.last().isHighSurrogate() && long.startsWith(short) -> utf8ByteCount(long, short.length)
        !short.first().isLowSurrogate() && long.endsWith(short) -> utf8ByteCount(long, 0, long.length - short.length)
        else -> return utf8ByteCount(text)
    }
    return if (added) previousBytes + changed else previousBytes - changed
}
