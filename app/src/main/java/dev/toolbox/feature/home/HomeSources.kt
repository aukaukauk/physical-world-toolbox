package dev.toolbox.feature.home

import android.hardware.Sensor
import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.fixedMinus
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.feature.datasource.DetailFormat
import dev.toolbox.feature.datasource.PanelKind
import dev.toolbox.feature.datasource.SensorLayout
import dev.toolbox.feature.datasource.SensorLayouts
import dev.toolbox.feature.datasource.SourceFormat
import dev.toolbox.feature.datasource.panelValue
import dev.toolbox.feature.datasource.requestablePermission
import dev.toolbox.feature.datasource.shortSensorName
import dev.toolbox.ui.SourceGauge
import kotlin.math.roundToInt

/**
 * 「数据源」页签的一格：小仪表、名称和现在的读数。
 *
 * @property title 名称；系统类型表里没有的写系统给的名字 [rawTitle]。
 * @property ordinal 同一种传感器的第几个，从 1 数；第二个起名称后面加数字。
 * @property unit 单位；没有单位的、单位是量词的（步、条、个）为 null。
 * @property count [Kind.VENDOR] 显示的数：本机有几个厂商私有的。
 * @property permission 读它要先有的权限。首页从不申请，没有时读数写「—」，点进去由数据源页处理。
 */
