package dev.toolbox.feature.cellsignal

import android.os.Build
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularReading
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/*
 * 「离服务基站」：把时间提前量（TA）折算成到服务基站的直线距离。纯函数，单元测试覆盖。
 *
 * TA 是基站让手机提前多久发送，好抵消信号来回的传播时间；一档对应的往返时间固定，折半就是单程距离。
 * 只换算定义清楚的 LTE 和 GSM。NR 的 `getTimingAdvanceMicros()` 名字说是微秒，官方说明却是原始档位，
 * 一档多远还取决于子载波间隔（系统不告诉应用），所以只显示原始值。
 */
object TimingAdvanceMath {
    /** LTE 一档 = 16·Ts，Ts = 1/(15000×2048) s；单程距离 = c × 16Ts / 2（3GPP TS 36.213 §4.2.3）。 */
    const val LTE_STEP_M = 78.07

    /** GSM 一档 = 一个比特周期 48/13 µs；单程 = c × 3.6923 µs / 2（3GPP TS 45.010）。 */
    const val GSM_STEP_M = 553.46

    /** 信号回调那一路的 TA 只认这么新的：回调是「变了才报」，空闲后可能一直留着有连接时的旧值。 */
    const val SIGNAL_FRESH_NANOS = 30_000_000_000L

    /** 一档代表多远；只有 LTE、GSM 有定义，其余为 null。 */
    fun stepMeters(rat: CellRat): Double? = when (rat) {
        CellRat.LTE -> LTE_STEP_M
        CellRat.GSM -> GSM_STEP_M
        else -> null
    }

    /**
     * 系统给不给这种制式的 TA：LTE、GSM 一直给；NR 的 `getTimingAdvanceMicros()` 从 Android 14 起才有；
     * WCDMA、TD-SCDMA、CDMA 的信号里没有这一项。
     *
     * @param sdkInt 系统版本（`Build.VERSION.SDK_INT`）。
     */
    fun reportsTa(rat: CellRat, sdkInt: Int): Boolean = when (rat) {
        CellRat.LTE, CellRat.GSM -> true
        CellRat.NR -> sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        CellRat.WCDMA, CellRat.TDSCDMA, CellRat.CDMA -> false
    }

    /** TA 折算的单程距离（米）；NR 和其余制式为 null。 */
    fun distanceMeters(rat: CellRat, ta: Int): Double? = stepMeters(rat)?.let { ta * it }

    /**
     * 距离的显示：不到 1000 m 四舍五入到 10 m（「940」m）；否则保留一位小数（「2.3」km）。
     * 先按 10 m 取整再判断，999.9 m 写成「1.0」km 而不是「1000」m。
     */
    fun distanceText(meters: Double): TaDistanceText {
        val rounded = (meters / 10.0).roundToLong() * 10
        return if (rounded < 1000) {
            TaDistanceText(rounded.toString(), TaDistanceUnit.METER)
        } else {
            TaDistanceText(String.format(Locale.ROOT, "%.1f", meters / 1000.0), TaDistanceUnit.KILOMETER)
        }
    }
}

enum class TaDistanceUnit { METER, KILOMETER }

/** 一个距离的数字部分和单位（单位的文字在资源里）。 */
data class TaDistanceText(val number: String, val unit: TaDistanceUnit)

/**
 * 服务基站的 TA。
 *
 * @property rat [value] 的制式：LTE、GSM 时 [distanceMeters] 有值；只拿到 5G 的原始值时是 NR，[distanceMeters] 为 null。
 * @property value TA 的原始档位。
 * @property nrRaw 5G 一路的 TA 原始值（NSA 时和 LTE 的一起出现；只有 5G 时等于 [value]）。
 */
data class TaReading(val rat: CellRat, val value: Int, val distanceMeters: Double?, val nrRaw: Int?) {
    /** 一档多远，取整到米（「每档约 78 m」）；NR 为 null。 */
    val stepWholeMeters: Int? get() = TimingAdvanceMath.stepMeters(rat)?.roundToInt()

    /** 量化误差：半档，取整到米（「±39 m」）；NR 为 null。 */
    val errorWholeMeters: Int? get() = TimingAdvanceMath.stepMeters(rat)?.let { (it / 2).roundToInt() }

