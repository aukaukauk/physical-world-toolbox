package dev.toolbox.core.nfc

import java.math.BigInteger

/**
 * 素数域上的短 Weierstrass 曲线 y² = x³ + ax + b（mod p），[n] 是基点 G 的阶。
 *
 * 只用来公开验签，不处理私钥，所以不需要防侧信道。标量乘和双标量乘（Shamir）在 Jacobian 射影坐标下完成，
 * 全程只做一次模逆（从数百次降为一次）。自己用 [BigInteger] 写而不走 JCA：有的曲线（如 secp128r1）
 * 安卓和新版 JDK 的提供者都不带。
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

    /** a ≡ −3 (mod p) 时 Jacobian 倍点公式省两次平方（secp128r1 / P-256 等均满足）。 */
    private val aIsMinusThree: Boolean = a.add(THREE).mod(p).signum() == 0

    /** Jacobian 射影坐标点 (X, Y, Z)，对应仿射点 (X / Z², Y / Z³)；null 表示无穷远点。 */
    internal class JPoint(val x: BigInteger, val y: BigInteger, val z: BigInteger)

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

    /** 标量乘 k·P，Jacobian 坐标下逐位倍加，末尾只做一次模逆。k 为 0 或 P 为无穷远点时得无穷远点。 */
    fun multiply(point: EcPoint?, k: BigInteger): EcPoint? {
        require(k.signum() >= 0) { "k must not be negative" }
        if (point == null || k.signum() == 0) return null
        return toAffine(multiplyJacobian(point, k))
    }

    /** 标量乘 k·P，保留在 Jacobian 坐标中供多把公钥验签复用。 */
    internal fun multiplyJacobian(point: EcPoint, k: BigInteger): JPoint? {
        if (k.signum() == 0) return null
        var acc: JPoint? = null
        for (bit in k.bitLength() - 1 downTo 0) {
            acc = doubleJacobian(acc)
            if (k.testBit(bit)) acc = addMixed(acc, point)
        }
        return acc
    }

    /** 双标量乘 k1·P1 + k2·P2（Shamir 同步倍加），保留 Jacobian 坐标供零模逆验签。 */
    internal fun multiplyTwoJacobian(p1: EcPoint, k1: BigInteger, p2: EcPoint, k2: BigInteger): JPoint? {
        val bits = maxOf(k1.bitLength(), k2.bitLength())
        if (bits == 0) return null
        val sum = add(p1, p2)
        var acc: JPoint? = null
        for (bit in bits - 1 downTo 0) {
            acc = doubleJacobian(acc)
            val b1 = k1.testBit(bit)
            val b2 = k2.testBit(bit)
            acc = when {
                b1 && b2 -> if (sum != null) addMixed(acc, sum) else acc
                b1 -> addMixed(acc, p1)
                b2 -> addMixed(acc, p2)
                else -> acc
            }
        }
        return acc
    }

    /** 双标量乘 k1·P1 + k2·P2（Shamir 同步倍加），比分别算两次少一半倍点运算，且末尾仅一次模逆。 */
    internal fun multiplyTwo(p1: EcPoint, k1: BigInteger, p2: EcPoint, k2: BigInteger): EcPoint? =
        toAffine(multiplyTwoJacobian(p1, k1, p2, k2))

    /** Jacobian 倍点：零模逆。 */
    internal fun doubleJacobian(pt: JPoint?): JPoint? {
        if (pt == null || pt.y.signum() == 0) return null
        val x1 = pt.x
        val y1 = pt.y
        val z1 = pt.z
        val z1Sq = z1.multiply(z1).mod(p)
        val m = if (aIsMinusThree) {
            THREE.multiply(x1.subtract(z1Sq)).multiply(x1.add(z1Sq)).mod(p)
        } else {
            val z1Quad = z1Sq.multiply(z1Sq).mod(p)
            THREE.multiply(x1.multiply(x1)).add(a.multiply(z1Quad)).mod(p)
        }
        val y1Sq = y1.multiply(y1).mod(p)
        val s = x1.multiply(y1Sq).shiftLeft(2).mod(p)
        val x3 = m.multiply(m).subtract(s.shiftLeft(1)).mod(p)
        val y3 = m.multiply(s.subtract(x3)).subtract(y1Sq.multiply(y1Sq).shiftLeft(3)).mod(p)
        val z3 = y1.multiply(z1).shiftLeft(1).mod(p)
        return if (z3.signum() == 0) null else JPoint(x3, y3, z3)
    }

    /** 混合加：Jacobian 点 + 仿射点（Z₂ = 1），零模逆。 */
    internal fun addMixed(pt: JPoint?, q: EcPoint): JPoint? {
        if (pt == null) return JPoint(q.x, q.y, BigInteger.ONE)
        val z1 = pt.z
        val z1Sq = z1.multiply(z1).mod(p)
        val u2 = q.x.multiply(z1Sq).mod(p)
        val s2 = q.y.multiply(z1Sq.multiply(z1).mod(p)).mod(p)
        val h = u2.subtract(pt.x).mod(p)
        val r = s2.subtract(pt.y).mod(p)
        if (h.signum() == 0) {
            return if (r.signum() == 0) doubleJacobian(pt) else null
        }
        val hSq = h.multiply(h).mod(p)
        val hCu = hSq.multiply(h).mod(p)
        val u1hSq = pt.x.multiply(hSq).mod(p)
        val x3 = r.multiply(r).subtract(hCu).subtract(u1hSq.shiftLeft(1)).mod(p)
        val y3 = r.multiply(u1hSq.subtract(x3)).subtract(pt.y.multiply(hCu)).mod(p)
        val z3 = z1.multiply(h).mod(p)
        return JPoint(x3, y3, z3)
    }

    /** 两个 Jacobian 点相加，零模逆。 */
    internal fun addJacobian(p1: JPoint?, p2: JPoint?): JPoint? {
        if (p1 == null) return p2
        if (p2 == null) return p1
        val z1Sq = p1.z.multiply(p1.z).mod(p)
        val z2Sq = p2.z.multiply(p2.z).mod(p)
        val u1 = p1.x.multiply(z2Sq).mod(p)
        val u2 = p2.x.multiply(z1Sq).mod(p)
        val s1 = p1.y.multiply(z2Sq.multiply(p2.z).mod(p)).mod(p)
        val s2 = p2.y.multiply(z1Sq.multiply(p1.z).mod(p)).mod(p)
        val h = u2.subtract(u1).mod(p)
        val r = s2.subtract(s1).mod(p)
        if (h.signum() == 0) {
            return if (r.signum() == 0) doubleJacobian(p1) else null
        }
        val hSq = h.multiply(h).mod(p)
        val hCu = hSq.multiply(h).mod(p)
        val u1hSq = u1.multiply(hSq).mod(p)
        val x3 = r.multiply(r).subtract(hCu).subtract(u1hSq.shiftLeft(1)).mod(p)
        val y3 = r.multiply(u1hSq.subtract(x3)).subtract(s1.multiply(hCu)).mod(p)
        val z3 = p1.z.multiply(p2.z).mod(p).multiply(h).mod(p)
        return JPoint(x3, y3, z3)
    }

    /** 转回仿射坐标（仅一次模逆）。 */
    internal fun toAffine(pt: JPoint?): EcPoint? {
        if (pt == null || pt.z.signum() == 0) return null
        val zInv = pt.z.modInverse(p)
        val zInv2 = zInv.multiply(zInv).mod(p)
        val zInv3 = zInv2.multiply(zInv).mod(p)
        return EcPoint(pt.x.multiply(zInv2).mod(p), pt.y.multiply(zInv3).mod(p))
    }

    /** 仅取出仿射横坐标 x = X / Z² (mod p)，验签时不用算 y。 */
    internal fun toAffineX(pt: JPoint?): BigInteger? {
        if (pt == null || pt.z.signum() == 0) return null
        val zInv = pt.z.modInverse(p)
        val zInv2 = zInv.multiply(zInv).mod(p)
        return pt.x.multiply(zInv2).mod(p)
    }

    /**
     * 仅验证点 (X, Y, Z) 的仿射横坐标 mod n 是否等于 r：
     * x ∈ [0, p−1] 满足 x mod n == r 仅当 r < p 且存在 k ≥ 0 使 x = r + k·n < p。
     * 用乘法验证 X ≡ (r + k·n)·Z² (mod p)，连最后一次模逆都省掉。
     */
    internal fun matchesAffineXModN(pt: JPoint?, r: BigInteger): Boolean {
        if (pt == null || pt.z.signum() == 0 || r.signum() < 0 || r >= p) return false
        val zSq = pt.z.multiply(pt.z).mod(p)
        val x = pt.x.mod(p)
        var candidate = r
        while (candidate < p) {
            if (x == candidate.multiply(zSq).mod(p)) return true
            candidate = candidate.add(n)
        }
        return false
    }

    private companion object {
        val THREE: BigInteger = BigInteger.valueOf(3)
    }
}

