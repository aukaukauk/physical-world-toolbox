package dev.toolbox.core.nfc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 没找到公开的「真标签 UID + 原厂签名」样本，所以三把真公钥能不能对上真签名（以及 UID 的字节序）只有真机能验。
 * 这里锁住：公钥没抄错（都在曲线上）、签名的拆法和消息的取法、长度不对时的结果。
 */
class NxpOriginalityTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test
    fun `all known public keys are on secp128r1`() {
        for (key in OriginalityKey.entries) {
            assertTrue(key.name, SECP128R1.contains(EcPoint(key.x, key.y)))
        }
    }

    @Test
    fun `a valid signature from a key that is not NXP is a mismatch`() {
        val uid = hex("04518DFAA96180")
        val signature = hex("08A80A972D22007A04CDBD9F09A2BE1A" + "BFEED0CA95D0966BDEA63B70CAFA70E4")
        assertEquals(SignatureCheck.Mismatch, verifyOriginality(uid, signature))
    }

    @Test
    fun `wrong signature length means no signature`() {
        val uid = hex("04518DFAA96180")
        assertEquals(SignatureCheck.NoSignature, verifyOriginality(uid, ByteArray(31)))
        assertEquals(SignatureCheck.NoSignature, verifyOriginality(uid, ByteArray(33)))
        assertEquals(SignatureCheck.NoSignature, verifyOriginality(uid, ByteArray(0)))
    }

    @Test
    fun `all zero signature is a mismatch`() {
        assertEquals(SignatureCheck.Mismatch, verifyOriginality(hex("04518DFAA96180"), ByteArray(32)))
    }
}
