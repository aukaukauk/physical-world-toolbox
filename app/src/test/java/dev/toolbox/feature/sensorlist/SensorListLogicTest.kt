package dev.toolbox.feature.sensorlist

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorKind
import dev.toolbox.core.source.SensorListing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorListLogicTest {

    private fun info(
        name: String,
        vendor: String,
        type: Int,
        mode: ReportingMode = ReportingMode.CONTINUOUS,
        minDelay: Int = 5_000,
        power: Float = 0.2f,
        wake: Boolean = false,
    ) = SensorHardwareInfo(name, vendor, 1, 10f, 0.01f, power, minDelay, mode, wake, 16_667, type, "")

    private fun raw(
        type: Int,
        name: String,
        vendor: String,
        wake: Boolean = false,
        default: Boolean = false,
        mode: ReportingMode = ReportingMode.CONTINUOUS,
        minDelay: Int = 5_000,
        power: Float = 0.2f,
        stringType: String = "android.sensor.t$type",
    ) = RawSensor(type, stringType, name, vendor, wake, mode, default, info(name, vendor, type, mode, minDelay, power, wake))

    /** 一台假手机：加速度计（唤醒、非唤醒两个版本）、光线（变化时）、陀螺仪、一个融合的旋转向量、两个厂商私有。 */
    private val raws = listOf(
        raw(1, "BMI Accelerometer", "Bosch", default = true, minDelay = 2_500, power = 0.15f),
        raw(1, "BMI Accelerometer Wakeup", "Bosch", wake = true, minDelay = 2_500, power = 0.15f),
        raw(5, "Light", "AMS", default = true, mode = ReportingMode.ON_CHANGE, minDelay = 0, power = 0.1f),
        raw(4, "BMI Gyroscope", "Bosch", default = true, minDelay = 5_000, power = 0.9f),
        raw(11, "Rotation Vector", "AOSP", default = true, minDelay = 10_000, power = 0f),
        raw(65_600, "pickup", "Qualcomm", mode = ReportingMode.ONE_SHOT, minDelay = -1, power = 0f, stringType = "qti.sensor.pickup"),
        raw(65_601, "amd", "", mode = ReportingMode.ON_CHANGE, minDelay = 0, power = 0f, stringType = "qti.sensor.amd"),
    )

    private val entries: List<SensorEntry> = SensorListing.build(raws)
    private val items = entries.mapIndexed { i, e -> SensorListItem(e, null, i) }

    private val noTitle: (SensorEntry) -> String? = { null }
    private val titles: (SensorEntry) -> String? = { e ->
        when (e.type) {
            1 -> "加速度计"
            5 -> "光线"
            4 -> "陀螺仪"
            11 -> "旋转矢量"
            else -> null
        }
    }

    private fun names(list: List<SensorListItem>) = list.map { it.entry.name }

    @Test
    fun `counts and merged wake-up variants`() {
        val c = SensorListLogic.counts(entries, raws.size)
        assertEquals(6, c.total)
        assertEquals(2, c.vendorPrivate)
        assertEquals(2, c.onChange)
        assertEquals(1, c.merged)
    }

    @Test
    fun `each entry maps back to its raw sensor`() {
        val keys = SensorListing.instanceKeys(raws)
        entries.forEach { e ->
            val i = SensorListLogic.rawIndexFor(e, raws, keys)!!
            assertEquals(e.type, raws[i].type)
        }
        // 加速度计是 Builtin 键，对到系统的默认实例（非唤醒的那个）
        val accel = entries.first { it.type == 1 }
        assertEquals(SourceKey.Builtin(DataSourceId.ACCELEROMETER), accel.key)
        assertEquals(0, SensorListLogic.rawIndexFor(accel, raws, keys))
        // 厂商私有按实例键
        val amd = entries.first { it.type == 65_601 }
        assertEquals(6, SensorListLogic.rawIndexFor(amd, raws, keys))
        // 对不上的
        val stray = amd.copy(key = SourceKey.Sensor(9, "nope", "", false))
        assertNull(SensorListLogic.rawIndexFor(stray, raws, keys))
    }

    @Test
    fun `filter matches every word across name, vendor, string type, title and type number`() {
        assertEquals(items, SensorListLogic.filter(items, "  ", noTitle))
        assertEquals(listOf("BMI Accelerometer", "BMI Gyroscope"), names(SensorListLogic.filter(items, "bosch", noTitle)))
        assertEquals(listOf("BMI Gyroscope"), names(SensorListLogic.filter(items, "BMI gyro", noTitle)))
        assertEquals(listOf("Light"), names(SensorListLogic.filter(items, "光线", titles)))
        assertEquals(emptyList<String>(), names(SensorListLogic.filter(items, "光线", noTitle)))
        // 清单里厂商私有的按字符串类型排：amd 在 pickup 前面
        assertEquals(listOf("amd", "pickup"), names(SensorListLogic.filter(items, "qti.sensor", noTitle)))
        assertEquals(listOf("amd"), names(SensorListLogic.filter(items, "65601", noTitle)))
        assertEquals(emptyList<String>(), names(SensorListLogic.filter(items, "bosch light", noTitle)))
    }

    @Test
    fun `default order is the inventory order`() {
        val shuffled = items.reversed()
        assertEquals(names(items), names(SensorListLogic.sort(shuffled, SensorSort.DEFAULT, noTitle)))
    }

    @Test
    fun `sort by name, rate and power`() {
        assertEquals(
            listOf("amd", "BMI Accelerometer", "BMI Gyroscope", "Light", "pickup", "Rotation Vector"),
            names(SensorListLogic.sort(items, SensorSort.NAME, noTitle)),
        )
        // 400 Hz、200 Hz、100 Hz，其余（变化时、一次性）没有采样率，保持原顺序排在后面
        val byRate = names(SensorListLogic.sort(items, SensorSort.RATE, noTitle))
        assertEquals(listOf("BMI Accelerometer", "BMI Gyroscope", "Rotation Vector"), byRate.take(3))
        assertEquals(names(items).filter { it !in byRate.take(3) }, byRate.drop(3))
        // 功耗填 0 的排在最后
        val byPower = names(SensorListLogic.sort(items, SensorSort.POWER, noTitle))
        assertEquals(listOf("BMI Gyroscope", "BMI Accelerometer", "Light"), byPower.take(3))
    }

    @Test
    fun `name sort falls back to the type title for nameless sensors`() {
        val nameless = items.first { it.entry.type == 4 }.let { it.copy(entry = it.entry.copy(name = "")) }
        val list = listOf(items.first { it.entry.type == 1 }, nameless)
        assertEquals("陀螺仪", SensorListLogic.displayName(nameless.entry, titles))
        assertEquals(listOf(1, 4), SensorListLogic.sort(list, SensorSort.NAME, titles).map { it.entry.type })
        assertEquals("android.sensor.t4", SensorListLogic.displayName(nameless.entry, noTitle))
    }

    @Test
    fun `group by kind in a fixed order without empty groups`() {
        val groups = SensorListLogic.group(items, SensorGrouping.KIND)
        assertEquals(
            listOf(SensorKind.HARDWARE, SensorKind.COMPOSITE, SensorKind.VENDOR),
            groups.map { (it.key as SensorGroupKey.Kind).kind },
        )
        // 组内保持清单顺序（首页数据源的顺序：加速度计、陀螺仪、…、光线）
        assertEquals(listOf("BMI Accelerometer", "BMI Gyroscope", "Light"), names(groups[0].items))
        assertEquals(listOf("Rotation Vector"), names(groups[1].items))
        assertTrue(SensorTypes[11]!!.composite)
    }

    @Test
    fun `group by vendor, biggest first, blank vendor last`() {
        val groups = SensorListLogic.group(items, SensorGrouping.VENDOR)
        assertEquals(
            listOf("Bosch", "AMS", "AOSP", "Qualcomm", ""),
            groups.map { (it.key as SensorGroupKey.Vendor).vendor },
        )
        assertEquals(2, groups[0].items.size)
    }

    @Test
    fun `group by reporting mode and no grouping`() {
        val groups = SensorListLogic.group(items, SensorGrouping.REPORTING)
        assertEquals(
            listOf(ReportingMode.CONTINUOUS, ReportingMode.ON_CHANGE, ReportingMode.ONE_SHOT),
            groups.map { (it.key as SensorGroupKey.Reporting).mode },
        )
        val all = SensorListLogic.group(items, SensorGrouping.NONE)
        assertEquals(listOf(SensorGroupKey.All), all.map { it.key })
        assertEquals(items, all.single().items)
        assertEquals(emptyList<SensorGroup>(), SensorListLogic.group(emptyList(), SensorGrouping.NONE))
    }

    @Test
    fun `arrange filters, sorts and then groups`() {
        val groups = SensorListLogic.arrange(items, "bmi", SensorSort.POWER, SensorGrouping.KIND, noTitle)
        assertEquals(1, groups.size)
        assertEquals(listOf("BMI Gyroscope", "BMI Accelerometer"), names(groups.single().items))
    }

    // ── 摊平成行（页面的键） ──

    private fun keys(rows: List<SensorListRow>) = rows.map { it.key }

    @Test
    fun `rows flatten groups with a header each, none for the ungrouped list`() {
        val flat = SensorListLogic.rows(SensorListLogic.arrange(items, "", SensorSort.DEFAULT, SensorGrouping.NONE, noTitle))
        assertTrue(flat.all { it is SensorListRow.Sensor })
        assertEquals(items.map { it.entry.key }, keys(flat))

        val grouped = SensorListLogic.rows(SensorListLogic.arrange(items, "", SensorSort.DEFAULT, SensorGrouping.KIND, noTitle))
        val headers = grouped.filterIsInstance<SensorListRow.Header>()
        assertEquals(SensorListLogic.group(items, SensorGrouping.KIND).map { it.key }, headers.map { it.group })
        assertEquals(listOf(true) + List(headers.size - 1) { false }, headers.map { it.first })
        assertEquals(headers.sumOf { it.count }, grouped.count { it is SensorListRow.Sensor })
        assertTrue(grouped.first() is SensorListRow.Header)
    }

    @Test
    fun `a sensor keeps its key across sorting, grouping and filtering`() {
        fun keyOf(rows: List<SensorListRow>, name: String) =
            rows.filterIsInstance<SensorListRow.Sensor>().single { it.item.entry.name == name }.key
        val layouts = listOf(
            SensorListLogic.arrange(items, "", SensorSort.DEFAULT, SensorGrouping.NONE, noTitle),
            SensorListLogic.arrange(items, "", SensorSort.POWER, SensorGrouping.VENDOR, noTitle),
            SensorListLogic.arrange(items, "", SensorSort.NAME, SensorGrouping.REPORTING, titles),
            SensorListLogic.arrange(items, "gyro", SensorSort.RATE, SensorGrouping.KIND, noTitle),
        ).map(SensorListLogic::rows)
        val gyro = layouts.map { keyOf(it, "BMI Gyroscope") }.toSet()
        assertEquals(1, gyro.size)
        // 和打开数据源页的卡片是同一个键
        assertEquals(items.single { it.entry.name == "BMI Gyroscope" }.entry.key, gyro.single())
        layouts.forEach { rows -> assertEquals(rows.size, keys(rows).toSet().size) }
    }

    @Test
    fun `header keys never equal sensor keys and duplicate sensor keys are told apart`() {
        val grouped = SensorListLogic.rows(SensorListLogic.arrange(items, "", SensorSort.DEFAULT, SensorGrouping.REPORTING, noTitle))
        val headerKeys = grouped.filterIsInstance<SensorListRow.Header>().map { it.key }.toSet()
        val sensorKeys = grouped.filterIsInstance<SensorListRow.Sensor>().map { it.key }.toSet()
        assertTrue(headerKeys.intersect(sensorKeys).isEmpty())
        // 万一同一个数据源键出现两次（不该发生），两行的键仍然不同
        val twice = listOf(items[0], items[0].copy(index = 99))
        val rows = SensorListLogic.rows(listOf(SensorGroup(SensorGroupKey.All, twice)))
        assertEquals(2, keys(rows).toSet().size)
    }
}
