package dev.toolbox.core.nfc

import java.math.BigInteger

/**
 * 素数域上的短 Weierstrass 曲线 y² = x³ + ax + b（mod p），[n] 是基点 G 的阶。
 *
 * 只用来公开验签，不处理私钥，所以不需要防侧信道；仿射坐标、逐位倍加，写法以清楚为先。
 * 自己用 [BigInteger] 写而不走 JCA：有的曲线（如 secp128r1）安卓和新版 JDK 的提供者都不带。
 */
class EcCurve(
    val p: BigInteger,
    val a: BigInteger,
    val b: BigInteger,
    val gx: BigInteger,
    val gy: BigInteger,
    val n: BigInteger,
) {
    val g: EcPoint get() = EcPoint(gx, gy)

    /** 点是否在曲线上（无穷远点算在上面）。 */
    fun contains(point: EcPoint?): Boolean {
        if (point == null) return true
        val (x, y) = point
        if (x.signum() < 0 || x >= p || y.signum() < 0 || y >= p) return false
        return y.multiply(y).subtract(x.multiply(x).multiply(x).add(a.multiply(x)).add(b)).mod(p).signum() == 0
    }

    /** 点加法；null 表示无穷远点。 */
    fun add(first: EcPoint?, second: EcPoint?): EcPoint? {
        if (first == null) return second
        if (second == null) return first
        val (x1, y1) = first
        val (x2, y2) = second
        val lambda = if (x1 == x2) {
            // 互为相反数（含 y = 0 的二阶点）相加得无穷远点
            if (y1.add(y2).mod(p).signum() == 0) return null
            x1.multiply(x1).multiply(THREE).add(a).multiply(y1.shiftLeft(1).modInverse(p)).mod(p)
        } else {
            y2.subtract(y1).multiply(x2.subtract(x1).mod(p).modInverse(p)).mod(p)
        }
        val x3 = lambda.multiply(lambda).subtract(x1).subtract(x2).mod(p)
        val y3 = lambda.multiply(x1.subtract(x3)).subtract(y1).mod(p)
        return EcPoint(x3, y3)
    }

    /** 标量乘 k·P，从最高位起逐位「倍、加」。k 为 0 或 P 为无穷远点时得无穷远点。 */
    fun multiply(point: EcPoint?, k: BigInteger): EcPoint? {
        require(k.signum() >= 0) { "k must not be negative" }
        var result: EcPoint? = null
        for (bit in k.bitLength() - 1 downTo 0) {
            result = add(result, result)
            if (k.testBit(bit)) result = add(result, point)
        }
        return result
    }

    private companion object {
        val THREE: BigInteger = BigInteger.valueOf(3)
    }
}

/** 仿射坐标的点。 */
data class EcPoint(val x: BigInteger, val y: BigInteger)

/**
 * ECDSA 验签：e 是已经换成整数的消息（调用方决定要不要先哈希），(r, s) 是签名，Q = ([qx], [qy]) 是公钥。
 * 公钥不在曲线上、r 或 s 不在 [1, n − 1] 时直接判不通过。
 */
fun ecdsaVerify(curve: EcCurve, qx: BigInteger, qy: BigInteger, e: BigInteger, r: BigInteger, s: BigInteger): Boolean {
    val n = curve.n
    if (r.signum() <= 0 || r >= n || s.signum() <= 0 || s >= n) return false
    val q = EcPoint(qx, qy)
    if (!curve.contains(q)) return false
    val w = s.modInverse(n)
    val u1 = e.mod(n).multiply(w).mod(n)
    val u2 = r.multiply(w).mod(n)
    val point = curve.add(curve.multiply(curve.g, u1), curve.multiply(q, u2)) ?: return false
    return point.x.mod(n) == r
}