    /**
     * 卡片上的大数：TA 折算的距离；TA 为 0 时是「不到一档」（[TaHero.below]，写成「< 80」m）。
     * 没有距离（只有 5G 原始值）时为 null。
     */
    val hero: TaHero?
        get() {
            val meters = distanceMeters ?: return null
            val step = TimingAdvanceMath.stepMeters(rat) ?: return null
            return if (value == 0) {
                TaHero(TimingAdvanceMath.distanceText(step), below = true)
            } else {
                TaHero(TimingAdvanceMath.distanceText(meters), below = false)
            }
        }
}

/** 卡片上的大数。[below] 为 true 时意思是「不到 [text]」。 */
data class TaHero(val text: TaDistanceText, val below: Boolean)

/**
 * 服务基站的 TA，取值顺序：
 * 1. 小区列表里的服务小区（制式是 LTE 或 GSM）：每 3 秒主动向调制解调器要一次，没有连接时会如实变回空；
 * 2. 信号回调里的 LTE、再 GSM 一路，只认 [TimingAdvanceMath.SIGNAL_FRESH_NANOS] 之内的；按信号本身的时间
 *    （[CellularReading.signalsNanos]）算，服务状态变化发的读数时间戳是新的，带的却是旧信号，
 *    进页面时从系统缓存里拿到的信号也可能是几分钟前的；
 * 3. 都没有时，5G 一路的原始值（信号回调里的，或服务小区本身就是 NR 时它的），不换算距离。
 * 有距离时顺带填上 5G 一路的原始值（NSA）。
 *
 * @param nowNanos 现在的 `elapsedRealtimeNanos`；为 null 时不判过期（预览）。
 */
fun servingTa(reading: CellularReading?, serving: CellRow?, nowNanos: Long?): TaReading? {
    val fresh = reading != null && reading.state == CellState.IN_SERVICE &&
        (nowNanos == null || nowNanos - reading.signalsNanos <= TimingAdvanceMath.SIGNAL_FRESH_NANOS)
    val signals = if (fresh) reading.signals else emptyList()
    fun signalTa(rat: CellRat): Int? = signals.firstOrNull { it.rat == rat && it.timingAdvance != null }?.timingAdvance

    val nrRaw = signalTa(CellRat.NR) ?: serving?.takeIf { it.rat == CellRat.NR }?.timingAdvance
    val row = serving?.takeIf { it.rat == CellRat.LTE || it.rat == CellRat.GSM }
    val picked = row?.timingAdvance?.let { row.rat to it }
        ?: signalTa(CellRat.LTE)?.let { CellRat.LTE to it }
        ?: signalTa(CellRat.GSM)?.let { CellRat.GSM to it }
    if (picked != null) {
        val (rat, ta) = picked
        return TaReading(rat, ta, TimingAdvanceMath.distanceMeters(rat, ta), nrRaw)
    }
    return nrRaw?.let { TaReading(CellRat.NR, it, null, it) }
}

/** 「离服务基站」卡片主体显示哪一种。 */
enum class TaBody {
    /** 有距离：大数加明细。 */
    DISTANCE,

    /** 只有 5G 的原始值，不换算距离。 */
    NR_ONLY,

    /** 还没收到第一条读数：先不下「没报」的结论。 */
    WAITING,

    /** 收到过读数，但没有 TA。 */
    NONE,

    /** 现在连的是 3G 或 CDMA：系统根本不给 TA，传数据也不会有。 */
    UNSUPPORTED,

    /** 现在连的是 5G SA，系统是 Android 13 或更早：不给 5G 的 TA。 */
    NR_TOO_OLD,
}

/**
 * 卡片主体按 [CellSignalUiState.ta] 和有没有收到过读数选；小区列表里的 TA 不依赖信号读数，有它就显示距离。
 * 没有 TA 时看主读数那一路的制式：系统根本不给这种制式的 TA 就直说，不叫人去传数据。
 *
 * @param sdkInt 系统版本（`Build.VERSION.SDK_INT`）。
 */
fun taBody(state: CellSignalUiState, sdkInt: Int): TaBody {
    val ta = state.ta
    val rat = state.reading?.primary?.rat
    return when {
        ta?.hero != null -> TaBody.DISTANCE
        ta != null -> TaBody.NR_ONLY
        state.reading == null -> TaBody.WAITING
        rat == null || TimingAdvanceMath.reportsTa(rat, sdkInt) -> TaBody.NONE
        rat == CellRat.NR -> TaBody.NR_TOO_OLD
        else -> TaBody.UNSUPPORTED
    }
}
