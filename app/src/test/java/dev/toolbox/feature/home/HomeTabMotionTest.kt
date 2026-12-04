package dev.toolbox.feature.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeTabMotionTest {

    @Test
    fun headerStaysWhenBothSegmentTabsAreAtTop() {
        assertTrue(HomeTabMotion.headerStill(listOf(HomeTab.TOOLS, HomeTab.SOURCES, HomeTab.SOURCES)) { true })
    }

    @Test
    fun headerMovesWhenEitherListIsScrolled() {
        val tabs = listOf(HomeTab.TOOLS, HomeTab.SOURCES, HomeTab.TOOLS)
        assertFalse(HomeTabMotion.headerStill(tabs) { it != HomeTab.TOOLS })
        assertFalse(HomeTabMotion.headerStill(tabs) { it != HomeTab.SOURCES })
    }

    @Test
    fun headerMovesWhenRecordsIsInvolved() {
        // 「记录」没有分段、标题也不一样：两边的标题区不一样，要跟着正文换
        assertFalse(HomeTabMotion.headerStill(listOf(HomeTab.TOOLS, HomeTab.RECORDS, HomeTab.TOOLS)) { true })
        assertFalse(HomeTabMotion.headerStill(listOf(HomeTab.RECORDS, HomeTab.SOURCES, HomeTab.SOURCES)) { true })
    }

    @Test
    fun noTransitionKeepsHeaderStillOnlyAtTop() {
        assertTrue(HomeTabMotion.headerStill(listOf(HomeTab.TOOLS)) { true })
        assertFalse(HomeTabMotion.headerStill(listOf(HomeTab.TOOLS)) { false })
    }

    @Test
    fun newSegmentStartsOnThePreviousTab() {
        assertEquals(0, HomeTabMotion.initialSegment(from = HomeTab.TOOLS, shown = HomeTab.SOURCES))
        assertEquals(1, HomeTabMotion.initialSegment(from = HomeTab.SOURCES, shown = HomeTab.TOOLS))
    }

    @Test
    fun newSegmentFromRecordsStartsOnItsOwnTab() {
        assertEquals(0, HomeTabMotion.initialSegment(from = HomeTab.RECORDS, shown = HomeTab.TOOLS))
        assertEquals(1, HomeTabMotion.initialSegment(from = HomeTab.RECORDS, shown = HomeTab.SOURCES))
    }

    @Test
    fun firstShownSegmentIsItsOwnTab() {
        assertEquals(1, HomeTabMotion.initialSegment(from = HomeTab.SOURCES, shown = HomeTab.SOURCES))
    }
}
