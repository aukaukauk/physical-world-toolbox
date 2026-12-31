package dev.toolbox.core.source.battery

import android.os.BatteryManager
import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.SourceInfo
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * 电池数据源的纯逻辑：系统给的整数 → 带单位的读数、中文标签。不碰 Android 对象，单元测试覆盖。
 * 用到的 BatteryManager 常量都是编译期常量，测试里可以直接用。
 */

// ── 充电状态、电源、健康 ──

/** 充电状态（`BatteryManager.EXTRA_STATUS`）。 */
enum class BatteryStatus(@StringRes val label: Int) {
    CHARGING(R.string.source_battery_status_charging),
    DISCHARGING(R.string.source_battery_status_discharging),
    NOT_CHARGING(R.string.source_battery_status_not_charging),
    FULL(R.string.source_battery_status_full),
    UNKNOWN(R.string.source_battery_status_unknown),
    ;

    companion object {
        fun fromAndroid(value: Int): BatteryStatus = when (value) {
            BatteryManager.BATTERY_STATUS_CHARGING -> CHARGING
            BatteryManager.BATTERY_STATUS_DISCHARGING -> DISCHARGING
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> NOT_CHARGING
            BatteryManager.BATTERY_STATUS_FULL -> FULL
            else -> UNKNOWN
        }
    }
}

/** 接的是什么电源（`BatteryManager.EXTRA_PLUGGED`，按位）。没接是 [NONE]。 */
enum class BatteryPlugged(@StringRes val label: Int) {
    NONE(R.string.source_battery_plugged_none),
    AC(R.string.source_battery_plugged_ac),
    USB(R.string.source_battery_plugged_usb),
    WIRELESS(R.string.source_battery_plugged_wireless),
    DOCK(R.string.source_battery_plugged_dock),
    OTHER(R.string.source_battery_plugged_other),
    ;

    companion object {
        /** `BATTERY_PLUGGED_DOCK` 是 API 33 才有的常量，这里写数值，免得低版本上引用新常量。 */
        const val PLUGGED_DOCK = 8

        /** 按位：同时有几位时按交流、USB、无线、底座的顺序取第一个；不认识的位是 [OTHER]。 */
        fun fromAndroid(value: Int): BatteryPlugged = when {
            value == 0 -> NONE
            value and BatteryManager.BATTERY_PLUGGED_AC != 0 -> AC
            value and BatteryManager.BATTERY_PLUGGED_USB != 0 -> USB
            value and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> WIRELESS
            value and PLUGGED_DOCK != 0 -> DOCK
            else -> OTHER
        }
    }
}

/** 电池健康（`BatteryManager.EXTRA_HEALTH`）。 */
enum class BatteryHealth(@StringRes val label: Int) {
    GOOD(R.string.source_battery_health_good),
    OVERHEAT(R.string.source_battery_health_overheat),
    DEAD(R.string.source_battery_health_dead),
    OVER_VOLTAGE(R.string.source_battery_health_over_voltage),
    FAILURE(R.string.source_battery_health_failure),
    COLD(R.string.source_battery_health_cold),
    UNKNOWN(R.string.source_battery_health_unknown),
    ;

    companion object {
        fun fromAndroid(value: Int): BatteryHealth = when (value) {
            BatteryManager.BATTERY_HEALTH_GOOD -> GOOD
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> OVERHEAT
            BatteryManager.BATTERY_HEALTH_DEAD -> DEAD
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> OVER_VOLTAGE
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> FAILURE
            BatteryManager.BATTERY_HEALTH_COLD -> COLD
            else -> UNKNOWN
        }
    }
}

// ── 广播里的电池状态 ──

