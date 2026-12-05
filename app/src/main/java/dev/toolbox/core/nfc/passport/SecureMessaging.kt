package dev.toolbox.core.nfc.passport

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.TlvFormatException
import dev.toolbox.core.nfc.apdu.first
import dev.toolbox.core.nfc.apdu.parseTlvs
import dev.toolbox.core.nfc.transit.ApduTransport
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/** 安全报文下一条命令的应答：解密后的数据和包在 `99` 里的状态字。 */
class SmReply(val data: ByteArray, val sw: Int)

/**
 * BAC 之后的安全报文（ICAO 9303 第 11 部分 9.8，3DES 版本）。每条命令和应答之前发送序号各加 1，
 * 命令的数据加密放在 `87` 里、要读的长度放在 `97` 里，整条带 `8E` 校验码；应答按同样的规则核对后解密。
 *
 * 直接用 [ApduTransport.transceive]，不走 61xx / 6Cxx 的自动续取：那样会在序号之外多发命令，和芯片对不上。
 */
class SecureChannel(private val transport: ApduTransport, private val ksEnc: ByteArray, private val ksMac: ByteArray, ssc: ByteArray) {
    private var ssc: Long = ssc.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }

    constructor(transport: ApduTransport, session: BacSession) : this(transport, session.ksEnc, session.ksMac, session.ssc)

    /** 选当前应用下的文件（2 字节文件号），返回状态字。 */
    fun select(fid: Int): Int =
        transmit(0xA4, 0x02, 0x0C, byteArrayOf((fid shr 8).toByte(), fid.toByte()), null).sw

    /** 从 [offset]（0..0x7FFF）读 [le] 个字节（1..256，256 写成 0）。 */
    fun readBinary(offset: Int, le: Int): SmReply = transmit(0xB0, offset shr 8, offset and 0xFF, null, le)

    /**
     * 发一条受保护的命令。芯片只回了两字节状态字（安全报文被拒）、应答格式不对、校验码不对时抛
     * [PassportException]（SM_ERROR，前一种带状态字）；通信断了抛 [ApduLostException]。
     */
    fun transmit(ins: Int, p1: Int, p2: Int, data: ByteArray?, le: Int?): SmReply {
        val header = byteArrayOf(0x0C, ins.toByte(), p1.toByte(), p2.toByte())
        val do87 = data?.let {
            val body = byteArrayOf(0x01) + BacCrypto.encrypt(ksEnc, BacCrypto.pad(it))
            byteArrayOf(0x87.toByte()) + derLength(body.size) + body
        } ?: ByteArray(0)
        val do97 = le?.let { byteArrayOf(0x97.toByte(), 0x01, it.toByte()) } ?: ByteArray(0)
        ssc++
        val cc = BacCrypto.mac(ksMac, sscBytes() + BacCrypto.pad(header) + do87 + do97)
        val body = do87 + do97 + byteArrayOf(0x8E.toByte(), 0x08) + cc
        val command = header + byteArrayOf(body.size.toByte()) + body + byteArrayOf(0x00)

        val response = exchange(command)
        val sw = ((response[response.size - 2].toInt() and 0xFF) shl 8) or (response[response.size - 1].toInt() and 0xFF)
        if (response.size == 2) throw PassportException(PassportFailure.SM_ERROR, sw)
        ssc++
        val objects = try {
            parseTlvs(response, 0, response.size - 2)
        } catch (_: TlvFormatException) {
            throw PassportException(PassportFailure.SM_ERROR)
        }
        val r87 = objects.first(0x87)
        val r99 = objects.first(0x99) ?: throw PassportException(PassportFailure.SM_ERROR)
        val r8e = objects.first(0x8E) ?: throw PassportException(PassportFailure.SM_ERROR)
        val expected = BacCrypto.mac(ksMac, sscBytes() + (r87?.raw ?: ByteArray(0)) + r99.raw)
        if (!expected.contentEquals(r8e.value)) throw PassportException(PassportFailure.SM_ERROR)
        val status = r99.value
        if (status.size != 2) throw PassportException(PassportFailure.SM_ERROR)
        val innerSw = ((status[0].toInt() and 0xFF) shl 8) or (status[1].toInt() and 0xFF)
        val plain = r87?.value?.let { value ->
            if (value.size < 9 || value[0].toInt() != 0x01 || (value.size - 1) % 8 != 0) throw PassportException(PassportFailure.SM_ERROR)
            BacCrypto.unpad(BacCrypto.decrypt(ksEnc, value.copyOfRange(1, value.size))) ?: throw PassportException(PassportFailure.SM_ERROR)
        } ?: ByteArray(0)
        return SmReply(plain, innerSw)
    }

    private fun exchange(command: ByteArray): ByteArray {
        val bytes = try {
            transport.transceive(command)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw ApduLostException(failure)
        }
        if (bytes.size < 2) throw ApduLostException(IOException("short response"))
        return bytes
    }

    private fun sscBytes(): ByteArray = ByteArray(8) { (ssc shr (56 - 8 * it)).toByte() }

    private fun derLength(length: Int): ByteArray {
        val out = ByteArrayOutputStream()
        when {
            length < 0x80 -> out.write(length)
            length <= 0xFF -> {
                out.write(0x81)
                out.write(length)
            }
            else -> {
                out.write(0x82)
                out.write(length shr 8)
                out.write(length and 0xFF)
            }
        }
        return out.toByteArray()
    }
}