data class HomeSourceRow(
    val key: SourceKey,
    val kind: Kind,
    val category: Category,
    val gauge: SourceGauge,
    @StringRes val title: Int?,
    val rawTitle: String = "",
    val ordinal: Int = 1,
    @StringRes val unit: Int? = null,
    val count: Int? = null,
    val permission: AppPermission? = null,
    val layout: SensorLayout? = null,
) {
    enum class Kind {
        SENSOR, MICROPHONE, WIFI, CELLULAR, GNSS_MEASUREMENTS,

        /** 厂商私有的收成一格，点开是它们的清单。 */
        VENDOR,

        /** 要的权限这一版不申请（心率）：只列出，不订阅。 */
        STILL,
    }

    /** 要显示的数：[values] 是数据源的原始数组。合成值、四元数的 w，或者第一个分量。 */
    fun main(values: FloatArray): Float? {
        val list = values.asList()
        // 没有主读数的版式看第一个分量；有主读数、这会儿没测出来的（太暗时的色温）就是没有
        val value = if (layout == null || layout.panel == PanelKind.NONE) list.firstOrNull() else panelValue(layout, list)
        return value?.takeIf { it.isFinite() }
    }

    /** 读数的文字，不带单位；没有读数时为 null。 */
    fun text(values: FloatArray?): String? {
        if (kind == Kind.VENDOR) return count?.toString()
        val value = values?.let(::main) ?: return null
        val id = key.builtinId
        return when {
            kind == Kind.WIFI || kind == Kind.CELLULAR -> fixedMinus(value, 0)
            kind == Kind.GNSS_MEASUREMENTS -> value.roundToInt().toString()
            // 接近、计步没有固定的小数位
            id == DataSourceId.PROXIMITY || id == DataSourceId.STEP_COUNTER -> DetailFormat.smart(value)
            id == DataSourceId.ROTATION_VECTOR || id == null && layout != null -> DetailFormat.value(value, layout!!.number)
            id != null -> SourceFormat.format(id, value)
            else -> DetailFormat.smart(value)
        }
    }

    companion object {
        /** `Sensor.TYPE_ORIENTATION`、`Sensor.TYPE_TEMPERATURE`：常量本身已经弃用，写编号免得有编译警告。 */
        private const val ORIENTATION = 3
        private const val TEMPERATURE = 7

        /**
         * 全部格子，按顺序：常用的九个（光线后面跟着背面的照度、色温、激光测距），其余的系统传感器（[ORDER]），读不了的，
         * 最后一格是厂商私有的。
         * 触发类的（[isTrigger]）没有可看的读数，不列，也不算进总数；搜索和导出的清单里照样有。
         * 同一种传感器有好几个时都列出来。
         */
        fun of(inventory: HardwareInventory): List<HomeSourceRow> {
            val known = inventory.homeSources.filter { it != DataSourceId.VENDOR_SENSORS }.mapNotNull { id ->
                builtin(id, inventory.sensors.firstOrNull { it.key == id.key })
            }
            val back = inventory.sensors
                .filter { it.isVendorPrivate && it.typeInfo != null && !isTrigger(it) }
                .sortedBy { VENDOR_ORDER.indexOf(it.stringType) }
                .map(::sensor)
            val split = known.indexOfFirst { it.key == DataSourceId.LIGHT.key }.let { if (it < 0) known.size else it + 1 }
            val main = known.take(split) + back + known.drop(split)
            val listed = main.mapTo(HashSet()) { it.key }
            val rest = inventory.sensors
                .filter { !it.isVendorPrivate && it.key !in listed && !isTrigger(it) }
                .sortedWith(compareBy({ rowKind(it) == Kind.STILL }, { ORDER.indexOf(it.type).let { i -> if (i < 0) ORDER.size else i } }))
                .map(::sensor)
            val seen = HashMap<Any, Int>()
            val rows = (main + rest).map { row ->
                val n = seen.merge(row.title ?: row.rawTitle, 1, Int::plus) ?: 1
                if (n == 1) row else row.copy(ordinal = n)
            }
            return if (inventory.vendorSensorCount > 0) rows + vendor(inventory.vendorSensorCount) else rows
        }

        private fun builtin(id: DataSourceId, entry: SensorEntry?): HomeSourceRow? {
            val kind = when (id) {
                DataSourceId.MICROPHONE -> Kind.MICROPHONE
                DataSourceId.WIFI -> Kind.WIFI
                DataSourceId.CELLULAR -> Kind.CELLULAR
                DataSourceId.GNSS_MEASUREMENTS -> Kind.GNSS_MEASUREMENTS
                else -> if (SensorTypes.typeOf(id) != null) Kind.SENSOR else return null
            }
            return HomeSourceRow(
                key = id.key,
                kind = kind,
                category = id.category,
                gauge = SourceGauge.of(id),
                title = id.shortTitle,
                unit = id.unit?.takeUnless { it in COUNT_UNITS },
                permission = when (kind) {
                    Kind.MICROPHONE -> AppPermission.MICROPHONE
                    Kind.GNSS_MEASUREMENTS -> AppPermission.LOCATION_PRECISE
                    else -> null
                },
                layout = if (kind == Kind.SENSOR) layoutOf(id.key, SensorTypes.typeOf(id)!!, entry) else null,
            )
        }

        private fun sensor(entry: SensorEntry): HomeSourceRow {
            val layout = layoutOf(entry.key, entry.type, entry)
            return HomeSourceRow(
                key = entry.key,
                kind = rowKind(entry),
                category = entry.category,
                gauge = SourceGauge.of(entry.type, entry.stringType),
                title = SHORT_TITLES[entry.type] ?: entry.dataSource?.shortTitle ?: entry.typeInfo?.title,
                rawTitle = shortSensorName(entry.name, entry.stringType),
                unit = layout.unit?.takeUnless { it in COUNT_UNITS },
                permission = requestablePermission(entry.requiredPermission),
                layout = layout,
            )
        }

        private fun vendor(count: Int) = HomeSourceRow(
            key = DataSourceId.VENDOR_SENSORS.key,
            kind = Kind.VENDOR,
            category = DataSourceId.VENDOR_SENSORS.category,
            gauge = SourceGauge.VENDOR,
            title = DataSourceId.VENDOR_SENSORS.shortTitle,
            count = count,
        )

        /** 只在发生某件事时报一下的：一次性触发的，和 [TRIGGER_TYPES] 里会反复报的。 */
        private fun isTrigger(entry: SensorEntry): Boolean = !entry.subscribable || entry.type in TRIGGER_TYPES

        private fun rowKind(entry: SensorEntry): Kind {
            val unreadable = entry.requiredPermission != null && requestablePermission(entry.requiredPermission) == null
            return if (unreadable) Kind.STILL else Kind.SENSOR
        }

        private fun layoutOf(key: SourceKey, type: Int, entry: SensorEntry?) =
            SensorLayouts.of(key, type, if (entry != null) entry.typeInfo else SensorTypes[type], entry?.info?.maximumRange)

        /** 单位是量词（步、条、台、个）的不写：格子上的名字已经说了数的是什么。 */
        private val COUNT_UNITS = setOf(R.string.unit_steps, R.string.unit_entries, R.string.unit_sensors, R.string.unit_devices)

        /** 类型名里带「（已弃用）」的，格子上放不下，只写前面。 */
        private val SHORT_TITLES = mapOf(
            ORIENTATION to R.string.home_source_orientation,
            TEMPERATURE to R.string.home_source_temperature,
        )

        /** 格子上写的名字。中文就是全名；英文全名放不下的换成短的，点进去仍是全名。 */
        @StringRes
        fun cellTitle(@StringRes title: Int): Int = CELL_TITLES[title] ?: title

        private val CELL_TITLES = mapOf(
            R.string.source_accelerometer to R.string.home_source_accelerometer,
            R.string.source_magnetic_field to R.string.home_source_magnetic_field,
            R.string.source_rotation_vector to R.string.home_source_rotation_vector,
            R.string.source_linear_acceleration to R.string.home_source_linear_acceleration,
            R.string.source_front_light to R.string.home_source_front_light,
            R.string.source_back_light to R.string.home_source_back_light,
            R.string.source_back_cct to R.string.home_source_back_cct,
            R.string.source_tof to R.string.home_source_tof,
            R.string.sensor_type_game_rotation_vector to R.string.home_source_game_rotation,
            R.string.sensor_type_geomagnetic_rotation_vector to R.string.home_source_geomagnetic_rotation,
            R.string.sensor_type_accelerometer_uncalibrated to R.string.home_source_accelerometer_uncalibrated,
            R.string.sensor_type_gyroscope_uncalibrated to R.string.home_source_gyroscope_uncalibrated,
            R.string.sensor_type_magnetic_field_uncalibrated to R.string.home_source_magnetic_uncalibrated,
            R.string.sensor_type_ambient_temperature to R.string.home_source_ambient_temperature,
        )

        private val TRIGGER_TYPES = setOf(
            Sensor.TYPE_STEP_DETECTOR, Sensor.TYPE_SIGNIFICANT_MOTION, Sensor.TYPE_STATIONARY_DETECT, Sensor.TYPE_MOTION_DETECT,
            Sensor.TYPE_HEART_BEAT, Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT, SensorTypes.TYPE_DYNAMIC_SENSOR_META,
            SensorTypes.TYPE_TILT_DETECTOR, SensorTypes.TYPE_WAKE_GESTURE, SensorTypes.TYPE_GLANCE_GESTURE,
            SensorTypes.TYPE_PICK_UP_GESTURE, SensorTypes.TYPE_WRIST_TILT_GESTURE, SensorTypes.TYPE_DEVICE_ORIENTATION,
        )

        private val VENDOR_ORDER = listOf(SensorTypes.BACK_LIGHT, SensorTypes.BACK_CCT, SensorTypes.TOF)

        /** 常用九个之后的顺序；没写到的按系统清单的顺序跟在后面。 */
        private val ORDER = listOf(
            Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD, Sensor.TYPE_LIGHT, Sensor.TYPE_PRESSURE,
            Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_GRAVITY,
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
            Sensor.TYPE_PROXIMITY, Sensor.TYPE_STEP_COUNTER,
            Sensor.TYPE_ACCELEROMETER_UNCALIBRATED, Sensor.TYPE_GYROSCOPE_UNCALIBRATED, Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED,
        )
    }
}

/** 总数面板里的一段颜色：这个分类有几个。 */
data class CategoryShare(val category: Category, val count: Int)

/**
 * 「数据源」页签：一共几个传感器、各分类几个，和下面的格子。厂商私有的按实际个数算，不是一格算一个。
 */
data class HomeSourcesUi(val rows: List<HomeSourceRow> = emptyList(), val shares: List<CategoryShare> = emptyList()) {
    val total: Int get() = shares.sumOf { it.count }

    companion object {
        fun of(inventory: HardwareInventory): HomeSourcesUi {
            val rows = HomeSourceRow.of(inventory)
            val shares = SHARE_ORDER.mapNotNull { category ->
                val n = rows.filter { it.category == category }.sumOf { it.count ?: 1 }
                if (n > 0) CategoryShare(category, n) else null
            }
            return HomeSourcesUi(rows, shares)
        }

        private val SHARE_ORDER = listOf(
            Category.MOTION, Category.POSITION, Category.LIGHT_COLOR, Category.SOUND, Category.WIRELESS, Category.OTHER, Category.DEVICE,
        )
    }
}
