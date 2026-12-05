package dev.toolbox.feature.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeTabMotionTest {

    @Test
    fun headerStaysWhenBothToolboxTabsAreAtTop() {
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
        // 「记录」的标题不同，跟着正文换
        assertFalse(HomeTabMotion.headerStill(listOf(HomeTab.TOOLS, HomeTab.RECORDS, HomeTab.TOOLS)) { true })
        assertFalse(HomeTabMotion.headerStill(listOf(HomeTab.RECORDS, HomeTab.SOURCES, HomeTab.SOURCES)) { true })
    }

    @Test
    fun noTransitionKeepsHeaderStillOnlyAtTop() {
        assertTrue(HomeTabMotion.headerStill(listOf(HomeTab.TOOLS)) { true })
        assertFalse(HomeTabMotion.headerStill(listOf(HomeTab.TOOLS)) { false })
    }
}