/**
 * secp128r1（p = 2^128 − 2^97 − 1，a ≡ −3 mod p）专用 4×32 位无符号肢体 Jacobian 引擎。
 *
 * 每项元素以 4 个 32 位正整数（存于 Long 低 32 位）表示，乘法后用 2^128 ≡ 2^97 + 1 (mod p)
 * 直接折叠约减，整段 128 位标量乘零 BigInteger 分配、零模逆。仅用于公开验签。
 */
internal object Secp128r1Field {
    private const val M = 0xFFFF_FFFFL
    private const val P3 = 0xFFFF_FFFDL
    private const val P_TOP = 0xFFFF_FFFEL

    /** 仿射点（8 个 Long：x[0..3], y[0..3]）。 */
    class Affine(val v: LongArray)

    /**
     * 固定基点 4 切片（每片 32 位）预计算表：存 {P, 2^32·P, 2^64·P, 2^96·P} 的 15 个非空子集和。
     * 标量乘循环次数从 128 次倍点降为 32 次倍点，零 BigInteger 调用。
     */
    class Comb(base: EcPoint) {
        val table: Array<Affine?> = arrayOfNulls(16)

        init {
            val bases = arrayOfNulls<EcPoint>(4)
            var cur: EcPoint? = base
            for (s in 0 until 4) {
                bases[s] = cur
                if (s < 3 && cur != null) {
                    var j: EcCurve.JPoint? = EcCurve.JPoint(cur.x, cur.y, BigInteger.ONE)
                    repeat(32) { j = SECP128R1.doubleJacobian(j) }
                    cur = SECP128R1.toAffine(j)
                }
            }
            val pts = arrayOfNulls<EcPoint>(16)
            for (mask in 1 until 16) {
                val lsb = Integer.numberOfTrailingZeros(mask)
                val prev = mask xor (1 shl lsb)
                val sum = if (prev == 0) bases[lsb] else SECP128R1.add(pts[prev], bases[lsb])
                pts[mask] = sum
                if (sum != null) table[mask] = toAffine(sum)
            }
        }
    }

