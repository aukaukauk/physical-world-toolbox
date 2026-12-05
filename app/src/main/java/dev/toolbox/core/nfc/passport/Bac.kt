package dev.toolbox.core.nfc.passport

import dev.toolbox.core.nfc.apdu.send
import dev.toolbox.core.nfc.transit.ApduTransport

/** BAC 认证得到的会话：两把会话密钥和 8 字节的发送序号初值。 */
class BacSession(val ksEnc: ByteArray, val ksMac: ByteArray, val ssc: ByteArray)

/** 基本访问控制（ICAO 9303 第 11 部分 4.3）：用机读码三项算出的钥匙和芯片互相认证，协商出会话密钥。 */
object Bac {
    /**
     * 在已经选中电子证件应用的芯片上做 BAC。[random] 是 24 个随机字节：前 8 个当 RND.IFD，后 16 个当 K.IFD。
     * 芯片不给随机数、外部认证被拒、应答长度或校验码不对、应答里的随机数对不上，都抛 [PassportException]（BAC_REJECTED）；
     * 通信断了抛 [dev.toolbox.core.nfc.apdu.ApduLostException]。
     */
    fun authenticate(transport: ApduTransport, keyInput: String, random: ByteArray): BacSession {
        require(random.size == 24) { "BAC needs 24 random bytes" }
        val seed = BacCrypto.keySeed(keyInput)
        val kEnc = BacCrypto.derive(seed, 1)
        val kMac = BacCrypto.derive(seed, 2)

        val challenge = transport.send(GET_CHALLENGE)
        if (!challenge.ok || challenge.data.size != 8) throw PassportException(PassportFailure.BAC_REJECTED, challenge.sw)
        val rndIc = challenge.data
        val rndIfd = random.copyOfRange(0, 8)
        val kIfd = random.copyOfRange(8, 24)

        val e = BacCrypto.encrypt(kEnc, rndIfd + rndIc + kIfd)
        val m = BacCrypto.mac(kMac, e)
        val command = byteArrayOf(0x00, 0x82.toByte(), 0x00, 0x00, 0x28) + e + m + byteArrayOf(0x28)
        val reply = transport.send(command)
        if (!reply.ok || reply.data.size != 40) throw PassportException(PassportFailure.BAC_REJECTED, reply.sw)
        val eIc = reply.data.copyOfRange(0, 32)
        val mIc = reply.data.copyOfRange(32, 40)
        if (!BacCrypto.mac(kMac, eIc).contentEquals(mIc)) throw PassportException(PassportFailure.BAC_REJECTED)
        val r = BacCrypto.decrypt(kEnc, eIc)
        if (!r.copyOfRange(0, 8).contentEquals(rndIc) || !r.copyOfRange(8, 16).contentEquals(rndIfd)) {
            throw PassportException(PassportFailure.BAC_REJECTED)
        }
        val kIc = r.copyOfRange(16, 32)
        val sessionSeed = ByteArray(16) { (kIfd[it].toInt() xor kIc[it].toInt()).toByte() }
        val ssc = rndIc.copyOfRange(4, 8) + rndIfd.copyOfRange(4, 8)
        return BacSession(BacCrypto.derive(sessionSeed, 1), BacCrypto.derive(sessionSeed, 2), ssc)
    }

    private val GET_CHALLENGE = byteArrayOf(0x00, 0x84.toByte(), 0x00, 0x00, 0x08)
}
