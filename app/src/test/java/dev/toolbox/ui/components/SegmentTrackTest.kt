package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentTrackTest {

    // 三格不等宽：首尾格比中间窄一点（外侧内边距 4 dp，内侧 2 dp）
    private val starts = floatArrayOf(10f, 120f, 230f)
    private val ends = floatArrayOf(108f, 228f, 330f)
    private val centers = FloatArray(3) { (starts[it] + ends[it]) / 2f }

    @Test
    fun lerpLandsExactlyOnEachCell() {
        for (i in 0..2) {
            assertEquals(starts[i], SegmentTrack.lerpAt(starts, i.toFloat()), 0f)
            assertEquals(ends[i], SegmentTrack.lerpAt(ends, i.toFloat()), 0f)
        }
    }

    @Test
    fun lerpBetweenCellsChangesWidthToo() {
        val l = SegmentTrack.lerpAt(starts, 0.5f)
        val r = SegmentTrack.lerpAt(ends, 0.5f)
        assertEquals(65f, l, 1e-4f)
        assertEquals(168f, r, 1e-4f)
        // 宽度在两格宽度之间
        assertEquals(103f, r - l, 1e-4f)
    }

    @Test
    fun lerpStopsAtTheEndsWhenTheSpringOvershoots() {
        assertEquals(starts[0], SegmentTrack.lerpAt(starts, -0.05f), 0f)
        assertEquals(ends[2], SegmentTrack.lerpAt(ends, 2.04f), 0f)
    }

    @Test
    fun lerpOfEmptyOrSingle() {
        assertEquals(0f, SegmentTrack.lerpAt(FloatArray(0), 1f), 0f)
        assertEquals(5f, SegmentTrack.lerpAt(floatArrayOf(5f), 0.7f), 0f)
    }

    @Test
    fun positionIsTheInverseOfLerp() {
        for (p in listOf(0f, 0.25f, 0.5f, 1f, 1.3f, 2f)) {
            assertEquals(p, SegmentTrack.positionAt(SegmentTrack.lerpAt(centers, p), centers), 1e-4f)
        }
    }

    @Test
    fun positionClampsOutsideTheFirstAndLastCentre() {
        assertEquals(0f, SegmentTrack.positionAt(-100f, centers), 0f)
        assertEquals(2f, SegmentTrack.positionAt(1000f, centers), 0f)
    }

    @Test
    fun positionWorksRightToLeft() {
        val rtl = centers.reversedArray()
        assertEquals(0f, SegmentTrack.positionAt(rtl[0] + 5f, rtl), 0f)
        assertEquals(0.5f, SegmentTrack.positionAt((rtl[0] + rtl[1]) / 2f, rtl), 1e-4f)
        assertEquals(2f, SegmentTrack.positionAt(0f, rtl), 0f)
    }

    @Test
    fun pitchIsTheDistanceBetweenNeighbouringCentres() {
        assertEquals(centers[1] - centers[0], SegmentTrack.pitchAt(0.3f, centers), 1e-4f)
        assertEquals(centers[2] - centers[1], SegmentTrack.pitchAt(1.7f, centers), 1e-4f)
        assertEquals(centers[2] - centers[1], SegmentTrack.pitchAt(2f, centers), 1e-4f)
        assertEquals(1f, SegmentTrack.pitchAt(0f, floatArrayOf(4f)), 0f)
    }

    @Test
    fun coverageIsOneOnTheCellAndZeroOneCellAway() {
        assertEquals(1f, SegmentTrack.coverage(1f, 1), 0f)
        assertEquals(0f, SegmentTrack.coverage(1f, 0), 0f)
        assertEquals(0f, SegmentTrack.coverage(1f, 2), 0f)
        assertEquals(0.5f, SegmentTrack.coverage(1.5f, 1), 1e-6f)
        assertEquals(0.5f, SegmentTrack.coverage(1.5f, 2), 1e-6f)
        assertEquals(0f, SegmentTrack.coverage(3.5f, 0), 0f)
    }

    @Test
    fun nearestEnabledSkipsDisabledCells() {
        assertEquals(1, SegmentTrack.nearestEnabled(1.2f, 4, emptySet()))
        assertEquals(2, SegmentTrack.nearestEnabled(1.2f, 4, setOf(1)))
        assertEquals(0, SegmentTrack.nearestEnabled(0.9f, 4, setOf(1)))
        // 一样近取编号小的
        assertEquals(0, SegmentTrack.nearestEnabled(1f, 3, setOf(1)))
        assertEquals(-1, SegmentTrack.nearestEnabled(0f, 2, setOf(0, 1)))
    }

    @Test
    fun settleWithoutVelocityGoesToTheNearestCell() {
        assertEquals(0, SegmentTrack.settleIndex(0.4f, 0f, 3, emptySet(), 0))
        assertEquals(1, SegmentTrack.settleIndex(0.6f, 0f, 3, emptySet(), 0))
        assertEquals(2, SegmentTrack.settleIndex(1.6f, 0f, 3, emptySet(), 0))
    }

    @Test
    fun aFlickCarriesItToTheNextCell() {
        // 只拖了 0.3 格，但甩得快：往前推 0.1 s × 4 格/s = 0.4 格
        assertEquals(1, SegmentTrack.settleIndex(0.3f, 4f, 3, emptySet(), 0))
        // 往回甩
        assertEquals(0, SegmentTrack.settleIndex(0.7f, -4f, 3, emptySet(), 0))
        // 甩得再快也停在最后一格
        assertEquals(2, SegmentTrack.settleIndex(1.5f, 100f, 3, emptySet(), 0))
    }

    @Test
    fun settleNeverLandsOnADisabledCell() {
        assertEquals(2, SegmentTrack.settleIndex(1.1f, 0f, 3, setOf(1), 0))
        assertEquals(0, SegmentTrack.settleIndex(0.9f, 0f, 3, setOf(1), 0))
        assertEquals(0, SegmentTrack.settleIndex(1.5f, 0f, 2, setOf(1), 0))
    }

    @Test
    fun settleFallsBackWhenNothingIsSelectable() {
        assertEquals(1, SegmentTrack.settleIndex(0.2f, 0f, 2, setOf(0, 1), 1))
        assertEquals(3, SegmentTrack.settleIndex(0.2f, 0f, 0, emptySet(), 3))
    }

    @Test
    fun dragNeedsAnotherSelectableCell() {
        assertTrue(SegmentTrack.canDrag(2, 0, emptySet()))
        assertTrue(SegmentTrack.canDrag(3, 0, setOf(1)))
        // 录制中别的格都锁住了：不接管拖动
        assertFalse(SegmentTrack.canDrag(2, 0, setOf(1)))
        assertFalse(SegmentTrack.canDrag(3, 1, setOf(0, 2)))
        // 只有一格、没有选中项
        assertFalse(SegmentTrack.canDrag(1, 0, emptySet()))
        assertFalse(SegmentTrack.canDrag(3, -1, emptySet()))
    }
}