/**
 * 电池广播（`ACTION_BATTERY_CHANGED`）里的一份状态。系统没给或给的值不合理的项为 null，页面写「—」。
 *
 * @property levelPercent 电量，0–100。
 * @property voltageVolts 电压（V）。
 * @property temperatureCelsius 电池温度（°C）。
 * @property technology 电池类型（「Li-ion」「Li-poly」），系统原样给的字符串。
 * @property cycleCount 充放电循环次数；Android 14 起才有，低版本为 null。
 * @property maxChargingMicroAmps 充电器声明能给的最大电流（µA），广播里的 `max_charging_current`。
 *   不是公开 API 里的常量，多数机型接着电源时有，没接电源、本机不报或报 0 时为 null。
 * @property maxChargingMicroVolts 充电器声明的最大电压（µV），`max_charging_voltage`，同上。
 */
data class BatteryState(
    val levelPercent: Int? = null,
    val status: BatteryStatus? = null,
    val plugged: BatteryPlugged? = null,
    val health: BatteryHealth? = null,
    val voltageVolts: Float? = null,
    val temperatureCelsius: Float? = null,
    val technology: String? = null,
    val cycleCount: Int? = null,
    val maxChargingMicroAmps: Int? = null,
    val maxChargingMicroVolts: Int? = null,
) {
    companion object {
        val UNKNOWN = BatteryState()
    }
}

/** 电池数据源的一条读数。 */
data class BatteryReading(
    /** 电流（mA），充电为正、放电为负（见 [BatteryCurrent]）；本机不上报电流时为 null。 */
    val currentMilliAmps: Float?,
    val state: BatteryState,
    override val timestampNanos: Long,
    /** 电量计的剩余电荷（µAh，`BATTERY_PROPERTY_CHARGE_COUNTER`）；本机不报时为 null。个别机型报的是 mAh。 */
    val chargeCounterMicroAmpHours: Int? = null,
    /** 系统估的充满还要多久（ms，`BatteryManager.computeChargeTimeRemaining()`）；不在充电或系统算不出时为 null。 */
    val chargeTimeRemainingMillis: Long? = null,
) : Reading {
    /** 功率（W），见 [BatteryMath.powerWatts]。 */
    val powerWatts: Float? get() = BatteryMath.powerWatts(state.voltageVolts, currentMilliAmps)
}

/** 每秒读一次的两项计数：电量计剩余电荷和系统估的充满时间。没有的为 null。 */
data class BatteryCounters(
    val chargeCounterMicroAmpHours: Int? = null,
    val chargeTimeRemainingMillis: Long? = null,
) {
    companion object {
        val NONE = BatteryCounters()
    }
}

/** 电池没有型号、厂商可报，两项都是空字符串。 */
data class BatteryInfo(override val name: String = "", override val vendor: String = "") : SourceInfo

object BatteryMath {

    /** 循环次数的 extra（`BatteryManager.EXTRA_CYCLE_COUNT`，API 34）。写字面值，免得引用新常量。 */
    const val EXTRA_CYCLE_COUNT = "android.os.extra.CYCLE_COUNT"

    /** 循环次数从这个系统版本起才有（Android 14）。 */
    const val CYCLE_COUNT_SDK = 34

    /** 充电器最大电流、最大电压的 extra。系统一直在发，但常量没有公开，写字面值。 */
    const val EXTRA_MAX_CHARGING_CURRENT = "max_charging_current"
    const val EXTRA_MAX_CHARGING_VOLTAGE = "max_charging_voltage"

    /** 温度在这个范围（°C）之外当作没有上报（有的机型没有温度传感器时报 0 或一个极端值）。 */
    private const val MIN_CELSIUS = -40f
    private const val MAX_CELSIUS = 100f

    /**
     * 电压：文档说是毫伏。个别机型报伏或微伏，按数值大小认：小于 100 当作伏，10 万以上当作微伏。
     * 0 和负数是没有上报。
     */
    fun voltageVolts(raw: Int): Float? = when {
        raw <= 0 -> null
        raw < 100 -> raw.toFloat()
        raw < 100_000 -> raw / 1000f
        else -> raw / 1_000_000f
    }

