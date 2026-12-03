package dev.toolbox.core.nav

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoutesTest {

    @Test
    fun `category routes round-trip`() {
        Category.entries.forEach {
            val arg = Routes.category(it).removePrefix("category/")
            assertEquals(it, Routes.parseCategory(arg))
        }
        assertNull(Routes.parseCategory("NOPE"))
        assertNull(Routes.parseCategory(null))
    }

    @Test
    fun `data source routes round-trip`() {
        DataSourceId.entries.forEach {
            val arg = Routes.dataSource(it).removePrefix("source/")
            assertEquals(it, Routes.parseDataSource(arg))
        }
    }

    @Test
    fun `tool routes are distinct`() {
        val routes = ToolId.entries.mapNotNull { Routes.tool(it) }
        assertEquals(5, routes.size)
        assertEquals(routes.size, routes.toSet().size)
    }
}
