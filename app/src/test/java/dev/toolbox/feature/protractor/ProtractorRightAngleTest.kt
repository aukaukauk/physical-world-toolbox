package dev.toolbox.feature.protractor

import dev.toolbox.ui.haptics.ArrivalDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProtractorRightAngleTest {

    @Test
    fun offsetFromNearestRightAngle() {
        assertEquals(0f, ProtractorMath.rightAngleOffset(90f)!!, 1e-4f)
        assertEquals(-0.5f, ProtractorMath.rightAngleOffset(89.5f)!!, 1e-4f)
        assertEquals(1f, ProtractorMath.rightAngleOffset(181f)!!, 1e-4f)
        assertEquals(-30f, ProtractorMath.rightAngleOffset(60f)!!, 1e-4f)
        assertEquals(0f, ProtractorMath.rightAngleOffset(0f)!!, 1e-4f)
        assertEquals(-0.2f, ProtractorMath.rightAngleOffset(359.8f)!!, 1e-3f)
        assertNull(ProtractorMath.rightAngleOffset(Float.POSITIVE_INFINITY))
    }

    @Test
    fun draggingThrough90And180TicksAtEach() {
        val d = ArrivalDetector(ArrivalDetector.DRAG_MIN_INTERVAL_NANOS, holdoffNanos = 0L, crossWindow = ProtractorMath.RIGHT_ANGLE_CROSS_WINDOW_DEGREES)
        val ms = 1_000_000L
        // 从 60° 一路拖到 200°，每 16 ms 走 3.7°（跳过了 90.0 和 180.0 本身）
        var angle = 60f
        var t = 0L
        val hits = mutableListOf<Float>()
        while (angle < 200f) {
            val offset = ProtractorMath.rightAngleOffset(angle)
            if (d.update(offset, ProtractorMath.RIGHT_ANGLE_ENTER_DEGREES, ProtractorMath.RIGHT_ANGLE_EXIT_DEGREES, t * ms)) hits += angle
            angle += 3.7f
            t += 16
        }
        assertEquals(2, hits.size)
    }
}