    /** 温度：系统给的是 0.1 °C 的整数。超出 −40 到 100 °C 的当作没有上报。 */
    fun temperatureCelsius(tenths: Int): Float? {
        val c = tenths / 10f
        return if (c < MIN_CELSIUS || c > MAX_CELSIUS) null else c
    }

    /** 电量百分比：level / scale；scale 没给（≤ 0）时按 100 算，结果夹到 0–100。level 为负是没有上报。 */
    fun levelPercent(level: Int, scale: Int): Int? {
        if (level < 0) return null
        val s = if (scale > 0) scale else 100
        return (level * 100f / s).roundToInt().coerceIn(0, 100)
    }

    /**
     * 功率（W）= 电压 × 电流，取绝对值：充电、放电都写正数，方向看电流的正负号。两者缺一个就没有。
     */
    fun powerWatts(volts: Float?, milliAmps: Float?): Float? {
        if (volts == null || milliAmps == null) return null
        val w = abs(volts * milliAmps / 1000f)
        return if (w.isFinite()) w else null
    }

    /**
     * 从电池广播的 extras 读出状态。
     *
     * @param int 取一个整数 extra；没有这个 extra 时返回 null（温度可以是负数，不能用 −1 表示没有）。
     * @param string 取一个字符串 extra。
     * @param sdkInt 当前系统版本（`Build.VERSION.SDK_INT`），决定读不读循环次数。
     */
    fun parseState(int: (String) -> Int?, string: (String) -> String?, sdkInt: Int): BatteryState {
        val level = int(BatteryManager.EXTRA_LEVEL)
        return BatteryState(
            levelPercent = level?.let { levelPercent(it, int(BatteryManager.EXTRA_SCALE) ?: 100) },
            status = int(BatteryManager.EXTRA_STATUS)?.let(BatteryStatus::fromAndroid),
            plugged = int(BatteryManager.EXTRA_PLUGGED)?.takeIf { it >= 0 }?.let(BatteryPlugged::fromAndroid),
            health = int(BatteryManager.EXTRA_HEALTH)?.let(BatteryHealth::fromAndroid),
            voltageVolts = int(BatteryManager.EXTRA_VOLTAGE)?.let(::voltageVolts),
            temperatureCelsius = int(BatteryManager.EXTRA_TEMPERATURE)?.let(::temperatureCelsius),
            technology = string(BatteryManager.EXTRA_TECHNOLOGY)?.trim()?.takeIf { it.isNotEmpty() },
            cycleCount = if (sdkInt >= CYCLE_COUNT_SDK) int(EXTRA_CYCLE_COUNT)?.takeIf { it >= 0 } else null,
            maxChargingMicroAmps = int(EXTRA_MAX_CHARGING_CURRENT)?.takeIf { it > 0 },
            maxChargingMicroVolts = int(EXTRA_MAX_CHARGING_VOLTAGE)?.takeIf { it > 0 },
        )
    }

    /**
     * 两项计数的原始值 → [BatteryCounters]。
     *
     * @param chargeCounter `getIntProperty(BATTERY_PROPERTY_CHARGE_COUNTER)`：不支持时是 `Int.MIN_VALUE` 或 0，都当没有。
     * @param chargeTimeRemaining `computeChargeTimeRemaining()`：算不出时是 −1；0 也当没有（页面不写「还要 0 分钟」）。
     */
    fun counters(chargeCounter: Int?, chargeTimeRemaining: Long?): BatteryCounters = BatteryCounters(
        chargeCounterMicroAmpHours = chargeCounter?.takeIf { it > 0 },
        chargeTimeRemainingMillis = chargeTimeRemaining?.takeIf { it > 0 },
    )
}

// ── 电流的单位和正负号 ──

/** 电流的方向，从充电状态和电源推断。 */
enum class CurrentDirection { CHARGING, DISCHARGING, UNKNOWN }

/** 系统给的电流整数是什么单位。 */
enum class CurrentUnit { MICRO, MILLI }

