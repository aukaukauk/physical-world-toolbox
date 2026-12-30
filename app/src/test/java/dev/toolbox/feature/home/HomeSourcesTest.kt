package dev.toolbox.feature.home

import android.hardware.Sensor
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorListing
import dev.toolbox.ui.SourceGauge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSourcesTest {

    private fun raw(
        type: Int,
        name: String,
        default: Boolean = true,
        mode: ReportingMode = ReportingMode.CONTINUOUS,
        stringType: String = "android.sensor.$type",
    ) = RawSensor(
        type, stringType, name, "V", false, mode, default,
        SensorHardwareInfo(
            name = name, vendor = "V", version = 1, maximumRange = 10f, resolution = 0.1f,
            powerMilliAmps = 0.1f, minDelayMicros = 5_000, reportingMode = mode, isWakeUp = false,
            requestedPeriodMicros = 20_000, type = type, stringType = stringType,
        ),
    )

    private val present = setOf(
        Hardware.ACCELEROMETER, Hardware.LIGHT, Hardware.GRAVITY, Hardware.MICROPHONE, Hardware.WIFI, Hardware.TELEPHONY, Hardware.GNSS,
    )

    private fun inventoryOf(vararg raw: RawSensor): HardwareInventory {
        val sensors = SensorListing.build(raw.toList())
        return HardwareInventory(if (sensors.any { it.isUnexplained }) present + Hardware.VENDOR_SENSORS else present, sensors)
    }

    private val inventory = inventoryOf(
        raw(Sensor.TYPE_SIGNIFICANT_MOTION, "SMD", mode = ReportingMode.ONE_SHOT),
        raw(Sensor.TYPE_GAME_ROTATION_VECTOR, "Game RV"),
        raw(Sensor.TYPE_ACCELEROMETER, "Accel"),
        raw(Sensor.TYPE_ACCELEROMETER, "Accel 2", default = false),
        raw(Sensor.TYPE_LIGHT, "Light", mode = ReportingMode.ON_CHANGE),
        raw(Sensor.TYPE_GRAVITY, "Gravity"),
        raw(Sensor.TYPE_STEP_COUNTER, "Steps", mode = ReportingMode.ON_CHANGE),
        raw(Sensor.TYPE_HEART_RATE, "Heart", mode = ReportingMode.ON_CHANGE),
        raw(99, "Future type", stringType = "android.sensor.future"),
        raw(65_571, "Vendor thing", stringType = "com.vendor.sensor.thing"),
        raw(65_572, "Vendor other", stringType = "com.vendor.sensor.other"),
    )
    private val rows = HomeSourceRow.of(inventory)
    private fun row(id: DataSourceId) = rows.single { it.key == id.key }

    @Test
    fun `common sources come first, then the other sensors, unreadable ones, and the vendor cell last`() {
        val common = inventory.homeSources - DataSourceId.VENDOR_SENSORS
        assertEquals(common.map { it.key }, rows.take(common.size).map { it.key })
        assertEquals(
            listOf(
                R.string.source_accelerometer, R.string.source_gravity, R.string.sensor_type_game_rotation_vector,
                R.string.source_step_counter, null, R.string.sensor_type_heart_rate,
                R.string.source_vendor_sensors_short,
            ).toSet(),
            rows.drop(common.size).map { it.title }.toSet(),
        )
        assertEquals(HomeSourceRow.Kind.VENDOR, rows.last().kind)
        // 读不了的在能读的后面
        val kinds = rows.dropLast(1).map { it.kind == HomeSourceRow.Kind.STILL }
        assertEquals(kinds.sorted(), kinds)
        assertEquals(rows.size, rows.map { it.key.encode() }.toSet().size)
    }

    @Test
    fun `a second instance is numbered and unknown types use the short system name`() {
        assertEquals(listOf(1, 2), rows.filter { it.title == R.string.source_accelerometer }.map { it.ordinal })
        assertEquals("future", rows.single { it.title == null }.rawTitle)
        // 类型名里带「（已弃用）」的只写前面
        assertEquals(R.string.home_source_orientation, HomeSourceRow.of(inventoryOf(raw(3, "Orientation"))).last().title)
    }

    @Test
    fun `sensors that cannot be read continuously are listed without a reading`() {
        assertEquals(
            setOf(R.string.sensor_type_heart_rate),
            rows.filter { it.kind == HomeSourceRow.Kind.STILL }.map { it.title }.toSet(),
        )
        rows.filter { it.kind != HomeSourceRow.Kind.VENDOR }.forEach { assertNull(it.text(null)) }
    }

    @Test
    fun `trigger sensors are left out of the list and the total`() {
        val accel = raw(Sensor.TYPE_ACCELEROMETER, "Accel")
        val plain = HomeSourcesUi.of(inventoryOf(accel))
        // 步伐检测、显著运动、静止、运动、心跳、离身、动态传感器、倾斜、各种手势、屏幕朝向
        val triggers = listOf(17, 18, 22, 23, 24, 25, 26, 27, 29, 30, 31, 32, 34).map { raw(it, "T$it", mode = ReportingMode.ON_CHANGE) }
        val oneShot = raw(98, "Future one-shot", mode = ReportingMode.ONE_SHOT)
        assertEquals(plain, HomeSourcesUi.of(inventoryOf(accel, *triggers.toTypedArray(), oneShot)))
        // 计步是累计的数，不是触发类
        assertTrue(rows.any { it.title == R.string.source_step_counter })
    }

    @Test
    fun `sources behind a permission say which one`() {
        assertEquals(AppPermission.MICROPHONE, row(DataSourceId.MICROPHONE).permission)
        assertEquals(AppPermission.LOCATION_PRECISE, row(DataSourceId.GNSS_MEASUREMENTS).permission)
        assertEquals(AppPermission.ACTIVITY_RECOGNITION, row(DataSourceId.STEP_COUNTER).permission)
        assertNull(row(DataSourceId.ACCELEROMETER).permission)
        assertNull(row(DataSourceId.WIFI).permission)
    }

    @Test
    fun `each cell shows its main reading`() {
        assertEquals("9.81", row(DataSourceId.ACCELEROMETER).text(floatArrayOf(0f, 0f, 9.81f)))
        assertEquals("318", row(DataSourceId.LIGHT).text(floatArrayOf(318.4f, 0f)))
        assertEquals("−58", row(DataSourceId.WIFI).text(floatArrayOf(-58f)))
        assertEquals("−97", row(DataSourceId.CELLULAR).text(floatArrayOf(-97f)))
        assertEquals("−38.4", row(DataSourceId.MICROPHONE).text(floatArrayOf(-38.4f)))
        assertEquals("41", row(DataSourceId.GNSS_MEASUREMENTS).text(floatArrayOf(41f)))
        assertEquals("4218", row(DataSourceId.STEP_COUNTER).text(floatArrayOf(4218f)))
        // 四元数看 w
        val game = rows.single { it.title == R.string.sensor_type_game_rotation_vector }
        assertEquals("0.500", game.text(floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f)))
        assertEquals("2", rows.last().text(null))
        assertNull(row(DataSourceId.LIGHT).text(floatArrayOf(Float.NaN)))
    }

    @Test
    fun `counting words are not used as units`() {
        assertNull(row(DataSourceId.STEP_COUNTER).unit)
        assertNull(row(DataSourceId.GNSS_MEASUREMENTS).unit)
        assertNull(rows.last().unit)
        assertEquals(R.string.unit_m_s2, row(DataSourceId.ACCELEROMETER).unit)
    }

    @Test
    fun `the total counts every vendor sensor and splits by category`() {
        val ui = HomeSourcesUi.of(inventory)
        // 清单里的 11 个传感器去掉显著运动，加上麦克风、GNSS、蜂窝、Wi-Fi
        assertEquals(inventory.sensors.size - 1 + 4, ui.total)
        assertEquals(2, ui.shares.single { it.category == Category.WIRELESS }.count)
        assertEquals(ui.shares.map { it.category }.toSet().size, ui.shares.size)
        assertTrue(ui.shares.all { it.count > 0 })
        assertEquals(0, HomeSourcesUi().total)
    }

    @Test
    fun `no vendor cell without vendor sensors`() {
        val none = HomeSourceRow.of(inventoryOf(raw(Sensor.TYPE_ACCELEROMETER, "Accel")))
        assertTrue(none.none { it.kind == HomeSourceRow.Kind.VENDOR })
        assertTrue(none.none { it.key is SourceKey.Sensor })
    }

    @Test
    fun `the back light sensors follow the front one and leave the vendor group`() {
        val back = inventoryOf(
            raw(Sensor.TYPE_LIGHT, "Light", mode = ReportingMode.ON_CHANGE),
            raw(65_571, "Vendor thing", stringType = "com.vendor.sensor.thing"),
            raw(65_580, "cct", default = false, stringType = SensorTypes.BACK_CCT),
            raw(65_581, "lux", default = false, mode = ReportingMode.ON_CHANGE, stringType = SensorTypes.BACK_LIGHT),
        )
        val list = HomeSourceRow.of(back)
        val at = list.indexOfFirst { it.key == DataSourceId.LIGHT.key }
        assertEquals(listOf(R.string.source_back_light, R.string.source_back_cct), list.subList(at + 1, at + 3).map { it.title })
        assertEquals(listOf(SourceGauge.LIGHT, SourceGauge.COLOR_TEMPERATURE), list.subList(at + 1, at + 3).map { it.gauge })
        assertEquals("1", list.last().text(null))
        // 只是换了地方，总数不变
        val unknown = inventoryOf(
            raw(Sensor.TYPE_LIGHT, "Light", mode = ReportingMode.ON_CHANGE),
            raw(65_571, "a", stringType = "com.vendor.sensor.a"),
            raw(65_580, "b", stringType = "com.vendor.sensor.b"),
            raw(65_581, "c", stringType = "com.vendor.sensor.c"),
        )
        assertEquals(HomeSourcesUi.of(unknown).total, HomeSourcesUi.of(back).total)

        val lux = list[at + 1]
        val cct = list[at + 2]
        assertEquals("318", lux.text(floatArrayOf(318.4f, 0f, 0f)))
        assertEquals(R.string.unit_lux, lux.unit)
        assertEquals("4870", cct.text(floatArrayOf(318f, 4870.2f, 900f)))
        assertEquals(R.string.unit_kelvin, cct.unit)
        // 太暗、没测出来时不拿照度顶替
        assertNull(cct.text(floatArrayOf(3f, 4870f, 900f)))
        assertNull(cct.text(floatArrayOf(318f, 662_000f, 900f)))
    }

    @Test
    fun `the laser distance sensor comes after the other back sensors`() {
        val list = HomeSourceRow.of(
            inventoryOf(
                raw(Sensor.TYPE_LIGHT, "Light", mode = ReportingMode.ON_CHANGE),
                raw(65_579, "tof", default = false, stringType = SensorTypes.TOF),
                raw(65_580, "cct", default = false, stringType = SensorTypes.BACK_CCT),
            ),
        )
        val at = list.indexOfFirst { it.key == DataSourceId.LIGHT.key }
        assertEquals(listOf(R.string.source_back_cct, R.string.source_tof), list.subList(at + 1, at + 3).map { it.title })
        val laser = list[at + 2]
        assertEquals(SourceGauge.LASER, laser.gauge)
        assertEquals(R.string.unit_mm, laser.unit)
        assertEquals("843", laser.text(floatArrayOf(843.2f)))
        assertTrue(list.none { it.kind == HomeSourceRow.Kind.VENDOR })
    }

    @Test
    fun `no vendor cell when every vendor sensor is known`() {
        val list = HomeSourceRow.of(inventoryOf(raw(65_581, "lux", stringType = SensorTypes.BACK_LIGHT)))
        assertTrue(list.none { it.kind == HomeSourceRow.Kind.VENDOR })
        assertEquals(1, list.count { it.title == R.string.source_back_light })
    }
}