    /** 可复用的 4-limb 临时工作区与 Jacobian 点，整次验签共用一份避免堆分配。 */
    class Workspace {
        // 0..3: rx, 4..7: ry, 8..11: rz; 12..15: ax, 16..19: ay, 20..23: az; 24..71: 临时寄存器 t0..t11
        val b = LongArray(72)

        fun isZero(o: Int): Boolean = (b[o] or b[o + 1] or b[o + 2] or b[o + 3]) == 0L

        fun copy(dst: Int, src: Int) {
            b[dst] = b[src]
            b[dst + 1] = b[src + 1]
            b[dst + 2] = b[src + 2]
            b[dst + 3] = b[src + 3]
        }

        fun loadAffine(dst: Int, pt: Affine) {
            val v = pt.v
            for (i in 0 until 8) b[dst + i] = v[i]
            b[dst + 8] = 1L
            b[dst + 9] = 0L
            b[dst + 10] = 0L
            b[dst + 11] = 0L
        }

        fun reduceFinal(dst: Int, c0: Long, c1: Long, c2: Long, c3: Long) {
            if (c3 >= P_TOP || (c3 == P3 && c2 == M && c1 == M && c0 == M)) {
                // c − p = c + (2^97 + 1) − 2^128
                var r0 = c0 + 1L
                var r1 = c1 + (r0 ushr 32); r0 = r0 and M
                var r2 = c2 + (r1 ushr 32); r1 = r1 and M
                val r3 = (c3 + 2L + (r2 ushr 32)) and M; r2 = r2 and M
                b[dst] = r0; b[dst + 1] = r1; b[dst + 2] = r2; b[dst + 3] = r3
            } else {
                b[dst] = c0; b[dst + 1] = c1; b[dst + 2] = c2; b[dst + 3] = c3
            }
        }

