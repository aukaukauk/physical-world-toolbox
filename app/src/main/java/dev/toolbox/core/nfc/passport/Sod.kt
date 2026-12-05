package dev.toolbox.core.nfc.passport

import dev.toolbox.core.nfc.EcCurve
import dev.toolbox.core.nfc.apdu.Tlv
import dev.toolbox.core.nfc.apdu.TlvFormatException
import dev.toolbox.core.nfc.apdu.first
import dev.toolbox.core.nfc.apdu.parseTlvs
import dev.toolbox.core.nfc.ecdsaVerify
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.PublicKey
import java.security.Signature
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec

/**
 * 文档安全对象（EF.SOD）里核对要用的部分：CMS SignedData 的封装内容（各数据组的哈希）、签名者信息和签发证书。
 *
 * @property eContent 封装内容的原样字节（LDS 安全对象）。
 * @property signedAttributes 已签属性整段原样字节（首字节是 `A0`）；没有时为 null。
 * @property signatureParameters 签名算法的参数（整段 TLV），PSS 要用；没有时为 null。
 * @property certificate 第一张证书的整段原样字节（签发证书）；SOD 里没带时为 null。
 */
class Sod(
    val hashAlgorithm: String,
    val dataGroupHashes: Map<Int, ByteArray>,
    val eContent: ByteArray,
    val signedAttributes: ByteArray?,
    val messageDigest: ByteArray?,
    val digestAlgorithm: String,
    val signatureAlgorithm: String,
    val signatureParameters: ByteArray?,
    val signature: ByteArray,
    val certificate: ByteArray?,
)

/** 解析 EF.SOD：`77` → ContentInfo → SignedData。结构不对时返回 null。三个算法都是点分的 OID。 */
fun parseSod(bytes: ByteArray): Sod? = try {
    parseSodOrThrow(bytes)
} catch (_: TlvFormatException) {
    null
} catch (_: IndexOutOfBoundsException) {
    null
} catch (_: NumberFormatException) {
    // 长度为 0 的 INTEGER
    null
}

private fun parseSodOrThrow(bytes: ByteArray): Sod? {
    val contentInfo = parseTlvs(bytes).first(0x77)?.children()?.first(0x30) ?: return null
    val signedData = contentInfo.children().first(0xA0)?.children()?.first(0x30) ?: return null
    val parts = signedData.children()
    val encap = parts.firstOrNull { it.tag == 0x30 } ?: return null
    val eContent = encap.children().first(0xA0)?.children()?.first(0x04)?.value ?: return null
    val certificate = parts.first(0xA0)?.children()?.first(0x30)?.raw
    // 第一个 31 是摘要算法集，签名者集是最后一个
    val signer = parts.lastOrNull { it.tag == 0x31 }?.children()?.first(0x30)?.children() ?: return null

    // 签名者：版本、标识、摘要算法、[已签属性]、签名算法、签名值
    if (signer.size < 5) return null
    val digestAlgorithm = algorithmOid(signer[2]) ?: return null
    var i = 3
    val signedAttributes = signer[i].takeIf { it.tag == 0xA0 }?.also { i++ }
    val signatureAlgorithmTlv = signer.getOrNull(i) ?: return null
    val signatureAlgorithm = algorithmOid(signatureAlgorithmTlv) ?: return null
    val signatureParameters = signatureAlgorithmTlv.children().getOrNull(1)?.raw
    val signature = signer.getOrNull(i + 1)?.takeIf { it.tag == 0x04 }?.value ?: return null

    val messageDigest = signedAttributes?.children()?.firstNotNullOfOrNull { attribute ->
        val fields = attribute.children()
        if (fields.firstOrNull()?.tag == 0x06 && oidString(fields[0].value) == OID_MESSAGE_DIGEST) {
            fields.getOrNull(1)?.children()?.first(0x04)?.value
        } else {
            null
        }
    }

    // LDS 安全对象：版本、哈希算法、一串 { 数据组号, 哈希 }
    val lds = parseTlvs(eContent).first(0x30)?.children() ?: return null
    if (lds.size < 3) return null
    val hashAlgorithm = algorithmOid(lds[1]) ?: return null
    val hashes = LinkedHashMap<Int, ByteArray>()
    for (entry in lds[2].children()) {
        val fields = entry.children()
        val number = fields.firstOrNull()?.takeIf { it.tag == 0x02 }?.value ?: continue
        val hash = fields.getOrNull(1)?.takeIf { it.tag == 0x04 }?.value ?: continue
        hashes[BigInteger(number).toInt()] = hash
    }
    return Sod(
        hashAlgorithm = hashAlgorithm,
        dataGroupHashes = hashes,
        eContent = eContent,
        signedAttributes = signedAttributes?.raw,
        messageDigest = messageDigest,
        digestAlgorithm = digestAlgorithm,
        signatureAlgorithm = signatureAlgorithm,
        signatureParameters = signatureParameters,
        signature = signature,
        certificate = certificate,
    )
}

