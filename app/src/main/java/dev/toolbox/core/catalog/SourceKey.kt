package dev.toolbox.core.catalog

/**
 * 数据源的键：能表示「任意一个数据源」，包括系统传感器列表里的每一个传感器。
 *
 * - [Builtin]：[DataSourceId] 里有的数据源。九种传感器（以及计步）指的是该类型的**默认实例**
 *   （`SensorManager.getDefaultSensor(type)`），单位、轴数、物理参照、所属分类都在 [DataSourceId] 上。
 * - [Sensor]：系统传感器列表里的其余传感器：同类型的第二个实例、未校准 / 游戏旋转向量等其余标准类型、
 *   厂商私有传感器。用类型编号 + 名称 + 厂商 + 是否唤醒型 + 序号区分，同一台手机上每次启动都一样。
 *
 * 一个传感器只有一个「正式」的键：清单（[dev.toolbox.core.source.HardwareInventory.sensors]）里给出的那个。
 * 已知类型的默认实例在清单里永远是 [Builtin]，不会再以 [Sensor] 的形式出现。
 *
 * 导航时用 [encode] 变成路由参数，[decode] 还原；编码结果只含 URL 安全字符。
 */
sealed interface SourceKey {

    /** 枚举里有的数据源。 */
    data class Builtin(val id: DataSourceId) : SourceKey

    /**
     * 系统传感器列表里的一个传感器实例。
     *
     * @property type `Sensor.getType()`；厂商私有的 ≥ `Sensor.TYPE_DEVICE_PRIVATE_BASE`（65536）。
     * @property name `Sensor.getName()`。
     * @property vendor `Sensor.getVendor()`。
     * @property wakeUp 是否唤醒型（`Sensor.isWakeUpSensor()`）。
     * @property ordinal 类型、名称、厂商、唤醒型都相同的实例按系统列表顺序编号，从 0 开始；绝大多数是 0。
     */
    data class Sensor(
        val type: Int,
        val name: String,
        val vendor: String,
        val wakeUp: Boolean,
        val ordinal: Int = 0,
    ) : SourceKey {
        init {
            require(type >= 0) { "传感器类型编号不会是负数：$type" }
            require(ordinal >= 0) { "序号不会是负数：$ordinal" }
        }
    }

    /** 枚举里的数据源对应的 [DataSourceId]；系统传感器键为 null。 */
    val builtinId: DataSourceId? get() = (this as? Builtin)?.id

    /**
     * 编成路由参数。[Builtin] 就是枚举名（和 v0.0.1 的路由一样）；[Sensor] 是
     * `s-<类型>-<w|n>-<序号>-<名称的 UTF-8 十六进制>-<厂商的 UTF-8 十六进制>`。
     * 名称和厂商里可能有空格、斜杠、百分号、中文，所以整段转成十六进制，不依赖导航库的 URL 转义。
     */
    fun encode(): String = when (this) {
        is Builtin -> id.name
        is Sensor -> listOf(
            SENSOR_PREFIX,
            type.toString(),
            if (wakeUp) "w" else "n",
            ordinal.toString(),
            hex(name),
            hex(vendor),
        ).joinToString(SEPARATOR)
    }

    companion object {
        private const val SENSOR_PREFIX = "s"
        private const val SEPARATOR = "-"

        fun of(id: DataSourceId): SourceKey = Builtin(id)

        /** [encode] 的逆运算。格式不对返回 null，不抛异常（路由参数可能来自旧版本或被截断）。 */
        fun decode(text: String?): SourceKey? {
            if (text.isNullOrEmpty()) return null
            DataSourceId.entries.firstOrNull { it.name == text }?.let { return Builtin(it) }
            val parts = text.split(SEPARATOR)
            if (parts.size != 6 || parts[0] != SENSOR_PREFIX) return null
            val type = parts[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val wakeUp = when (parts[2]) {
                "w" -> true
                "n" -> false
                else -> return null
            }
            val ordinal = parts[3].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val name = unhex(parts[4]) ?: return null
            val vendor = unhex(parts[5]) ?: return null
            return Sensor(type, name, vendor, wakeUp, ordinal)
        }

        private const val HEX = "0123456789abcdef"

        private fun hex(text: String): String {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val out = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                out.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
            }
            return out.toString()
        }

        private fun unhex(text: String): String? {
            if (text.length % 2 != 0) return null
            val bytes = ByteArray(text.length / 2)
            for (i in bytes.indices) {
                val hi = HEX.indexOf(text[2 * i])
                val lo = HEX.indexOf(text[2 * i + 1])
                if (hi < 0 || lo < 0) return null
                bytes[i] = ((hi shl 4) or lo).toByte()
            }
            return String(bytes, Charsets.UTF_8)
        }
    }
}