        fun add(dst: Int, oa: Int, ob: Int) {
            var c0 = b[oa] + b[ob]
            var c1 = b[oa + 1] + b[ob + 1] + (c0 ushr 32); c0 = c0 and M
            var c2 = b[oa + 2] + b[ob + 2] + (c1 ushr 32); c1 = c1 and M
            var c3 = b[oa + 3] + b[ob + 3] + (c2 ushr 32); c2 = c2 and M
            val carry = c3 ushr 32; c3 = c3 and M
            if (carry != 0L) {
                c0 += 1L; c1 += c0 ushr 32; c0 = c0 and M
                c2 += c1 ushr 32; c1 = c1 and M
                c3 += 2L + (c2 ushr 32); c2 = c2 and M
            }
            reduceFinal(dst, c0, c1, c2, c3)
        }

        fun sub(dst: Int, oa: Int, ob: Int) {
            var d0 = b[oa] - b[ob]
            var d1 = b[oa + 1] - b[ob + 1] + (d0 shr 32); d0 = d0 and M
            var d2 = b[oa + 2] - b[ob + 2] + (d1 shr 32); d1 = d1 and M
            var d3 = b[oa + 3] - b[ob + 3] + (d2 shr 32); d2 = d2 and M
            if (d3 < 0L) {
                d3 = d3 and M
                d0 += M; d1 += M + (d0 ushr 32); d0 = d0 and M
                d2 += M + (d1 ushr 32); d1 = d1 and M
                d3 = (d3 + P3 + (d2 ushr 32)) and M; d2 = d2 and M
            }
            b[dst] = d0; b[dst + 1] = d1; b[dst + 2] = d2; b[dst + 3] = d3
        }

