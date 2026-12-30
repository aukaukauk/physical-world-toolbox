package dev.toolbox.feature.home

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeLiveTest {
    private val tiles = LiveTile.entries

    @Test
    fun `readings that have not come back yet keep their last value`() {
        val last = HomeLive(tiles = mapOf(tiles[0] to 1f, tiles[1] to 2f))
        // 先回来的那个用新的，另一个还留着旧的
        assertEquals(mapOf(tiles[0] to 5f, tiles[1] to 2f), HomeLive(tiles = mapOf(tiles[0] to 5f)).over(last).tiles)
        assertEquals(last.tiles, HomeLive().over(last).tiles)
        assertEquals(mapOf(tiles[0] to 5f), HomeLive(tiles = mapOf(tiles[0] to 5f)).over(HomeLive()).tiles)
    }
}