/** AlgorithmIdentifier（`30 { 06 OID, 参数 }`）里的 OID。 */
private fun algorithmOid(tlv: Tlv): String? {
    if (tlv.tag != 0x30) return null
    val oid = tlv.children().firstOrNull()?.takeIf { it.tag == 0x06 } ?: return null
    return oidString(oid.value)
}

/** OID 的值字节写成点分形式（`2A 86 48 86 F7 0D` → `1.2.840.113549`）。 */
fun oidString(value: ByteArray): String {
    val parts = mutableListOf<BigInteger>()
    var acc = BigInteger.ZERO
    for (b in value) {
        acc = acc.shiftLeft(7).or(BigInteger.valueOf((b.toInt() and 0x7F).toLong()))
        if (b.toInt() and 0x80 == 0) {
            parts += acc
            acc = BigInteger.ZERO
        }
    }
    if (parts.isEmpty()) return ""
    val first = parts[0]
    val head = when {
        first < BigInteger.valueOf(40) -> listOf(BigInteger.ZERO, first)
        first < BigInteger.valueOf(80) -> listOf(BigInteger.ONE, first - BigInteger.valueOf(40))
        else -> listOf(BigInteger.valueOf(2), first - BigInteger.valueOf(80))
    }
    return (head + parts.drop(1)).joinToString(".")
}

/** 某个数据组的哈希核对结果。 */
enum class HashMatch {
    MATCH,
    MISMATCH,

    /** SOD 里的哈希算法不认识，比不了。 */
    UNKNOWN,
}

enum class SignatureVerdict {
    VALID,
    INVALID,

    /** 本机不支持这种算法，或者没有能用的公钥。 */
    UNSUPPORTED,
}

/**
 * 核对的结果。
 *
 * @property hashes 交进来的每个数据组：算出来的哈希和 SOD 里记的比（SOD 没记这一组算不一致）。
 * @property contentDigestMatches 已签属性里的 messageDigest 是否等于封装内容的摘要（没有已签属性时为 true）。
 * @property algorithm 签名算法的 JCA 名字（`SHA256withRSA`）；不认识时为 null。
 */
data class SodCheck(
    val hashes: Map<Int, HashMatch>,
    val contentDigestMatches: Boolean,
    val signature: SignatureVerdict,
    val algorithm: String?,
) {
    /** 签名能不能把这份 SOD 的内容担保下来：签名有效，并且签的确实是这份内容。 */
    val signatureHolds: SignatureVerdict
        get() = if (signature == SignatureVerdict.VALID && !contentDigestMatches) SignatureVerdict.INVALID else signature
}

/**
 * 核对 SOD：
 * 1. [files]（数据组号 → 文件全部字节）逐个算哈希，和 SOD 里记的比；
 * 2. 有已签属性时，封装内容的摘要要等于其中的 messageDigest；
 * 3. 用 [key]（签发证书里的公钥）验签：有已签属性时待验数据是已签属性（首字节 `A0` 换成 `31`），否则是封装内容。
 *    ECDSA 而平台验不了（没有 [key] 或抛异常）时，[certificate] 的公钥用显式曲线参数写的，就用自己的椭圆曲线验。
 */
fun checkSod(sod: Sod, files: Map<Int, ByteArray>, key: PublicKey?, certificate: ByteArray? = sod.certificate): SodCheck {
    val hashName = DIGESTS[sod.hashAlgorithm]
    val hashes = files.mapValues { (number, bytes) ->
        val expected = sod.dataGroupHashes[number]
        when {
            hashName == null -> HashMatch.UNKNOWN
            expected == null -> HashMatch.MISMATCH
            MessageDigest.getInstance(hashName).digest(bytes).contentEquals(expected) -> HashMatch.MATCH
            else -> HashMatch.MISMATCH
        }
    }
    val signedAttributes = sod.signedAttributes
    val digestName = DIGESTS[sod.digestAlgorithm]
    val contentDigestMatches = when {
        signedAttributes == null -> true
        digestName == null || sod.messageDigest == null -> false
        else -> MessageDigest.getInstance(digestName).digest(sod.eContent).contentEquals(sod.messageDigest)
    }
    val signed = signedAttributes?.copyOf()?.also { it[0] = 0x31 } ?: sod.eContent

    val algorithm = signatureAlgorithm(sod) ?: return SodCheck(hashes, contentDigestMatches, SignatureVerdict.UNSUPPORTED, null)
    var verdict = if (key == null) SignatureVerdict.UNSUPPORTED else platformVerify(algorithm, key, signed, sod.signature)
    if (verdict == SignatureVerdict.UNSUPPORTED && algorithm.ec && certificate != null) {
        explicitCurveVerify(certificate, algorithm.digest, signed, sod.signature)?.let {
            verdict = if (it) SignatureVerdict.VALID else SignatureVerdict.INVALID
        }
    }
    return SodCheck(hashes, contentDigestMatches, verdict, algorithm.displayName)
}