        fun mul(dst: Int, oa: Int, ob: Int) {
            val a0 = b[oa]; val a1 = b[oa + 1]; val a2 = b[oa + 2]; val a3 = b[oa + 3]
            val b0 = b[ob]; val b1 = b[ob + 1]; val b2 = b[ob + 2]; val b3 = b[ob + 3]
            // 每个 32×32 无符号乘积拆成高低 32 位正数再累加，每列至多 8 项，绝不溢出有符号 Long
            var p = a0 * b0
            var c0 = p and M
            var c1 = p ushr 32
            p = a0 * b1; c1 += p and M; var c2 = p ushr 32
            p = a1 * b0; c1 += p and M; c2 += p ushr 32
            p = a0 * b2; c2 += p and M; var c3 = p ushr 32
            p = a1 * b1; c2 += p and M; c3 += p ushr 32
            p = a2 * b0; c2 += p and M; c3 += p ushr 32
            p = a0 * b3; c3 += p and M; var c4 = p ushr 32
            p = a1 * b2; c3 += p and M; c4 += p ushr 32
            p = a2 * b1; c3 += p and M; c4 += p ushr 32
            p = a3 * b0; c3 += p and M; c4 += p ushr 32
            p = a1 * b3; c4 += p and M; var c5 = p ushr 32
            p = a2 * b2; c4 += p and M; c5 += p ushr 32
            p = a3 * b1; c4 += p and M; c5 += p ushr 32
            p = a2 * b3; c5 += p and M; var c6 = p ushr 32
            p = a3 * b2; c5 += p and M; c6 += p ushr 32
            p = a3 * b3; c6 += p and M; var c7 = p ushr 32

            c1 += c0 ushr 32; c0 = c0 and M
            c2 += c1 ushr 32; c1 = c1 and M
            c3 += c2 ushr 32; c2 = c2 and M
            c4 += c3 ushr 32; c3 = c3 and M
            c5 += c4 ushr 32; c4 = c4 and M
            c6 += c5 ushr 32; c5 = c5 and M
            c7 += c6 ushr 32; c6 = c6 and M

            // Solinas 约减：2^128 ≡ 2·2^96 + 1 (mod p)，从高位依次折下
            c6 += c7 shl 1; c3 += c7
            c5 += c6 shl 1; c2 += c6
            c4 += c5 shl 1; c1 += c5
            c3 += c4 shl 1; c0 += c4

            c1 += c0 ushr 32; c0 = c0 and M
            c2 += c1 ushr 32; c1 = c1 and M
            c3 += c2 ushr 32; c2 = c2 and M
            var k = c3 ushr 32; c3 = c3 and M
            while (k != 0L) {
                c0 += k
                c1 += c0 ushr 32; c0 = c0 and M
                c2 += c1 ushr 32; c1 = c1 and M
                c3 += (c2 ushr 32) + (k shl 1); c2 = c2 and M
                k = c3 ushr 32; c3 = c3 and M
            }
            reduceFinal(dst, c0, c1, c2, c3)
        }

        fun sqr(dst: Int, oa: Int) = mul(dst, oa, oa)

        /** Jacobian 倍点（a = −3），原地写回 [pt]（占 12 个 Long）；返回 false 表示结果为无穷远点。 */
        fun doubleInPlace(pt: Int, active: Boolean): Boolean {
            if (!active || isZero(pt + 4)) return false
            val x1 = pt; val y1 = pt + 4; val z1 = pt + 8
            val t0 = 24; val t1 = 28; val t2 = 32; val t3 = 36; val t4 = 40; val t5 = 44
            // z1² -> t0
            sqr(t0, z1)
            // m = 3·(x1 − z1²)·(x1 + z1²) -> t1
            sub(t2, x1, t0)
            add(t3, x1, t0)
            mul(t4, t2, t3)
            add(t1, t4, t4)
            add(t1, t1, t4)
            // y1² -> t2, s = 4·x1·y1² -> t3
            sqr(t2, y1)
            mul(t4, x1, t2)
            add(t3, t4, t4)
            add(t3, t3, t3)
            // z3 = 2·y1·z1 -> z1（必须在改写 y1 之前算）
            mul(t4, y1, z1)
            add(z1, t4, t4)
            if (isZero(z1)) return false
            // x3 = m² − 2·s -> x1
            sqr(t4, t1)
            sub(t4, t4, t3)
            sub(x1, t4, t3)
            // y3 = m·(s − x3) − 8·y1⁴ -> y1
            sub(t4, t3, x1)
            mul(t5, t1, t4)
            sqr(t4, t2)
            add(t4, t4, t4)
            add(t4, t4, t4)
            add(t4, t4, t4)
            sub(y1, t5, t4)
            return true
        }

