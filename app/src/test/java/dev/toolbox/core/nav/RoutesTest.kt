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
        assertEquals(87, routes.size)
        assertEquals(routes.size, routes.toSet().size)
        routes.forEach { assertTrue(it, it.startsWith("tool/")) }
    }

    @Test
    fun `record routes only accept store ids`() {
        assertEquals(
            "record/20261203-204501-123-1-0b8f6d2e-6c0a-4f5e-9d3c-1a2b3c4d5e6f",
            Routes.record("20261203-204501-123-1-0b8f6d2e-6c0a-4f5e-9d3c-1a2b3c4d5e6f"),
        )
        assertNull(Routes.record(""))
        assertNull(Routes.record("a/b"))
        assertNull(Routes.record("a?b=c"))
        assertNull(Routes.record("../x"))
    }

    @Test
    fun `gatt addresses round-trip through the route argument`() {
        assertEquals("AA:BB:0C:1D:2E:3F", Routes.parseGattAddress("AABB0C1D2E3F"))
        assertEquals("AA:BB:0C:1D:2E:3F", Routes.parseGattAddress("aabb0c1d2e3f"))
        assertNull(Routes.parseGattAddress("AABB0C1D2E3"))
        assertNull(Routes.parseGattAddress("AA:BB:0C:1D:2E:3F"))
        assertNull(Routes.parseGattAddress(null))
        // 不合法的地址不出路由；合法地址在 GATT 浏览器实现后是 tool/gatt/<12 位十六进制>
        assertNull(Routes.gattDevice("not-a-mac"))
        Routes.gattDevice("aa:bb:0c:1d:2e:3f")?.let { assertEquals("tool/gatt/AABB0C1D2E3F", it) }
    }

    @Test
    fun `ble finder addresses use the same route argument`() {
        // 不合法的地址不出路由；合法地址在蓝牙寻物实现后是 tool/ble_finder/<12 位十六进制>，反解析和 GATT 共用
        assertNull(Routes.bleFinderDevice("not-a-mac"))
        Routes.bleFinderDevice("aa:bb:0c:1d:2e:3f")?.let { assertEquals("tool/ble_finder/AABB0C1D2E3F", it) }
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
