package dev.toolbox.core.nav

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

/** 页面的转场键要和卡片上用 [Routes] 拼出来的路由一字不差，否则容器变换对不上。 */
class PageKeyTest {

    @Test
    fun `filled route patterns equal the routes cards navigate to`() {
        Category.entries.forEach { c ->
            val key = fillRoute(Routes.CATEGORY) { name -> if (name == Routes.ARG_CATEGORY) c.name else null }
            assertEquals(Routes.category(c), key)
        }
        DataSourceId.entries.map { SourceKey.Builtin(it) }.forEach { source ->
            val key = fillRoute(Routes.DATA_SOURCE) { name -> if (name == Routes.ARG_SOURCE) source.encode() else null }
            assertEquals(Routes.dataSource(source), key)
        }
    }

    @Test
    fun `routes without arguments are their own key`() {
        assertEquals(Routes.LEVEL, fillRoute(Routes.LEVEL) { null })
        assertEquals(Routes.HOME, fillRoute(Routes.HOME) { null })
    }

    @Test
    fun `a missing argument is left as the placeholder`() {
        assertEquals(Routes.CATEGORY, fillRoute(Routes.CATEGORY) { null })
    }
}
