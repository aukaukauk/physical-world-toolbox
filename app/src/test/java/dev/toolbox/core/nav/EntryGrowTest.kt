package dev.toolbox.core.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryGrowTest {

    @Test
    fun `从按钮的高度算起，长到整屏是 1`() {
        assertEquals(0f, EntryGrow.openness(180f, 180f, 2400f), 0f)
        assertEquals(1f, EntryGrow.openness(2400f, 180f, 2400f), 0f)
        assertEquals(0.5f, EntryGrow.openness(1290f, 180f, 2400f), 1e-4f)
    }

    @Test
    fun `还不知道按钮和屏幕多大时当作已经铺满`() {
        assertEquals(1f, EntryGrow.openness(0f, 0f, 0f), 0f)
    }

    @Test
    fun `首页露出来之前底色已经铺满`() {
        for (i in 0..100) {
            val open = i / 100f
            if (EntryGrow.cover(open) < 1f) assertEquals(1f, EntryGrow.opacity(open), 0f)
        }
        assertEquals(0f, EntryGrow.opacity(0f), 0f)
    }

    @Test
    fun `底色只减不增，铺满屏幕之前退完`() {
        val covers = (0..100).map { EntryGrow.cover(it / 100f) }
        assertTrue(covers.zipWithNext().all { (a, b) -> b <= a })
        assertEquals(0f, EntryGrow.cover(0.5f), 0f)
    }
}
