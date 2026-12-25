package dev.toolbox.feature.altitude

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferenceTest {

    private val day = 86_400_000L

    @Test
    fun `high winter pressure reads far below sea level until calibrated`() {
        // 二十几米高的地方，海平面气压 1028 hPa：按标准大气会显示成 −102 m
        assertEquals(-102.3, BaroMath.altitude(1025.6)!!, 0.1)
        val qnh = BaroMath.seaLevelPressure(1025.6, 22.0)!!
        assertEquals(1028.3, qnh, 0.1)
        assertEquals(22.0, BaroMath.altitude(1025.6, qnh)!!, 1e-6)
    }

    @Test
    fun `a calibration gets worse with time`() {
        val reference = Reference(1028.0, ReferenceKind.GNSS, 22.0, 5f, setAtMillis = day)
        assertEquals(5.0, reference.errorMeters(day), 1e-9)
        assertEquals(35.4, reference.errorMeters(2 * day), 0.1)
        assertFalse(reference.isOutdated(4 * day))
        assertTrue(reference.isOutdated(10 * day))
        // 时钟被往回拨：不当成负的时间
        assertEquals(5.0, reference.errorMeters(0), 1e-9)
    }

    @Test
    fun `the standard atmosphere is the worst reference and never outdated`() {
        assertEquals(Reference.STANDARD_ERROR_METERS, Reference().errorMeters(day), 0.0)
        assertFalse(Reference().isOutdated(100 * day))
        assertTrue(Reference(1020.0, ReferenceKind.KNOWN_ALTITUDE, 4.0).errorMeters(day) < 2)
    }

    @Test
    fun `satellite fixes need a few samples and survive an outlier`() {
        val estimator = GnssReferenceEstimator()
        repeat(4) { assertNull(estimator.add(1025.6, 22.0, 6f)) }
        val (qnh, accuracy) = estimator.add(1025.6, 300.0, 6f)!!
        assertEquals(1028.3, qnh, 0.1)
        assertEquals(6f, accuracy, 0f)
    }

    @Test
    fun `better fixes replace poor ones`() {
        val estimator = GnssReferenceEstimator()
        repeat(10) { estimator.add(1025.6, 80.0, 40f) }
        // 好的定位还不够 5 次：不拿差的凑数
        repeat(4) { assertNull(estimator.add(1025.6, 22.0, 5f)) }
        val (qnh, accuracy) = estimator.add(1025.6, 22.0, 5f)!!
        assertEquals(1028.3, qnh, 0.1)
        assertEquals(5f, accuracy, 0f)
        assertFalse(estimator.isDone)
        repeat(20) { estimator.add(1025.6, 22.0, 5f) }
        assertTrue(estimator.isDone)
    }

    @Test
    fun `fixes without a usable accuracy are ignored`() {
        val estimator = GnssReferenceEstimator()
        repeat(10) {
            assertNull(estimator.add(1025.6, 22.0, null))
            assertNull(estimator.add(1025.6, 22.0, 80f))
            assertNull(estimator.add(1025.6, 5_000.0, 5f))
        }
        assertFalse(estimator.isDone)
    }

    @Test
    fun `climbing while calibrating gives the same reference`() {
        val estimator = GnssReferenceEstimator()
        var result: Pair<Double, Float>? = null
        for (h in 0..60 step 3) {
            // 从海平面 1028.3 hPa 往上走
            val p = 1028.3 * Math.pow(1 - h / 44330.77, 1 / 0.190263)
            result = estimator.add(p, h.toDouble(), 6f)
        }
        assertEquals(1028.3, result!!.first, 0.01)
    }
}