        /** 混合加：Jacobian [pt] + 仿射点 [q]，原地写回 [pt]；返回 false 表示无穷远点。 */
        fun addMixedInPlace(pt: Int, active: Boolean, q: Affine): Boolean {
            if (!active) {
                loadAffine(pt, q)
                return true
            }
            val x1 = pt; val y1 = pt + 4; val z1 = pt + 8
            val qx = 24; val qy = 28
            val v = q.v
            b[qx] = v[0]; b[qx + 1] = v[1]; b[qx + 2] = v[2]; b[qx + 3] = v[3]
            b[qy] = v[4]; b[qy + 1] = v[5]; b[qy + 2] = v[6]; b[qy + 3] = v[7]
            val z1Sq = 32; val u2 = 36; val s2 = 40; val h = 44; val r = 48
            val hSq = 52; val hCu = 56; val u1hSq = 60; val t0 = 64; val t1 = 68

            sqr(z1Sq, z1)
            mul(u2, qx, z1Sq)
            mul(t0, z1Sq, z1)
            mul(s2, qy, t0)
            sub(h, u2, x1)
            sub(r, s2, y1)
            if (isZero(h)) {
                return if (isZero(r)) doubleInPlace(pt, true) else false
            }
            sqr(hSq, h)
            mul(hCu, hSq, h)
            mul(u1hSq, x1, hSq)
            // x3 = r² − h³ − 2·u1hSq
            sqr(t0, r)
            sub(t0, t0, hCu)
            sub(t0, t0, u1hSq)
            sub(x1, t0, u1hSq)
            // y3 = r·(u1hSq − x3) − y1·h³
            sub(t0, u1hSq, x1)
            mul(t1, r, t0)
            mul(t0, y1, hCu)
            sub(y1, t1, t0)
            // z3 = z1·h
            mul(z1, z1, h)
            return !isZero(z1)
        }

        /** 两个 Jacobian 点相加：[p1] + [p2] -> 写回 [dst]（可与 [p1] 相同）。 */
        fun addJacobian(dst: Int, p1: Int, a1: Boolean, p2: Int, a2: Boolean): Boolean {
            if (!a1) {
                if (!a2) return false
                if (dst != p2) {
                    copy(dst, p2); copy(dst + 4, p2 + 4); copy(dst + 8, p2 + 8)
                }
                return true
            }
            if (!a2) {
                if (dst != p1) {
                    copy(dst, p1); copy(dst + 4, p1 + 4); copy(dst + 8, p1 + 8)
                }
                return true
            }
            val z1Sq = 24; val z2Sq = 28; val u1 = 32; val u2 = 36
            val s1 = 40; val s2 = 44; val h = 48; val r = 52
            val hSq = 56; val hCu = 60; val u1hSq = 64; val t0 = 68

            sqr(z1Sq, p1 + 8)
            sqr(z2Sq, p2 + 8)
            mul(u1, p1, z2Sq)
            mul(u2, p2, z1Sq)
            mul(t0, z2Sq, p2 + 8); mul(s1, p1 + 4, t0)
            mul(t0, z1Sq, p1 + 8); mul(s2, p2 + 4, t0)
            sub(h, u2, u1)
            sub(r, s2, s1)
            if (isZero(h)) {
                if (!isZero(r)) return false
                if (dst != p1) {
                    copy(dst, p1); copy(dst + 4, p1 + 4); copy(dst + 8, p1 + 8)
                }
                return doubleInPlace(dst, true)
            }
            sqr(hSq, h)
            mul(hCu, hSq, h)
            mul(u1hSq, u1, hSq)
            // z3 = z1·z2·h（须在覆写 dst+8 之前计算）
            mul(t0, p1 + 8, p2 + 8)
            mul(dst + 8, t0, h)
            // x3 = r² − h³ − 2·u1hSq
            sqr(t0, r)
            sub(t0, t0, hCu)
            sub(t0, t0, u1hSq)
            sub(dst, t0, u1hSq)
            // y3 = r·(u1hSq − x3) − s1·h³
            sub(t0, u1hSq, dst)
            mul(hSq, r, t0)
            mul(t0, s1, hCu)
            sub(dst + 4, hSq, t0)
            return !isZero(dst + 8)
        }