/** 认出来的签名算法：[digest] 是 MessageDigest 的名字，[displayName] 是 JCA 签名名（PSS 写成安卓的叫法）。 */
private class SignatureAlgorithm(val digest: String, val ec: Boolean, val pssSalt: Int? = null) {
    private val short: String get() = digest.replace("-", "")
    val displayName: String
        get() = when {
            pssSalt != null -> "${short}withRSA/PSS"
            ec -> "${short}withECDSA"
            else -> "${short}withRSA"
        }
}

private fun signatureAlgorithm(sod: Sod): SignatureAlgorithm? {
    val oid = sod.signatureAlgorithm
    RSA_SIGNATURES[oid]?.let { return SignatureAlgorithm(it, ec = false) }
    ECDSA_SIGNATURES[oid]?.let { return SignatureAlgorithm(it, ec = true) }
    return when (oid) {
        OID_RSA_ENCRYPTION -> DIGESTS[sod.digestAlgorithm]?.let { SignatureAlgorithm(it, ec = false) }
        OID_EC_PUBLIC_KEY -> DIGESTS[sod.digestAlgorithm]?.let { SignatureAlgorithm(it, ec = true) }
        OID_RSA_PSS -> pssAlgorithm(sod.signatureParameters)
        else -> null
    }
}

/** RSASSA-PSS 的参数：`30 { [0] 哈希算法, [1] 掩码函数, [2] 盐长, [3] 尾字段 }`，缺省是 SHA-1 和 20。 */
private fun pssAlgorithm(parameters: ByteArray?): SignatureAlgorithm? {
    var digest = "SHA-1"
    var salt = 20
    if (parameters != null) {
        try {
            val fields = parseTlvs(parameters).first(0x30)?.children().orEmpty()
            fields.first(0xA0)?.children()?.firstOrNull()?.let { hash ->
                digest = algorithmOid(hash)?.let(DIGESTS::get) ?: return null
            }
            fields.first(0xA2)?.children()?.first(0x02)?.let { salt = BigInteger(it.value).toInt() }
        } catch (_: TlvFormatException) {
            return null
        } catch (_: NumberFormatException) {
            // 盐长是长度为 0 的 INTEGER
            return null
        }
    }
    return SignatureAlgorithm(digest, ec = false, pssSalt = salt)
}

private fun platformVerify(algorithm: SignatureAlgorithm, key: PublicKey, data: ByteArray, signature: ByteArray): SignatureVerdict = try {
    val verifier = if (algorithm.pssSalt != null) {
        val engine = try {
            Signature.getInstance(algorithm.displayName)
        } catch (_: NoSuchAlgorithmException) {
            Signature.getInstance("RSASSA-PSS")
        }
        engine.setParameter(
            PSSParameterSpec(algorithm.digest, "MGF1", MGF1ParameterSpec(algorithm.digest), algorithm.pssSalt, 1),
        )
        engine
    } else {
        Signature.getInstance(algorithm.displayName)
    }
    verifier.initVerify(key)
    verifier.update(data)
    if (verifier.verify(signature)) SignatureVerdict.VALID else SignatureVerdict.INVALID
} catch (_: GeneralSecurityException) {
    SignatureVerdict.UNSUPPORTED
} catch (_: RuntimeException) {
    // 有的提供者对不认识的参数抛 IllegalArgumentException、ProviderException
    SignatureVerdict.UNSUPPORTED
}

/**
 * 用证书里显式写出的曲线参数验 ECDSA。证书的公钥不是 EC、参数只给了曲线 OID（不凭记忆补常数）、
 * 结构不认识时返回 null；能验时返回是否通过。
 */
