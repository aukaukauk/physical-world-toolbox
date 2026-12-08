package dev.toolbox.feature.home

/** 首页切换页签时的几条判断（纯函数，有单元测试）。 */
internal object HomeTabMotion {
    /**
     * 标题和搜索入口要不要原地不动（不跟着正文淡出淡入）。[tabs] 是这次过渡涉及的页签（切换前、切换后、这一份内容的），
     * 它们的标题区一样（都是标题加一行搜索入口）、列表都停在最顶上时，新旧两份完全叠在一起，原地不动看不出换过；
     * 否则（换到标题区不一样的「记录」、某个列表滚下去了）让它们跟正文一起换，不在新内容上留一个旧标题。
     */
    fun headerStill(tabs: Collection<HomeTab>, atTop: (HomeTab) -> Boolean): Boolean =
        tabs.all { it.showsSearchBar && atTop(it) }
}