        /** 标量乘 k·[q] 写入 [dst]（占 12 个 Long），返回是否为有限点。 */
        fun scalarMul(dst: Int, q: Affine, k0: Long, k1: Long, k2: Long, k3: Long): Boolean {
            val topLimb: Int
            val topVal: Long
            when {
                k3 != 0L -> { topLimb = 3; topVal = k3 }
                k2 != 0L -> { topLimb = 2; topVal = k2 }
                k1 != 0L -> { topLimb = 1; topVal = k1 }
                k0 != 0L -> { topLimb = 0; topVal = k0 }
                else -> return false
            }
            val startBit = 31 - Integer.numberOfLeadingZeros(topVal.toInt())
            var active = false
            for (limb in topLimb downTo 0) {
                val w = when (limb) {
                    3 -> k3
                    2 -> k2
                    1 -> k1
                    else -> k0
                }
                val hi = if (limb == topLimb) startBit else 31
                for (bit in hi downTo 0) {
                    active = doubleInPlace(dst, active)
                    if (((w ushr bit) and 1L) != 0L) active = addMixedInPlace(dst, active, q)
                }
            }
            return active
        }

        /** 固定基点 4 切片标量乘：32 次倍点 + 最多 32 次混合加。 */
        fun scalarMulComb(dst: Int, comb: Comb, k0: Long, k1: Long, k2: Long, k3: Long): Boolean {
            val orAll = k0 or k1 or k2 or k3
            if (orAll == 0L) return false
            val table = comb.table
            val startBit = 31 - Integer.numberOfLeadingZeros(orAll.toInt())
            var active = false
            for (bit in startBit downTo 0) {
                active = doubleInPlace(dst, active)
                val mask = (((k0 ushr bit) and 1L).toInt()) or
                    ((((k1 ushr bit) and 1L).toInt()) shl 1) or
                    ((((k2 ushr bit) and 1L).toInt()) shl 2) or
                    ((((k3 ushr bit) and 1L).toInt()) shl 3)
                if (mask != 0) {
                    val pt = table[mask]
                    if (pt != null) active = addMixedInPlace(dst, active, pt)
                }
            }
            return active
        }

        /** 在 secp128r1 域上检验 y² ≡ x³ − 3x + b (mod p)，零 BigInteger 运算。 */
        fun isOnCurve(q: Affine): Boolean {
            val v = q.v
            // 先检验 x, y < p
            if (isGeP(v[0], v[1], v[2], v[3]) || isGeP(v[4], v[5], v[6], v[7])) return false
            val x = 24; val y = 28; val lhs = 32; val x2 = 36; val rhs = 40; val t = 44; val bOff = 48
            for (i in 0 until 4) {
                b[x + i] = v[i]
                b[y + i] = v[4 + i]
                b[bOff + i] = B_LIMBS[i]
            }
            sqr(lhs, y)
            sqr(x2, x)
            mul(rhs, x2, x)
            // − 3x
            add(t, x, x)
            add(t, t, x)
            sub(rhs, rhs, t)
            add(rhs, rhs, bOff)
            return b[lhs] == b[rhs] && b[lhs + 1] == b[rhs + 1] && b[lhs + 2] == b[rhs + 2] && b[lhs + 3] == b[rhs + 3]
        }