private fun explicitCurveVerify(certificate: ByteArray, digest: String, data: ByteArray, signature: ByteArray): Boolean? = try {
    val (curve, q) = explicitCurveKey(certificate) ?: return null
    val rs = parseTlvs(signature).first(0x30)?.children() ?: return null
    if (rs.size != 2 || rs[0].tag != 0x02 || rs[1].tag != 0x02) return null
    val hash = MessageDigest.getInstance(digest).digest(data)
    var e = BigInteger(1, hash)
    val excess = hash.size * 8 - curve.n.bitLength()
    if (excess > 0) e = e.shiftRight(excess)
    ecdsaVerify(curve, q.first, q.second, e, BigInteger(rs[0].value), BigInteger(rs[1].value))
} catch (_: TlvFormatException) {
    null
} catch (_: IndexOutOfBoundsException) {
    null
} catch (_: ArithmeticException) {
    null
} catch (_: NumberFormatException) {
    // r 或 s 是长度为 0 的 INTEGER
    null
}

/** 证书 → 待签部分 → 公钥信息（跳过可选的 `A0` 版本后的第 6 项）里的显式曲线参数和公钥点。 */
private fun explicitCurveKey(certificate: ByteArray): Pair<EcCurve, Pair<BigInteger, BigInteger>>? {
    val tbs = parseTlvs(certificate).first(0x30)?.children()?.firstOrNull()?.children() ?: return null
    val fields = if (tbs.firstOrNull()?.tag == 0xA0) tbs.drop(1) else tbs
    val spki = fields.getOrNull(5)?.children() ?: return null
    val algorithm = spki.getOrNull(0)?.children() ?: return null
    if (algorithm.firstOrNull()?.tag != 0x06 || oidString(algorithm[0].value) != OID_EC_PUBLIC_KEY) return null
    val params = algorithm.getOrNull(1)?.takeIf { it.tag == 0x30 }?.children() ?: return null
    val field = params.getOrNull(1)?.children() ?: return null
    if (field.firstOrNull()?.tag != 0x06 || oidString(field[0].value) != OID_PRIME_FIELD) return null
    val p = BigInteger(1, field[1].value)
    val ab = params[2].children()
    val a = BigInteger(1, ab[0].value)
    val b = BigInteger(1, ab[1].value)
    val g = point(params[3].value) ?: return null
    val n = BigInteger(1, params[4].value)
    val bits = spki.getOrNull(1)?.takeIf { it.tag == 0x03 }?.value ?: return null
    if (bits.isEmpty() || bits[0].toInt() != 0) return null
    val q = point(bits.copyOfRange(1, bits.size)) ?: return null
    return EcCurve(p, a, b, g.first, g.second, n) to q
}

/** 未压缩的点 `04 ‖ X ‖ Y`。 */
private fun point(bytes: ByteArray): Pair<BigInteger, BigInteger>? {
    if (bytes.size < 3 || bytes[0].toInt() != 0x04 || (bytes.size - 1) % 2 != 0) return null
    val half = (bytes.size - 1) / 2
    return BigInteger(1, bytes.copyOfRange(1, 1 + half)) to BigInteger(1, bytes.copyOfRange(1 + half, bytes.size))
}

private val DIGESTS = mapOf(
    "1.3.14.3.2.26" to "SHA-1",
    "2.16.840.1.101.3.4.2.1" to "SHA-256",
    "2.16.840.1.101.3.4.2.2" to "SHA-384",
    "2.16.840.1.101.3.4.2.3" to "SHA-512",
    "2.16.840.1.101.3.4.2.4" to "SHA-224",
)

private val RSA_SIGNATURES = mapOf(
    "1.2.840.113549.1.1.5" to "SHA-1",
    "1.2.840.113549.1.1.11" to "SHA-256",
    "1.2.840.113549.1.1.12" to "SHA-384",
    "1.2.840.113549.1.1.13" to "SHA-512",
    "1.2.840.113549.1.1.14" to "SHA-224",
)

private val ECDSA_SIGNATURES = mapOf(
    "1.2.840.10045.4.1" to "SHA-1",
    "1.2.840.10045.4.3.1" to "SHA-224",
    "1.2.840.10045.4.3.2" to "SHA-256",
    "1.2.840.10045.4.3.3" to "SHA-384",
    "1.2.840.10045.4.3.4" to "SHA-512",
)

private const val OID_RSA_ENCRYPTION = "1.2.840.113549.1.1.1"
private const val OID_RSA_PSS = "1.2.840.113549.1.1.10"
private const val OID_EC_PUBLIC_KEY = "1.2.840.10045.2.1"
private const val OID_PRIME_FIELD = "1.2.840.10045.1.1"
private const val OID_MESSAGE_DIGEST = "1.2.840.113549.1.9.4"
