package dev.toolbox.feature.home

import android.hardware.Sensor
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorListing
import dev.toolbox.feature.compass.CompassMath
import dev.toolbox.feature.level.LevelMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeModelTest {

    // ── 页签 ──

    @Test
    fun `back goes to the tools tab first, then leaves`() {
        assertNull(HomeTab.TOOLS.backTarget())
        assertEquals(HomeTab.TOOLS, HomeTab.SOURCES.backTarget())
        assertEquals(HomeTab.TOOLS, HomeTab.RECORDS.backTarget())
        // 回到「工具」以后再按就交给系统
        assertNull(HomeTab.RECORDS.backTarget()!!.backTarget())
    }

    @Test
    fun `search bar shows only on tools and sources`() {
        assertEquals(listOf(HomeTab.TOOLS, HomeTab.SOURCES), HomeTab.entries.filter { it.showsSearchBar })
        assertFalse(HomeTab.RECORDS.showsSearchBar)
    }

    @Test
    fun `saved tab name is restored, unknown names fall back to tools`() {
        HomeTab.entries.forEach { assertEquals(it, HomeTab.parse(it.name)) }
        assertEquals(HomeTab.TOOLS, HomeTab.parse(null))
        assertEquals(HomeTab.TOOLS, HomeTab.parse("DATA"))
        assertEquals(HomeTab.TOOLS, HomeTab.parse(""))
    }

    // ── 工具页签 ──

    @Test
    fun `category tiles come from the catalog`() {
        val tiles = CategoryTileUi.all(ToolCatalog, HardwareInventory.EVERYTHING)
        assertEquals(Category.entries, tiles.map { it.category })
        assertEquals(listOf(10, 9, 7, 7, 9, 4, 5), tiles.map { it.toolCount })
    }

    @Test
    fun `category tiles leave out tools without their hardware unless shown`() {
        val noIr = HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.CONSUMER_IR)
        // 红外发射、红外快门
        assertEquals(8, CategoryTileUi.all(ToolCatalog, noIr).first().toolCount)
        assertEquals(10, CategoryTileUi.all(ToolCatalog, noIr, AppPreferences(showUnsupported = true)).first().toolCount)
    }

    @Test
    fun `category grid puts other tools bottom right and device across both columns`() {
        val rows = CategoryRowUi.of(CategoryTileUi.all(ToolCatalog, HardwareInventory.EVERYTHING))
        assertEquals(
            listOf(
                listOf(Category.LIGHT_COLOR, Category.SOUND),
                listOf(Category.MOTION, Category.POSITION),
                listOf(Category.WIRELESS, Category.OTHER),
                listOf(Category.DEVICE),
            ),
            rows.map { row -> row.tiles.map { it.category } },
        )
        assertEquals(listOf(false, false, false, true), rows.map { it.wide })
    }

    @Test
    fun `a category without tools loses its tile and a leftover tile goes wide`() {
        val motion = ToolCatalog.inCategory(Category.MOTION).map { it.id }.toSet()
        val tiles = CategoryTileUi.all(ToolCatalog, HardwareInventory.EVERYTHING, AppPreferences(hiddenTools = motion))
        assertEquals(Category.entries - Category.MOTION, tiles.map { it.category })
        val rows = CategoryRowUi.of(tiles)
        assertEquals(listOf(false, false, true, true), rows.map { it.wide })
        assertEquals(listOf(Category.OTHER), rows[2].tiles.map { it.category })
    }

    @Test
    fun `home tiles keep the saved choice and fill the gaps`() {
        val all = LiveTile.entries
        val default = listOf(LiveTile.LIGHT, LiveTile.LEVEL, LiveTile.COMPASS)
        assertEquals(default, HomeTiles.resolve(emptyList(), all))
        assertEquals(
            listOf(LiveTile.PRESSURE, LiveTile.LEVEL, LiveTile.BATTERY_LEVEL),
            HomeTiles.resolve(listOf("PRESSURE", "LEVEL", "BATTERY_LEVEL"), all),
        )
        // 认不出的、重复的去掉，空位按顺序补，不和选过的重复
        assertEquals(
            listOf(LiveTile.LEVEL, LiveTile.LIGHT, LiveTile.COMPASS),
            HomeTiles.resolve(listOf("NOPE", "LEVEL", "LEVEL"), all),
        )
        // 本机没有光线传感器和气压计
        val fewer = all - LiveTile.LIGHT - LiveTile.PRESSURE
        assertEquals(
            listOf(LiveTile.LEVEL, LiveTile.COMPASS, LiveTile.G_FORCE),
            HomeTiles.resolve(listOf("PRESSURE"), fewer),
        )
        assertEquals(listOf(LiveTile.BATTERY_LEVEL), HomeTiles.resolve(emptyList(), listOf(LiveTile.BATTERY_LEVEL)))
    }

    @Test
    fun `choosing a reading that is already shown swaps the two`() {
        val tiles = listOf(LiveTile.LIGHT, LiveTile.LEVEL, LiveTile.COMPASS)
        assertEquals(listOf(LiveTile.LIGHT, LiveTile.PRESSURE, LiveTile.COMPASS), HomeTiles.put(tiles, 1, LiveTile.PRESSURE))
        assertEquals(listOf(LiveTile.COMPASS, LiveTile.LEVEL, LiveTile.LIGHT), HomeTiles.put(tiles, 0, LiveTile.COMPASS))
        assertEquals(tiles, HomeTiles.put(tiles, 1, LiveTile.LEVEL))
        assertEquals(tiles, HomeTiles.put(tiles, 3, LiveTile.PRESSURE))
    }

    @Test
    fun `a phone with everything offers every reading`() {
        val everything = HardwareInventory.EVERYTHING
        assertEquals(LiveTile.entries, LiveTile.available(LiveReadings.candidates(everything).toSet()))
        val noBattery = HardwareInventory(everything.present - Hardware.BATTERY)
        assertEquals(
            LiveTile.entries - LiveTile.BATTERY_LEVEL - LiveTile.BATTERY_TEMPERATURE,
            LiveTile.available(LiveReadings.candidates(noBattery).toSet()),
        )
    }

    @Test
    fun `live tiles need their sensors`() {
        val all = DataSourceId.entries.toSet()
        assertEquals(LiveTile.entries, LiveTile.available(all))
        assertEquals(emptyList<LiveTile>(), LiveTile.available(setOf(DataSourceId.MICROPHONE)))
        assertEquals(
            listOf(LiveTile.LEVEL, LiveTile.G_FORCE),
            LiveTile.available(setOf(DataSourceId.ACCELEROMETER)),
        )
        assertEquals(DataSourceId.GRAVITY, LiveTile.levelSource(all))
        assertEquals(DataSourceId.ACCELEROMETER, LiveTile.levelSource(setOf(DataSourceId.ACCELEROMETER)))
        assertNull(LiveTile.levelSource(setOf(DataSourceId.LIGHT)))
        assertEquals(
            listOf(LiveTile.LIGHT, LiveTile.COMPASS),
            LiveTile.available(setOf(DataSourceId.LIGHT, DataSourceId.ROTATION_VECTOR)),
        )
    }

    @Test
    fun `live tiles never need a permission`() {
        // 首页不为一张卡片申请权限：三格对应的工具都不需要权限
        LiveTile.entries.mapNotNull { it.tool }.forEach { assertTrue(ToolCatalog[it].permissions.isEmpty()) }
    }

    @Test
    fun `lux uses k above ten thousand`() {
        assertEquals("318", HomeFormat.lux(318.4f))
        assertEquals("9999", HomeFormat.lux(9999f))
        assertEquals("12.3k", HomeFormat.lux(12_345f))
    }

    @Test
    fun `tilt and heading text`() {
        assertEquals("0.6°", HomeFormat.tilt(0.61f))
        assertEquals("247°", HomeFormat.heading(247.2f))
        assertEquals("0°", HomeFormat.heading(359.6f))
    }

    @Test
    fun `live number picks the format of each tile`() {
        assertEquals("318", HomeFormat.liveNumber(LiveTile.LIGHT, 318.4f))
        assertEquals("0.6°", HomeFormat.liveNumber(LiveTile.LEVEL, -0.61f))
        assertEquals("247°", HomeFormat.liveNumber(LiveTile.COMPASS, 247.2f))
        assertEquals("1.00", HomeFormat.liveNumber(LiveTile.G_FORCE, 1.001f))
        assertEquals("1013", HomeFormat.liveNumber(LiveTile.PRESSURE, 1013.2f))
        assertEquals("46", HomeFormat.liveNumber(LiveTile.MAGNETIC, 46.3f))
        assertEquals("82", HomeFormat.liveNumber(LiveTile.BATTERY_LEVEL, 82f))
        assertEquals("31.5", HomeFormat.liveNumber(LiveTile.BATTERY_TEMPERATURE, 31.5f))
    }

    @Test
    fun `home tiles show the same text as the level and compass screens`() {
        var v = 0f
        while (v < 45f) {
            assertEquals(LevelMath.formatMagnitude(v), HomeFormat.tilt(v))
            v += 0.05f
        }
        var h = -10f
        while (h < 370f) {
            assertEquals(CompassMath.formatHeading(h), HomeFormat.heading(h))
            h += 0.25f
        }
    }

    @Test
    fun `home tilt is the level tilt from core measure`() {
        // 平放、左右各抬一点、竖起来：首页的倾角就是 Tilt.total
        val flat = TiltMath.fromGravity(0f, 0f, 9.81f)!!
        assertEquals("0.0°", HomeFormat.tilt(flat.total))
        val tilted = TiltMath.fromGravity(0f, 9.8f, 0f)!!
        assertEquals("90.0°", HomeFormat.tilt(tilted.total))
    }

    @Test
    fun `compass points are centred on their direction`() {
        assertEquals(R.string.home_point_n, HomeFormat.compassPoint(0f))
        assertEquals(R.string.home_point_n, HomeFormat.compassPoint(22.4f))
        assertEquals(R.string.home_point_ne, HomeFormat.compassPoint(22.5f))
        assertEquals(R.string.home_point_e, HomeFormat.compassPoint(90f))
        assertEquals(R.string.home_point_sw, HomeFormat.compassPoint(247f))
        assertEquals(R.string.home_point_nw, HomeFormat.compassPoint(337.4f))
        assertEquals(R.string.home_point_n, HomeFormat.compassPoint(337.5f))
        assertEquals(R.string.home_point_n, HomeFormat.compassPoint(359.9f))
        assertEquals(R.string.home_point_w, HomeFormat.compassPoint(-90f))
    }

    // ── 数据源页签：上半部分 ──

    @Test
    fun `home source rows follow the design order and mark pending ones`() {
        val rows = HomeSourceRow.of(DataSourceId.homeList, vendorSensorCount = 3)
        assertEquals(DataSourceId.homeList, rows.map { it.source })
        val kinds = rows.associate { it.source to it.kind }
        listOf(
            DataSourceId.ACCELEROMETER, DataSourceId.GYROSCOPE, DataSourceId.MAGNETIC_FIELD,
            DataSourceId.LIGHT, DataSourceId.PRESSURE,
        ).forEach { assertEquals(HomeSourceRow.Kind.SENSOR, kinds[it]) }
        assertEquals(HomeSourceRow.Kind.MICROPHONE, kinds[DataSourceId.MICROPHONE])
        assertEquals(HomeSourceRow.Kind.CELLULAR, kinds[DataSourceId.CELLULAR])
        assertEquals(HomeSourceRow.Kind.WIFI, kinds[DataSourceId.WIFI])
        assertEquals(HomeSourceRow.Kind.GNSS_MEASUREMENTS, kinds[DataSourceId.GNSS_MEASUREMENTS])
        assertEquals(HomeSourceRow.Kind.STATIC, kinds[DataSourceId.VENDOR_SENSORS])
        // 待做的不可点，其余都可点（麦克风、GNSS 原始观测量点进去由数据源页处理权限）
        assertEquals(rows.filter { it.source.pending }, rows.filterNot { it.clickable })
    }

    @Test
    fun `vendor group row is a clickable static count without a sparkline`() {
        val row = HomeSourceRow.of(listOf(DataSourceId.VENDOR_SENSORS), vendorSensorCount = 3).single()
        assertEquals(HomeSourceRow.Kind.STATIC, row.kind)
        assertEquals(3, row.count)
        assertTrue(row.clickable)
        assertFalse(row.live)
        // 传感器、麦克风、Wi-Fi、蜂窝、GNSS 原始观测量订阅、画迷你曲线；厂商私有这一组只是个数
        val rows = HomeSourceRow.of(DataSourceId.homeList, vendorSensorCount = 3)
        val liveKinds = setOf(
            HomeSourceRow.Kind.SENSOR, HomeSourceRow.Kind.MICROPHONE, HomeSourceRow.Kind.WIFI, HomeSourceRow.Kind.CELLULAR,
            HomeSourceRow.Kind.GNSS_MEASUREMENTS,
        )
        assertEquals(
            rows.filter { it.kind in liveKinds },
            rows.filter { it.live },
        )
        assertTrue(rows.filter { it.kind != HomeSourceRow.Kind.STATIC }.all { it.count == null })
    }

    @Test
    fun `vendor group row disappears when this phone has none`() {
        // 本机没有厂商私有传感器：硬件清单里没有这一组，首页不出这一行
        val none = inventoryOf(raw(Sensor.TYPE_ACCELEROMETER, "Accel"))
        assertFalse(DataSourceId.VENDOR_SENSORS in none.homeSources)
        val some = inventoryOf(
            raw(Sensor.TYPE_ACCELEROMETER, "Accel"),
            raw(65_571, "Vendor thing", stringType = "com.vendor.sensor.thing"),
        )
        val row = HomeSourceRow.of(some.homeSources, some.vendorSensorCount).single { it.source == DataSourceId.VENDOR_SENSORS }
        assertEquals(1, row.count)
    }

    @Test
    fun `gnss measurement row shows a whole number of observations`() {
        assertEquals("41", HomeFormat.source(DataSourceId.GNSS_MEASUREMENTS, 41f))
        assertEquals("0", HomeFormat.source(DataSourceId.GNSS_MEASUREMENTS, 0f))
        // 其余照数据源页的精度
        assertEquals("1013.2", HomeFormat.source(DataSourceId.PRESSURE, 1013.2f))
    }

    @Test
    fun `non-sensor sources without a reading are shown as pending`() {
        // 卫星定位不在新稿的列表里；万一出现，首页也没有办法读它
        assertEquals(HomeSourceRow.Kind.PENDING, HomeSourceRow.of(listOf(DataSourceId.GNSS)).single().kind)
    }

    @Test
    fun `wifi and cellular rows show whole dBm`() {
        assertEquals("−58", HomeFormat.source(DataSourceId.WIFI, -58f))
        assertEquals("−97", HomeFormat.source(DataSourceId.CELLULAR, -97f))
        assertEquals("−38.4", HomeFormat.source(DataSourceId.MICROPHONE, -38.4f))
    }

    @Test
    fun `home source rows only list what this phone has`() {
        val inventory = HardwareInventory(setOf(Hardware.ACCELEROMETER, Hardware.MICROPHONE, Hardware.WIFI))
        assertEquals(
            listOf(DataSourceId.ACCELEROMETER, DataSourceId.MICROPHONE, DataSourceId.WIFI),
            HomeSourceRow.of(inventory.homeSources).map { it.source },
        )
    }

    // ── 数据源页签：全部传感器 ──

    private fun raw(
        type: Int,
        name: String,
        default: Boolean = true,
        mode: ReportingMode = ReportingMode.CONTINUOUS,
        stringType: String = "android.sensor.$type",
        vendor: String = "V",
    ) = RawSensor(
        type, stringType, name, vendor, false, mode, default,
        SensorHardwareInfo(
            name = name, vendor = vendor, version = 1, maximumRange = 10f, resolution = 0.1f,
            powerMilliAmps = 0.1f, minDelayMicros = 5_000, reportingMode = mode, isWakeUp = false,
            requestedPeriodMicros = 20_000, type = type, stringType = stringType,
        ),
    )

    private fun inventoryOf(vararg raw: RawSensor): HardwareInventory {
        val sensors = SensorListing.build(raw.toList())
        val present = buildSet {
            add(Hardware.ACCELEROMETER)
            add(Hardware.LIGHT)
            add(Hardware.GRAVITY)
            add(Hardware.MICROPHONE)
            if (sensors.any { it.isVendorPrivate }) add(Hardware.VENDOR_SENSORS)
        }
        return HardwareInventory(present, sensors)
    }

    @Test
    fun `all sensors section skips the ones listed above and keeps the rest in order`() {
        val inventory = inventoryOf(
            raw(Sensor.TYPE_ACCELEROMETER, "Accel"),
            raw(Sensor.TYPE_ACCELEROMETER, "Accel 2", default = false),
            raw(Sensor.TYPE_LIGHT, "Light", mode = ReportingMode.ON_CHANGE),
            raw(Sensor.TYPE_GRAVITY, "Gravity"),
            raw(Sensor.TYPE_SIGNIFICANT_MOTION, "SMD", mode = ReportingMode.ONE_SHOT),
            raw(65_571, "Vendor thing", stringType = "com.vendor.sensor.thing", mode = ReportingMode.ON_CHANGE),
        )
        val rows = HomeSourceRow.of(inventory.homeSources)
        val list = SensorListUi.of(inventory, rows)

        assertEquals(6, list.total)
        // 加速度计、光线的默认实例已经在上面
        assertEquals(2, list.listedAbove)
        assertEquals(list.total, list.listedAbove + list.entries.size)
        val keys = list.entries.map { it.key }
        assertFalse(SourceKey.Builtin(DataSourceId.ACCELEROMETER) in keys)
        assertFalse(SourceKey.Builtin(DataSourceId.LIGHT) in keys)
        // 同类型的第二个实例、首页没有的标准类型、一次性的、厂商私有的都列出来，顺序和清单一样
        assertEquals(inventory.sensors.filter { it.key in keys }, list.entries)
        assertTrue(SourceKey.Builtin(DataSourceId.GRAVITY) in keys)
        assertEquals("Vendor thing", list.entries.last().name)
        assertEquals(1, list.vendorCount)
        assertEquals(2, list.onChangeCount)
    }

    @Test
    fun `all sensors section is empty without a sensor list`() {
        val list = SensorListUi.of(HardwareInventory.EVERYTHING, HomeSourceRow.of(HardwareInventory.EVERYTHING.homeSources))
        assertEquals(SensorListUi.EMPTY, list)
    }

    @Test
    fun `sensor type text is the chinese name, else the raw string type, else the number`() {
        val inventory = inventoryOf(
            raw(Sensor.TYPE_GAME_ROTATION_VECTOR, "Game RV"),
            raw(65_571, "Vendor thing", stringType = "  com.vendor.sensor.thing "),
            raw(65_572, "Nameless", stringType = ""),
            raw(99, "Future type", stringType = "android.sensor.future"),
        )
        val byName = inventory.sensors.associateBy { it.name }
        assertEquals(
            SensorTypeText.Known(R.string.sensor_type_game_rotation_vector),
            SensorTypeText.of(byName.getValue("Game RV")),
        )
        assertEquals(SensorTypeText.Raw("com.vendor.sensor.thing"), SensorTypeText.of(byName.getValue("Vendor thing")))
        assertEquals(SensorTypeText.Number(65_572), SensorTypeText.of(byName.getValue("Nameless")))
        assertEquals(SensorTypeText.Raw("android.sensor.future"), SensorTypeText.of(byName.getValue("Future type")))
    }
}