        /** 验证 Jacobian 点 [pt] 满足 X ≡ r·Z² (mod p)（secp128r1 上 n > p，故仅当 r < p 才可能相等）。 */
        fun matchesX(pt: Int, active: Boolean, rLimbs: LongArray): Boolean {
            if (!active || isZero(pt + 8)) return false
            val zSq = 24; val rOff = 28; val rhs = 32
            b[rOff] = rLimbs[0]; b[rOff + 1] = rLimbs[1]; b[rOff + 2] = rLimbs[2]; b[rOff + 3] = rLimbs[3]
            sqr(zSq, pt + 8)
            mul(rhs, rOff, zSq)
            return b[pt] == b[rhs] && b[pt + 1] == b[rhs + 1] && b[pt + 2] == b[rhs + 2] && b[pt + 3] == b[rhs + 3]
        }
    }

    private fun isGeP(c0: Long, c1: Long, c2: Long, c3: Long): Boolean =
        c3 >= P_TOP || (c3 == P3 && c2 == M && c1 == M && c0 == M)

    private val B_LIMBS = longArrayOf(0x2CEE5ED3L, 0xD824993CL, 0x1079F43DL, 0xE87579C1L)

    fun toLimbs(x: BigInteger): LongArray {
        val out = LongArray(4)
        out[0] = x.toLong() and M
        out[1] = x.shiftRight(32).toLong() and M
        out[2] = x.shiftRight(64).toLong() and M
        out[3] = x.shiftRight(96).toLong() and M
        return out
    }

    fun toAffine(p: EcPoint): Affine {
        val v = LongArray(8)
        val xl = toLimbs(p.x)
        val yl = toLimbs(p.y)
        for (i in 0 until 4) {
            v[i] = xl[i]
            v[4 + i] = yl[i]
        }
        return Affine(v)
    }

    internal val gComb: Comb by lazy { Comb(SECP128R1.g) }

    fun verify(qx: BigInteger, qy: BigInteger, e: BigInteger, r: BigInteger, s: BigInteger): Boolean {
        val n = SECP128R1.n
        if (r.signum() <= 0 || r >= n || s.signum() <= 0 || s >= n) return false
        if (r >= SECP128R1.p || qx.signum() < 0 || qy.signum() < 0 || qx.bitLength() > 128 || qy.bitLength() > 128) return false
        val qAff = toAffine(EcPoint(qx, qy))
        val ws = Workspace()
        if (!ws.isOnCurve(qAff)) return false
        val w = s.modInverse(n)
        val u1 = e.mod(n).multiply(w).mod(n)
        val u2 = r.multiply(w).mod(n)
        val u1l = toLimbs(u1)
        val u2l = toLimbs(u2)
        val gOk = ws.scalarMulComb(12, gComb, u1l[0], u1l[1], u1l[2], u1l[3])
        val qOk = ws.scalarMul(0, qAff, u2l[0], u2l[1], u2l[2], u2l[3])
        val sumOk = ws.addJacobian(0, 0, qOk, 12, gOk)
        return ws.matchesX(0, sumOk, toLimbs(r))
    }
}

/** 仿射坐标的点。 */
data class EcPoint(val x: BigInteger, val y: BigInteger)

/**
 * ECDSA 验签：e 是已经换成整数的消息（调用方决定要不要先哈希），(r, s) 是签名，Q = ([qx], [qy]) 是公钥。
 * 公钥不在曲线上、r 或 s 不在 [1, n − 1] 时直接判不通过。
 */
fun ecdsaVerify(curve: EcCurve, qx: BigInteger, qy: BigInteger, e: BigInteger, r: BigInteger, s: BigInteger): Boolean {
    if (curve === SECP128R1) return Secp128r1Field.verify(qx, qy, e, r, s)
    val n = curve.n
    if (r.signum() <= 0 || r >= n || s.signum() <= 0 || s >= n) return false
    val q = EcPoint(qx, qy)
    if (!curve.contains(q)) return false
    val w = s.modInverse(n)
    val u1 = e.mod(n).multiply(w).mod(n)
    val u2 = r.multiply(w).mod(n)
    val point = curve.multiplyTwoJacobian(curve.g, u1, q, u2)
    return curve.matchesAffineXModN(point, r)
}
