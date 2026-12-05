package dev.toolbox.feature.qrtransfer

/**
 * RFC 9285 Base45：每 2 字节变 3 个字符，末尾单字节变 2 个。字母表正好是二维码字母数字模式的 45 个字符，
 * 所以编出来的文字放进二维码时 ZXing 自动选字母数字模式，读出来的 `Result.text` 就是原样字符串，
 * 不经过字符集猜测。纯函数。
 */
object Base45 {
    private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ \$%*+-./:"

    /** 字符 → 值；表外字符为 -1。 */
    private val values = IntArray(128) { -1 }.also { table ->
        ALPHABET.forEachIndexed { i, c -> table[c.code] = i }
    }

    fun encode(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size / 2) * 3 + 2)
        var i = 0
        while (i + 1 < bytes.size) {
            val n = (bytes[i].toInt() and 0xFF) * 256 + (bytes[i + 1].toInt() and 0xFF)
            out.append(ALPHABET[n % 45]).append(ALPHABET[n / 45 % 45]).append(ALPHABET[n / 2025])
            i += 2
        }
        if (i < bytes.size) {
            val n = bytes[i].toInt() and 0xFF
            out.append(ALPHABET[n % 45]).append(ALPHABET[n / 45])
        }
        return out.toString()
    }

    /** 表外字符、长度除 3 余 1、三字符值超过 65535、两字符值超过 255 时返回 null。 */
    fun decode(text: String): ByteArray? {
        if (text.length % 3 == 1) return null
        val out = ByteArray(text.length / 3 * 2 + if (text.length % 3 == 2) 1 else 0)
        var o = 0
        var i = 0
        while (i < text.length) {
            val remaining = text.length - i
            val c0 = valueOf(text[i]) ?: return null
            val c1 = valueOf(text[i + 1]) ?: return null
            if (remaining >= 3) {
                val c2 = valueOf(text[i + 2]) ?: return null
                val n = c0 + c1 * 45 + c2 * 2025
                if (n > 0xFFFF) return null
                out[o++] = (n ushr 8).toByte()
                out[o++] = n.toByte()
                i += 3
            } else {
                val n = c0 + c1 * 45
                if (n > 0xFF) return null
                out[o++] = n.toByte()
                i += 2
            }
        }
        return out
    }

    private fun valueOf(c: Char): Int? = if (c.code < 128) values[c.code].takeIf { it >= 0 } else null
}
