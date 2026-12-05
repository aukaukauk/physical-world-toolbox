package dev.toolbox.core.nfc.passport

import dev.toolbox.core.nfc.apdu.first
import dev.toolbox.core.nfc.apdu.parseTlvs
import dev.toolbox.core.nfc.transit.ApduTransport
import java.io.IOException

/**
 * 测试里的「假护照」：按 ICAO 9303 实现芯片一侧（选应用、取随机数、外部认证、安全报文下的选文件和读文件）。
 *
 * @param keyInput 芯片认的钥匙串（真护照里由机读码算出）。
 * @param files 文件号 → 内容。
 * @param maxLe 一次最多读多少字节；超过时在安全报文里回 6700。
 * @param cardAccess 是否有 EF.CardAccess（声明支持 PACE）。
 * @param onRead 每次读文件前调用，抛 IOException 模拟中途移开。
 */
internal class FakePassport(
    keyInput: String,
    private val files: Map<Int, ByteArray>,
    private val maxLe: Int = 256,
    private val cardAccess: Boolean = false,
    private val appletSw: Int = 0x9000,
    private val onRead: (fid: Int, offset: Int) -> Unit = { _, _ -> },
) : ApduTransport {
    private val kEnc: ByteArray
    private val kMac: ByteArray

    init {
        val seed = BacCrypto.keySeed(keyInput)
        kEnc = BacCrypto.derive(seed, 1)
        kMac = BacCrypto.derive(seed, 2)
    }

    private val rndIc = "4608F91988702212".hexToByteArray()
    private val kIc = "0B4F80323EB3191CB04970CB4052790B".hexToByteArray()
    private var ksEnc: ByteArray? = null
    private var ksMac: ByteArray? = null
    private var ssc = 0L
    private var current: Int? = null

    /** 收到过的安全报文读命令（文件号, 偏移, 长度）。 */
    val reads = mutableListOf<Triple<Int, Int, Int>>()

    override fun transceive(command: ByteArray): ByteArray {
        val cla = command[0].toInt() and 0xFF
        val ins = command[1].toInt() and 0xFF
        if (cla == 0x0C) return secure(command)
        return when (ins) {
            0xA4 -> if (command[2].toInt() == 0x04) sw(appletSw) else sw(if (cardAccess) 0x9000 else 0x6A82)
            0x84 -> rndIc + sw(0x9000)
            0x82 -> externalAuthenticate(command.copyOfRange(5, 45))
            else -> sw(0x6D00)
        }
    }

    private fun externalAuthenticate(data: ByteArray): ByteArray {
        val e = data.copyOfRange(0, 32)
        if (!BacCrypto.mac(kMac, e).contentEquals(data.copyOfRange(32, 40))) return sw(0x6300)
        val s = BacCrypto.decrypt(kEnc, e)
        val rndIfd = s.copyOfRange(0, 8)
        if (!s.copyOfRange(8, 16).contentEquals(rndIc)) return sw(0x6300)
        val kIfd = s.copyOfRange(16, 32)
        val r = BacCrypto.encrypt(kEnc, rndIc + rndIfd + kIc)
        val seed = ByteArray(16) { (kIfd[it].toInt() xor kIc[it].toInt()).toByte() }
        ksEnc = BacCrypto.derive(seed, 1)
        ksMac = BacCrypto.derive(seed, 2)
        ssc = (rndIc.copyOfRange(4, 8) + rndIfd.copyOfRange(4, 8)).fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        return r + BacCrypto.mac(kMac, r) + sw(0x9000)
    }

    private fun secure(command: ByteArray): ByteArray {
        val enc = ksEnc ?: return sw(0x6982)
        val mac = ksMac!!
        val header = command.copyOfRange(0, 4)
        val lc = command[4].toInt() and 0xFF
        val objects = parseTlvs(command, 5, 5 + lc)
        val do87 = objects.first(0x87)
        val do97 = objects.first(0x97)
        val cc = objects.first(0x8E)!!.value
        ssc++
        val expected = BacCrypto.mac(mac, sscBytes() + BacCrypto.pad(header) + (do87?.raw ?: ByteArray(0)) + (do97?.raw ?: ByteArray(0)))
        if (!expected.contentEquals(cc)) return sw(0x6988)
        val data = do87?.value?.let { BacCrypto.unpad(BacCrypto.decrypt(enc, it.copyOfRange(1, it.size)))!! }
        return when (header[1].toInt() and 0xFF) {
            0xA4 -> {
                val fid = ((data!![0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
                if (fid in files) {
                    current = fid
                    wrap(enc, mac, null, 0x9000)
                } else {
                    wrap(enc, mac, null, 0x6A82)
                }
            }
            0xB0 -> {
                val fid = current ?: return wrap(enc, mac, null, 0x6986)
                val offset = ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
                val le = (do97!!.value[0].toInt() and 0xFF).let { if (it == 0) 256 else it }
                if (le > maxLe) return wrap(enc, mac, null, 0x6700)
                reads += Triple(fid, offset, le)
                onRead(fid, offset)
                val file = files.getValue(fid)
                wrap(enc, mac, file.copyOfRange(offset, minOf(file.size, offset + le)), 0x9000)
            }
            else -> wrap(enc, mac, null, 0x6D00)
        }
    }

    private fun wrap(enc: ByteArray, mac: ByteArray, data: ByteArray?, status: Int): ByteArray {
        val do87 = data?.let {
            val body = byteArrayOf(0x01) + BacCrypto.encrypt(enc, BacCrypto.pad(it))
            byteArrayOf(0x87.toByte()) + Der.length(body.size) + body
        } ?: ByteArray(0)
        val do99 = byteArrayOf(0x99.toByte(), 0x02, (status shr 8).toByte(), status.toByte())
        ssc++
        val m = BacCrypto.mac(mac, sscBytes() + do87 + do99)
        return do87 + do99 + byteArrayOf(0x8E.toByte(), 0x08) + m + sw(0x9000)
    }

    private fun sscBytes() = ByteArray(8) { (ssc shr (56 - 8 * it)).toByte() }

    private fun sw(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())

    companion object {
        /** 让 [onRead] 在读到某个文件的某个偏移之后时模拟移开。 */
        fun dropAt(fid: Int, fromOffset: Int): (Int, Int) -> Unit = { f, offset ->
            if (f == fid && offset >= fromOffset) throw IOException("tag lost")
        }
    }
}
