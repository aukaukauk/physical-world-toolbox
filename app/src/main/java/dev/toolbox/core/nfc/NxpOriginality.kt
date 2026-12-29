package dev.toolbox.core.nfc

import java.math.BigInteger

/** SEC 2 的 secp128r1，恩智浦 NTAG21x / Ultralight EV1 的原厂签名用这条曲线。 */
val SECP128R1: EcCurve = EcCurve(
    p = hexInt("FFFFFFFDFFFFFFFFFFFFFFFFFFFFFFFF"),
    a = hexInt("FFFFFFFDFFFFFFFFFFFFFFFFFFFFFFFC"),
    b = hexInt("E87579C11079F43DD824993C2CEE5ED3"),
    gx = hexInt("161FF7528B899B2D0C28607CA52C5B86"),
    gy = hexInt("CF5AC8395BAFEB13C02DA292DDED7A83"),
    n = hexInt("FFFFFFFE0000000075A30D1B9038A115"),
)

/**
 * 恩智浦公开的原厂签名公钥（X ‖ Y）。取自 Proxmark3 客户端 `client/src/crypto/originality.c` 的公钥表，
 * 三个点都核过在 secp128r1 上。
 */
enum class OriginalityKey(val x: BigInteger, val y: BigInteger) {
    NTAG21X(hexInt("494E1A386D3D3CFE3DC10E5DE68A499B"), hexInt("1C202DB5B132393E89ED19FE5BE8BC61")),
    ULTRALIGHT_EV1(hexInt("90933BDCD6E99B4E255E3DA55389A827"), hexInt("564E11718E017292FAF23226A96614B8")),
    NXP_LEGACY(hexInt("A748B6A632FBEE2C0897702B33BEA1C0"), hexInt("74998E17B84ACA04FF267E5D2C91F6DC")),
    ;

    internal val comb: Secp128r1Field.Comb by lazy { Secp128r1Field.Comb(EcPoint(x, y)) }
}

/** 读签名命令的结果。 */
sealed interface SignatureCheck {
    /** 签名对上了 [key]。 */
    data class Genuine(val key: OriginalityKey) : SignatureCheck

    /** 有 32 字节签名，但没有对上任何一把已知公钥。 */
    data object Mismatch : SignatureCheck

    /** 芯片不回答读签名命令，或回的长度不对。 */
    data object NoSignature : SignatureCheck

    /** 读签名时标签移开了，不知道结果。 */
    data object Interrupted : SignatureCheck
}

const val ORIGINALITY_SIGNATURE_BYTES = 32

/**
 * 用三把已知公钥逐一验 [signature]（r ‖ s，各 16 字节，大端）。消息就是 [uid] 当成大端整数，不做哈希。
 * 签名长度不对时为 [SignatureCheck.NoSignature]。
 */
fun verifyOriginality(uid: ByteArray, signature: ByteArray): SignatureCheck {
    if (signature.size != ORIGINALITY_SIGNATURE_BYTES || uid.isEmpty()) return SignatureCheck.NoSignature
    val half = ORIGINALITY_SIGNATURE_BYTES / 2
    val r = BigInteger(1, signature.copyOfRange(0, half))
    val s = BigInteger(1, signature.copyOfRange(half, ORIGINALITY_SIGNATURE_BYTES))
    val n = SECP128R1.n
    if (r.signum() <= 0 || r >= n || s.signum() <= 0 || s >= n || r >= SECP128R1.p) return SignatureCheck.Mismatch
    val e = BigInteger(1, uid)
    // 三把公钥共用同一份 w、u1、u2 与 u1·G，配合 4 切片预计算表各只需 32 次倍点，零模逆、零中间 BigInteger
    val w = s.modInverse(n)
    val u1 = e.mod(n).multiply(w).mod(n)
    val u2 = r.multiply(w).mod(n)
    val u1l = Secp128r1Field.toLimbs(u1)
    val u2l = Secp128r1Field.toLimbs(u2)
    val rLimbs = Secp128r1Field.toLimbs(r)
    val ws = Secp128r1Field.Workspace()
    // 槽 12..23 存 u1·G，槽 0..11 复用存 u2·Q 和 u1·G + u2·Q
    val u1gOk = ws.scalarMulComb(12, Secp128r1Field.gComb, u1l[0], u1l[1], u1l[2], u1l[3])
    for (key in OriginalityKey.entries) {
        val u2qOk = ws.scalarMulComb(0, key.comb, u2l[0], u2l[1], u2l[2], u2l[3])
        val sumOk = ws.addJacobian(0, 0, u2qOk, 12, u1gOk)
        if (ws.matchesX(0, sumOk, rLimbs)) return SignatureCheck.Genuine(key)
    }
    return SignatureCheck.Mismatch
}

private fun hexInt(hex: String): BigInteger = BigInteger(hex, 16)