/**
 * 本机电流的约定（单位、正负号），从读数里一点点认出来。同一台机器不会变，所以数据源在多次订阅之间保留它。
 *
 * @property unit 已经认定的单位；null 是还没认定。
 * @property milliStreak 没认定单位时，连续几条「放电、数值又小到只能是毫安」的读数。
 * @property inverted 本机放电时报正数（和文档相反）；null 是还没见过足够大的放电读数。
 * @property dischargeStreak 连续几条放电读数的正负号都和 [inverted] 一致。
 * @property chargeStreak 之后连续几条充电读数的正负号都和放电时相反。
 */
data class CurrentConvention(
    val unit: CurrentUnit? = null,
    val milliStreak: Int = 0,
    val inverted: Boolean? = null,
    val dischargeStreak: Int = 0,
    val chargeStreak: Int = 0,
) {
    /**
     * 充电、放电报的正负号相反，而且都稳定了一阵：正负号可信，以后充电时也照着它写，[inverted] 不再改。
     * 不管充放电都报同一个符号的机器（模拟器）永远到不了这里。
     */
    val signTrusted: Boolean
        get() = dischargeStreak >= BatteryCurrent.SIGN_STREAK && chargeStreak >= BatteryCurrent.SIGN_STREAK
}

/** 换算结果：电流（mA，充电为正、放电为负；不支持时为 null）和更新后的约定。 */
data class NormalizedCurrent(val milliAmps: Float?, val convention: CurrentConvention)

/**
 * `BATTERY_PROPERTY_CURRENT_NOW` 的换算。纯函数，单元测试覆盖。
 *
 * 文档说这个值是微安、充电为正，但各厂商不统一：有的报毫安，有的正负号相反。这里的推断规则：
 *
 * **单位看大小。**
 * - 绝对值 ≥ [MICRO_AMP_FLOOR]（2 万）一定是微安：按毫安算就是 20 A 以上，手机电池到不了。
 *   见过一次就认定微安，以后都按微安算（认定的毫安也改过来）。
 * - 没认定时，小于 2 万的值：放电（没接电源）时按毫安算——屏幕亮着放电至少几十毫安，微安的机器报不出这么小的数；
 *   连续 [MILLI_AMP_STREAK] 条这样的读数就认定毫安（只看一条的话，拔掉充电器的那一下电流正好过零，会误判）。
 *   充电时也先按毫安算（充电电流一般也有几百毫安），但不拿来认定：充电器和耗电差不多时，电池电流可以很小。
 *   方向不明（充满、接着电源但没在充）时电流本来就接近 0，按文档的微安算。
 *
 * **正负号看充电状态。**
 * - 放电（没接电源，或系统说在放电）：负数。顺便记下本机放电时报的是正还是负（|I| ≥ [SIGN_EVIDENCE_MILLIAMPS] 才算数）。
 * - 充电：正数。正负号可信（[CurrentConvention.signTrusted]）以后照记下的约定，耗电比充电器给的还多时是负数；
 *   可信之前不照约定：约定认错一次（模拟器不管充放电都报 +900000）充电就会一直显示成负数。
 * - 方向不明（充满、接着电源但没在充，电流在 0 上下）：照记下的约定；没有约定时照文档（原样）。
 *
 * 0 就是 0。[UNSUPPORTED]（`Int.MIN_VALUE`，本机不上报）给 null，约定不变。
 */
object BatteryCurrent {
    /** 本机不上报电流时 `getIntProperty` 返回的值。 */
    const val UNSUPPORTED = Int.MIN_VALUE

    /** 绝对值到这里一定是微安。 */
    const val MICRO_AMP_FLOOR = 20_000L

    /** 连续这么多条放电时的小数值就认定毫安。 */
    const val MILLI_AMP_STREAK = 3

    /** 放电电流至少这么大（mA）才拿来认正负号，接近 0 的读数不算。 */
    const val SIGN_EVIDENCE_MILLIAMPS = 10f

