package dev.toolbox.core.nfc.passport

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * BAC 和它的安全报文用到的密码学（ICAO 9303 第 11 部分）：SHA-1 派生 3DES 密钥、CBC 加解密、零 IV、
 * ISO 9797-1 填充法 2 和 MAC 算法 3（「零售 MAC」）。只用 JCA 里安卓和 JDK 都有的 `DESede`，单元测试能直接跑。
 */
object BacCrypto {
    /** 钥匙种子：钥匙串 ASCII 的 SHA-1 取前 16 字节。 */
    fun keySeed(keyInput: String): ByteArray = sha1(keyInput.toByteArray(Charsets.US_ASCII)).copyOf(16)

    /** 由种子派生一把 16 字节的 3DES 密钥：SHA-1(种子 ‖ 00 00 00 c) 取前 16 字节，再调成奇校验。c = 1 加密，2 MAC。 */
    fun derive(seed: ByteArray, counter: Int): ByteArray {
        val input = seed + byteArrayOf(0, 0, 0, counter.toByte())
        return sha1(input).copyOf(16).also(::adjustParity)
    }

    /** 每个字节的最低位调成奇校验：高 7 位里 1 的个数为偶时置 1，否则置 0。 */
    fun adjustParity(key: ByteArray) {
        for (i in key.indices) {
            val high = key[i].toInt() and 0xFE
            val ones = Integer.bitCount(high)
            key[i] = (if (ones % 2 == 0) high or 1 else high).toByte()
        }
    }

    /** 3DES-CBC 加密，IV 全 0；[data] 必须已是 8 的倍数。 */
    fun encrypt(key: ByteArray, data: ByteArray): ByteArray = cbc(Cipher.ENCRYPT_MODE, key, data)

    /** 3DES-CBC 解密，IV 全 0。 */
    fun decrypt(key: ByteArray, data: ByteArray): ByteArray = cbc(Cipher.DECRYPT_MODE, key, data)

    /** 填充：数据后加 `80`，再补 `00` 到 8 的倍数。 */
    fun pad(data: ByteArray): ByteArray {
        val out = ByteArray((data.size / 8 + 1) * 8)
        data.copyInto(out)
        out[data.size] = 0x80.toByte()
        return out
    }

    /** 去掉 [pad] 加的填充；找不到合法的 `80` 时返回 null。 */
    fun unpad(data: ByteArray): ByteArray? {
        var i = data.size - 1
        while (i >= 0 && data[i].toInt() == 0) i--
        if (i < 0 || data[i] != 0x80.toByte() || data.size - i > 8) return null
        return data.copyOf(i)
    }

    /**
     * ISO 9797-1 MAC 算法 3，密钥 [key] = Ka ‖ Kb。输入先按 [pad] 填充；前面各块用单 DES（DESede 三把都是 Ka）做 CBC，
     * 最后一块和链值异或后用 Ka ‖ Kb ‖ Ka 做一次 3DES，结果 8 字节。
     */
    fun mac(key: ByteArray, data: ByteArray): ByteArray {
        val padded = pad(data)
        val ka = key.copyOfRange(0, 8)
        val chain = if (padded.size > 8) {
            val single = ka + ka
            cbc(Cipher.ENCRYPT_MODE, single, padded.copyOf(padded.size - 8)).copyOfRange(padded.size - 16, padded.size - 8)
        } else {
            ByteArray(8)
        }
        val last = ByteArray(8) { (padded[padded.size - 8 + it].toInt() xor chain[it].toInt()).toByte() }
        val cipher = Cipher.getInstance("DESede/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key24(key), "DESede"))
        return cipher.doFinal(last)
    }

    fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

    private fun cbc(mode: Int, key: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("DESede/CBC/NoPadding")
        cipher.init(mode, SecretKeySpec(key24(key), "DESede"), IvParameterSpec(ByteArray(8)))
        return cipher.doFinal(data)
    }

    /** 16 字节的两钥 3DES 展开成 JCA 要的 24 字节 K1 ‖ K2 ‖ K1。 */
    private fun key24(key: ByteArray): ByteArray = key.copyOf(16) + key.copyOfRange(0, 8)
}
