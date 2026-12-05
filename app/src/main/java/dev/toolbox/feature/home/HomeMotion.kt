package dev.toolbox.feature.home

internal object HomeTabMotion {
    /** 切换中涉及的列表都在顶部且标题相同时，两份标题重叠在原位。 */
    fun headerStill(tabs: Collection<HomeTab>, atTop: (HomeTab) -> Boolean): Boolean =
        tabs.all { it.titleRes == tabs.first().titleRes && atTop(it) }
}