    /**
     * 正负号连续这么多条不变才算稳定（平时约 5 秒）：插上、拔掉充电器以后，电流值要过一会儿才跟上充电状态，
     * 那几条的正负号对不上。
     */
    const val SIGN_STREAK = 20

    /** 电流方向：没接电源一定是放电；接着电源时看系统报的充电状态。 */
    fun direction(status: BatteryStatus?, plugged: BatteryPlugged?): CurrentDirection = when {
        plugged == BatteryPlugged.NONE -> CurrentDirection.DISCHARGING
        status == BatteryStatus.CHARGING -> CurrentDirection.CHARGING
        status == BatteryStatus.DISCHARGING -> CurrentDirection.DISCHARGING
        else -> CurrentDirection.UNKNOWN
    }

    fun normalize(raw: Int, direction: CurrentDirection, convention: CurrentConvention): NormalizedCurrent {
        if (raw == UNSUPPORTED) return NormalizedCurrent(null, convention)
        val magnitude = abs(raw.toLong())
        var next = convention
        val unit = when {
            magnitude >= MICRO_AMP_FLOOR -> {
                next = next.copy(unit = CurrentUnit.MICRO, milliStreak = 0)
                CurrentUnit.MICRO
            }
            convention.unit != null -> convention.unit
            magnitude > 0 && direction == CurrentDirection.DISCHARGING -> {
                val streak = convention.milliStreak + 1
                next = next.copy(
                    unit = if (streak >= MILLI_AMP_STREAK) CurrentUnit.MILLI else null,
                    milliStreak = streak,
                )
                CurrentUnit.MILLI
            }
            else -> {
                next = next.copy(milliStreak = 0)
                if (magnitude > 0 && direction == CurrentDirection.CHARGING) CurrentUnit.MILLI else CurrentUnit.MICRO
            }
        }
        val asReported = when (unit) {
            CurrentUnit.MICRO -> raw / 1000f
            CurrentUnit.MILLI -> raw.toFloat()
        }
        val size = abs(asReported)
        if (size >= SIGN_EVIDENCE_MILLIAMPS && !next.signTrusted) next = next.withSign(raw > 0, direction)
        val signed = when (direction) {
            CurrentDirection.DISCHARGING -> -size
            CurrentDirection.CHARGING -> if (!next.signTrusted) size else if (next.inverted == true) -asReported else asReported
            CurrentDirection.UNKNOWN -> if (next.inverted == true) -asReported else asReported
        }
        // 不写「−0」
        return NormalizedCurrent(if (signed == 0f) 0f else signed, next)
    }

    /** 又见到一条够大的读数，[positive] 是它原来的正负号。 */
    private fun CurrentConvention.withSign(positive: Boolean, direction: CurrentDirection): CurrentConvention = when (direction) {
        CurrentDirection.DISCHARGING ->
            if (inverted == positive) copy(dischargeStreak = dischargeStreak + 1) else copy(inverted = positive, dischargeStreak = 1, chargeStreak = 0)
        CurrentDirection.CHARGING ->
            if (dischargeStreak >= SIGN_STREAK && inverted != positive) copy(chargeStreak = chargeStreak + 1) else copy(chargeStreak = 0)
        CurrentDirection.UNKNOWN -> this
    }
}

/**
 * 有状态的换算器：数据源持有一个，跨订阅保留本机的约定。页面和录制可能各有一条轮询协程在用。
 *
 * @param onChange 约定变了（认定了单位、正负号）时回调，数据源用它打日志。
 */
class CurrentNormalizer(
    initial: CurrentConvention = CurrentConvention(),
    private val onChange: (CurrentConvention) -> Unit = {},
) {
    var convention: CurrentConvention = initial
        private set

    @Synchronized
    fun next(raw: Int, state: BatteryState): Float? {
        val result = BatteryCurrent.normalize(raw, BatteryCurrent.direction(state.status, state.plugged), convention)
        val before = convention
        convention = result.convention
        if (before.unit != convention.unit || before.inverted != convention.inverted) onChange(convention)
        return result.milliAmps
    }
}
