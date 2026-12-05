package dev.toolbox.core.nfc

import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EcMathTest {
    private val curve = SECP128R1

    // 自造的一把密钥签的已知答案，另用 OpenSSL 交叉验过。
    private val qx = BigInteger("1BB9273D32CFCD5BB09750DD50AF91B3", 16)
    private val qy = BigInteger("CBC8EC11842ECA82183475B8454441A5", 16)
    private val message = BigInteger("04518DFAA96180", 16)
    private val r = BigInteger("08A80A972D22007A04CDBD9F09A2BE1A", 16)
    private val s = BigInteger("BFEED0CA95D0966BDEA63B70CAFA70E4", 16)

    @Test
    fun `base point is on the curve`() {
        assertTrue(curve.contains(curve.g))
        assertFalse(curve.contains(EcPoint(curve.gx, curve.gy.add(BigInteger.ONE))))
    }

    @Test
    fun `order times the base point is the point at infinity`() {
        assertNull(curve.multiply(curve.g, curve.n))
        assertEquals(curve.g, curve.multiply(curve.g, curve.n.add(BigInteger.ONE)))
    }

    @Test
    fun `doubling matches adding a point to itself`() {
        val twice = curve.multiply(curve.g, BigInteger.TWO)
        assertEquals(curve.add(curve.g, curve.g), twice)
        assertTrue(curve.contains(twice))
        assertEquals(curve.add(twice, curve.g), curve.multiply(curve.g, BigInteger.valueOf(3)))
    }

    @Test
    fun `point plus its negation is infinity`() {
        val negated = EcPoint(curve.gx, curve.p.subtract(curve.gy))
        assertNull(curve.add(curve.g, negated))
        assertEquals(curve.g, curve.add(curve.g, null))
        assertNull(curve.multiply(curve.g, BigInteger.ZERO))
    }

    @Test
    fun `known signature verifies`() {
        assertTrue(ecdsaVerify(curve, qx, qy, message, r, s))
    }

    @Test
    fun `changed message does not verify`() {
        assertFalse(ecdsaVerify(curve, qx, qy, BigInteger("04518DFAA96181", 16), r, s))
    }

    @Test
    fun `r or s out of range does not verify`() {
        assertFalse(ecdsaVerify(curve, qx, qy, message, BigInteger.ZERO, s))
        assertFalse(ecdsaVerify(curve, qx, qy, message, r, BigInteger.ZERO))
        assertFalse(ecdsaVerify(curve, qx, qy, message, curve.n, s))
        assertFalse(ecdsaVerify(curve, qx, qy, message, r, curve.n))
    }

    @Test
    fun `public key off the curve does not verify`() {
        assertFalse(ecdsaVerify(curve, qx, qy.add(BigInteger.ONE), message, r, s))
    }
}
