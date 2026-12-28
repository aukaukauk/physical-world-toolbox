package dev.toolbox.feature.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeTabMotionTest {

    @Test
    fun headerMovesBetweenTabs() {
        // 只有「工具」有那一行搜索入口，标题也各不一样：换页签时标题跟着正文换
        for (other in listOf(HomeTab.SOURCES, HomeTab.RECORDS)) {
            assertFalse(HomeTabMotion.headerStill(listOf(HomeTab.TOOLS, other, HomeTab.TOOLS)) { true })
        }
        assertFalse(HomeTabMotion.headerStill(listOf(HomeTab.RECORDS, HomeTab.SOURCES, HomeTab.SOURCES)) { true })
    }

    @Test
    fun noTransitionKeepsHeaderStillOnlyAtTop() {
        assertTrue(HomeTabMotion.headerStill(listOf(HomeTab.TOOLS)) { true })
        assertFalse(HomeTabMotion.headerStill(listOf(HomeTab.TOOLS)) { false })
    }
}
