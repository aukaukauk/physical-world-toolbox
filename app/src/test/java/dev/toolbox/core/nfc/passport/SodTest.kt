package dev.toolbox.core.nfc.passport

import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SodTest {
    private val dg1 = DgTest.dg1Bytes(MrzTest.SAMPLE)
    private val dg2 = "7582000A7F610102FFD8FFE00010".hexToByteArray()
    private val files = mapOf(1 to dg1, 2 to dg2)

    @Test fun `hashes match and an RSA signature over signed attributes verifies`() {
        val sod = parseSod(buildSod(rsa) { sign("SHA256withRSA", rsa, it) })!!
        assertEquals(SHA256, sod.hashAlgorithm)
        assertEquals(setOf(1, 2), sod.dataGroupHashes.keys)
        assertNotNull(sod.signedAttributes)
        assertArrayEquals(FAKE_CERT, sod.certificate)
        val check = checkSod(sod, files, rsa.public)
        assertEquals(mapOf(1 to HashMatch.MATCH, 2 to HashMatch.MATCH), check.hashes)
        assertTrue(check.contentDigestMatches)
        assertEquals(SignatureVerdict.VALID, check.signatureHolds)
        assertEquals("SHA256withRSA", check.algorithm)
    }

    @Test fun `a changed DG1 byte fails only that group`() {
        val sod = parseSod(buildSod(rsa) { sign("SHA256withRSA", rsa, it) })!!
        val changed = dg1.copyOf().also { it[10] = (it[10] + 1).toByte() }
        val check = checkSod(sod, mapOf(1 to changed, 2 to dg2), rsa.public)
        assertEquals(HashMatch.MISMATCH, check.hashes[1])
        assertEquals(HashMatch.MATCH, check.hashes[2])
        assertEquals(SignatureVerdict.VALID, check.signature)
    }

    @Test fun `a changed eContent no longer matches messageDigest`() {
        val sod = parseSod(buildSod(rsa, tamperContent = true) { sign("SHA256withRSA", rsa, it) })!!
        val check = checkSod(sod, files, rsa.public)
        assertFalse(check.contentDigestMatches)
        assertEquals(SignatureVerdict.VALID, check.signature)
        assertEquals(SignatureVerdict.INVALID, check.signatureHolds)
    }

    @Test fun `another key does not verify`() {
        val sod = parseSod(buildSod(rsa) { sign("SHA256withRSA", rsa, it) })!!
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertEquals(SignatureVerdict.INVALID, checkSod(sod, files, other.public).signature)
    }

    @Test fun `RSA-PSS with SHA-256 and salt 32 verifies`() {
        val params = Der.seq(
            Der.ctx(0, Der.seq(Der.oid(SHA256))),
            Der.ctx(1, Der.seq(Der.oid("1.2.840.113549.1.1.8"), Der.seq(Der.oid(SHA256)))),
            Der.ctx(2, Der.int(32)),
        )
        val bytes = buildSod(rsa, signatureAlgorithm = Der.seq(Der.oid("1.2.840.113549.1.1.10"), params)) { data ->
            Signature.getInstance("RSASSA-PSS").run {
                setParameter(PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1))
                initSign(rsa.private)
                update(data)
                sign()
            }
        }
        val check = checkSod(parseSod(bytes)!!, files, rsa.public)
        assertEquals(SignatureVerdict.VALID, check.signature)
        assertEquals("SHA256withRSA/PSS", check.algorithm)
    }

    @Test fun `an unknown signature algorithm is unsupported`() {
        val bytes = buildSod(rsa, signatureAlgorithm = Der.seq(Der.oid("1.2.3.4"))) { sign("SHA256withRSA", rsa, it) }
        val check = checkSod(parseSod(bytes)!!, files, rsa.public)
        assertEquals(SignatureVerdict.UNSUPPORTED, check.signature)
        assertNull(check.algorithm)
        assertEquals(HashMatch.MATCH, check.hashes[1])
    }

    @Test fun `no key means unsupported but hashes still compare`() {
        val check = checkSod(parseSod(buildSod(rsa) { sign("SHA256withRSA", rsa, it) })!!, files, null)
        assertEquals(SignatureVerdict.UNSUPPORTED, check.signature)
        assertEquals(HashMatch.MATCH, check.hashes[2])
    }

    @Test fun `without signed attributes the eContent itself is signed`() {
        val sod = parseSod(buildSod(rsa, signedAttributes = false) { sign("SHA256withRSA", rsa, it) })!!
        assertNull(sod.signedAttributes)
        val check = checkSod(sod, files, rsa.public)
        assertTrue(check.contentDigestMatches)
        assertEquals(SignatureVerdict.VALID, check.signatureHolds)
    }

    @Test fun `a group missing from the SOD is a mismatch`() {
        val check = checkSod(parseSod(buildSod(rsa) { sign("SHA256withRSA", rsa, it) })!!, mapOf(3 to dg2), rsa.public)
        assertEquals(HashMatch.MISMATCH, check.hashes[3])
    }

    @Test fun `garbage is not a SOD`() {
        assertNull(parseSod("770330010A".hexToByteArray()))
        assertNull(parseSod("0102".hexToByteArray()))
    }

    @Test fun `an empty data group number is not a SOD`() {
        val content = Der.seq(
            Der.int(0),
            Der.seq(Der.oid(SHA256)),
            Der.seq(Der.seq(Der.tlv(0x02), Der.octets(sha256(dg1)))),
        )
        assertNull(parseSod(buildSod(rsa, eContent = content) { sign("SHA256withRSA", rsa, it) }))
    }

    @Test fun `an empty PSS salt length is an unsupported algorithm`() {
        val params = Der.seq(Der.ctx(0, Der.seq(Der.oid(SHA256))), Der.ctx(2, Der.tlv(0x02)))
        val bytes = buildSod(rsa, signatureAlgorithm = Der.seq(Der.oid("1.2.840.113549.1.1.10"), params)) { sign("SHA256withRSA", rsa, it) }
        val check = checkSod(parseSod(bytes)!!, files, rsa.public)
        assertEquals(SignatureVerdict.UNSUPPORTED, check.signature)
        assertNull(check.algorithm)
        assertEquals(HashMatch.MATCH, check.hashes[1])
    }

    @Test fun `an empty ECDSA r leaves our own curve code undecided`() {
        val ec = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val cert = explicitCurveCertificate(ec.public as ECPublicKey)
        val bytes = buildSod(ec, signatureAlgorithm = Der.seq(Der.oid("1.2.840.10045.4.3.2")), certificate = cert) {
            Der.seq(Der.tlv(0x02), Der.int(1))
        }
        assertEquals(SignatureVerdict.UNSUPPORTED, checkSod(parseSod(bytes)!!, files, null).signature)
    }

    @Test fun `ECDSA with explicit curve parameters verifies on our own curve code`() {
        val ec = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val cert = explicitCurveCertificate(ec.public as ECPublicKey)
        val ecdsa = Der.seq(Der.oid("1.2.840.10045.4.3.2"))
        val good = buildSod(ec, signatureAlgorithm = ecdsa, certificate = cert) { sign("SHA256withECDSA", ec, it) }
        val sod = parseSod(good)!!
        // 平台的路（JDK 能验 P-256）和自己的路（不给公钥，只给显式参数的证书）结论一致
        assertEquals(SignatureVerdict.VALID, checkSod(sod, files, ec.public).signature)
        assertEquals(SignatureVerdict.VALID, checkSod(sod, files, null).signature)
        assertEquals("SHA256withECDSA", checkSod(sod, files, null).algorithm)

        val wrong = buildSod(ec, signatureAlgorithm = ecdsa, certificate = cert) { sign("SHA256withECDSA", ec, it + byteArrayOf(1)) }
        assertEquals(SignatureVerdict.INVALID, checkSod(parseSod(wrong)!!, files, null).signature)
    }

    @Test fun `ECDSA without a usable certificate stays unsupported`() {
        val ec = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val bytes = buildSod(ec, signatureAlgorithm = Der.seq(Der.oid("1.2.840.10045.4.3.2"))) { sign("SHA256withECDSA", ec, it) }
        assertEquals(SignatureVerdict.UNSUPPORTED, checkSod(parseSod(bytes)!!, files, null).signature)
    }

    @Test fun `OIDs decode to dotted form`() {
        assertEquals("1.2.840.113549.1.9.4", oidString(Der.oid("1.2.840.113549.1.9.4").copyOfRange(2, 11)))
        assertEquals("2.16.840.1.101.3.4.2.1", oidString(Der.oid(SHA256).let { it.copyOfRange(2, it.size) }))
    }

    // ── 拼 SOD ──

    private val rsa: KeyPair by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }

    private fun sign(algorithm: String, keys: KeyPair, data: ByteArray): ByteArray =
        Signature.getInstance(algorithm).run {
            initSign(keys.private)
            update(data)
            sign()
        }

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    /**
     * 拼一份 EF.SOD。[sign] 收到待签数据（有已签属性时是首字节换成 `31` 的已签属性）。
     * [tamperContent] 时签完以后把封装内容改一个字节（messageDigest 还是原来的）。
     */
    private fun buildSod(
        keys: KeyPair,
        signedAttributes: Boolean = true,
        tamperContent: Boolean = false,
        signatureAlgorithm: ByteArray = Der.seq(Der.oid("1.2.840.113549.1.1.11"), Der.tlv(0x05)),
        certificate: ByteArray = FAKE_CERT,
        eContent: ByteArray = lds(version = 0),
        sign: (ByteArray) -> ByteArray,
    ): ByteArray {
        check(keys.public != null)
        val attributes = Der.seq(Der.oid("1.2.840.113549.1.9.3"), Der.set(Der.oid(LDS_OID))) +
            Der.seq(Der.oid("1.2.840.113549.1.9.4"), Der.set(Der.octets(sha256(eContent))))
        val signature = if (signedAttributes) sign(Der.tlv(0x31, attributes)) else sign(eContent)
        val shipped = if (tamperContent) lds(version = 1) else eContent
        val signer = Der.seq(
            Der.int(1),
            Der.seq(Der.seq(Der.set(Der.seq(Der.oid("2.5.4.3"), Der.utf8("CSCA")))), Der.int(7)),
            Der.seq(Der.oid(SHA256)),
            if (signedAttributes) Der.ctx(0, attributes) else ByteArray(0),
            signatureAlgorithm,
            Der.octets(signature),
        )
        val signedData = Der.seq(
            Der.int(3),
            Der.set(Der.seq(Der.oid(SHA256))),
            Der.seq(Der.oid(LDS_OID), Der.ctx(0, Der.octets(shipped))),
            Der.ctx(0, certificate),
            Der.set(signer),
        )
        return Der.tlv(0x77, Der.seq(Der.oid("1.2.840.113549.1.7.2"), Der.ctx(0, signedData)))
    }

    private fun lds(version: Long) = Der.seq(
        Der.int(version),
        Der.seq(Der.oid(SHA256)),
        Der.seq(
            Der.seq(Der.int(1), Der.octets(sha256(dg1))),
            Der.seq(Der.int(2), Der.octets(sha256(dg2))),
        ),
    )

    /** 只有公钥信息是真的证书：公钥用显式曲线参数写（欧洲 brainpool 证书的写法），曲线参数从 JDK 的密钥里取。 */
    private fun explicitCurveCertificate(key: ECPublicKey): ByteArray {
        val params = key.params
        val size = (params.order.bitLength() + 7) / 8
        fun fixed(v: BigInteger) = v.toByteArray().let { b -> if (b.size > size) b.copyOfRange(b.size - size, b.size) else ByteArray(size - b.size) + b }
        val p = (params.curve.field as ECFieldFp).p
        val explicit = Der.seq(
            Der.int(1),
            Der.seq(Der.oid("1.2.840.10045.1.1"), Der.int(p)),
            Der.seq(Der.octets(fixed(params.curve.a)), Der.octets(fixed(params.curve.b))),
            Der.octets(byteArrayOf(4) + fixed(params.generator.affineX) + fixed(params.generator.affineY)),
            Der.int(params.order),
            Der.int(params.cofactor.toLong()),
        )
        val spki = Der.seq(
            Der.seq(Der.oid("1.2.840.10045.2.1"), explicit),
            Der.bits(byteArrayOf(4) + fixed(key.w.affineX) + fixed(key.w.affineY)),
        )
        val tbs = Der.seq(
            Der.ctx(0, Der.int(2)),
            Der.int(42),
            Der.seq(Der.oid("1.2.840.10045.4.3.2")),
            Der.seq(),
            Der.seq(),
            Der.seq(),
            spki,
        )
        return Der.seq(tbs, Der.seq(Der.oid("1.2.840.10045.4.3.2")), Der.bits(ByteArray(8)))
    }

    private companion object {
        const val SHA256 = "2.16.840.1.101.3.4.2.1"
        const val LDS_OID = "2.23.136.1.1.1"

        /** 证书的位置随便放一段 `30`：解析只取原始字节。 */
        val FAKE_CERT = Der.seq(Der.int(1), Der.utf8("not a real certificate"))
    }
}
