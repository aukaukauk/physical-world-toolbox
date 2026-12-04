package dev.toolbox.core.nav

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun `every tool has its own route`() {
        val routes = ToolId.entries.map { Routes.toolRoute(it) }
        assertEquals(46, routes.size)
        assertEquals(routes.size, routes.toSet().size)
        routes.forEach { assertTrue(it, it.startsWith("tool/")) }
    }

    @Test
    fun `any sensor key round-trips through the route and stays URL safe`() {
        val keys = listOf(
            SourceKey.Builtin(DataSourceId.LIGHT),
            SourceKey.Sensor(65572, "spectral_als", "Xiaomi", wakeUp = false),
            SourceKey.Sensor(1, "BMI 260 / Accel 50% wake-up", "Bosch", wakeUp = true, ordinal = 2),
            SourceKey.Sensor(35, "未校准加速度计 #2", "", wakeUp = false),
            SourceKey.Sensor(0, "", "", wakeUp = false),
        )
        keys.forEach { key ->
            val route = Routes.dataSource(key)
            val arg = route.removePrefix("source/")
            assertTrue("$route", arg.all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' })
            assertEquals(key, Routes.parseSourceKey(arg))
        }
        // v0.0.1 的路由参数照样能解析
        assertEquals("source/LIGHT", Routes.dataSource(DataSourceId.LIGHT))
        assertEquals(DataSourceId.LIGHT, Routes.parseDataSource("LIGHT"))
        assertNull(Routes.parseDataSource(SourceKey.Sensor(1, "a", "b", false).encode()))
    }

    @Test
    fun `malformed source arguments are rejected without throwing`() {
        listOf(
            null, "", "NOPE", "s", "s-1-n-0-61", "s-x-n-0--", "s-1-q-0--", "s--1-n-0--", "s-1-n-0-6-",
            "s-1-n-0-zz-", "s-1-n--1--", "t-1-n-0--",
        ).forEach { assertNull("$it", Routes.parseSourceKey(it)) }
    }
}
