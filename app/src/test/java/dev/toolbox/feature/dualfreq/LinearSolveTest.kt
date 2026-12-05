package dev.toolbox.feature.dualfreq

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinearSolveTest {

    @Test
    fun `three by three with a known solution`() {
        val a = arrayOf(
            doubleArrayOf(2.0, 1.0, -1.0),
            doubleArrayOf(-3.0, -1.0, 2.0),
            doubleArrayOf(-2.0, 1.0, 2.0),
        )
        val b = doubleArrayOf(8.0, -11.0, -3.0)
        assertArrayEquals(doubleArrayOf(2.0, 3.0, -1.0), solve(a, b), 1e-12)
    }

    @Test
    fun `a zero leading entry needs a row swap`() {
        val a = arrayOf(doubleArrayOf(0.0, 1.0), doubleArrayOf(1.0, 0.0))
        assertArrayEquals(doubleArrayOf(5.0, 4.0), solve(a, doubleArrayOf(4.0, 5.0)), 1e-12)
    }

    @Test
    fun `singular matrix gives null`() {
        val a = arrayOf(
            doubleArrayOf(1.0, 2.0, 3.0),
            doubleArrayOf(2.0, 4.0, 6.0),
            doubleArrayOf(1.0, 0.0, 1.0),
        )
        assertNull(solve(a, doubleArrayOf(1.0, 2.0, 3.0)))
    }

    @Test
    fun `least squares recovers a straight line`() {
        val xs = (0..9).map { it.toDouble() }
        val h = xs.map { doubleArrayOf(1.0, it) }
        val y = DoubleArray(xs.size) { 1.5 + 0.25 * xs[it] + if (it % 2 == 0) 0.01 else -0.01 }
        assertArrayEquals(doubleArrayOf(1.5, 0.25), leastSquares(h, y), 5e-3)
    }

    @Test
    fun `fewer equations than unknowns gives null`() {
        assertNull(leastSquares(listOf(doubleArrayOf(1.0, 2.0)), doubleArrayOf(1.0)))
    }
}
