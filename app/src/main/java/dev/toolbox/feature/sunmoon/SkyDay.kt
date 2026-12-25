package dev.toolbox.feature.sunmoon

import kotlin.math.abs

/** 一段时间（epoch 毫秒）。 */
internal data class TimeWindow(val startMillis: Long, val endMillis: Long) {
    val durationMillis: Long get() = endMillis - startMillis
}

/** 这一天里天体和地平线的关系。 */
internal enum class DayKind {
    /** 有升有落（或者只升、只落）。 */
    RISES_OR_SETS,

    /** 整天在地平线上（极昼）。 */
    ALWAYS_UP,

    /** 整天在地平线下（极夜；月亮也会有整天不出来的日子）。 */
    ALWAYS_DOWN,
}

/**
 * 太阳这一天（当地日期的 0 点到次日 0 点）的各个时刻，epoch 毫秒；这一天里没有发生的为 null。
 *
 * @property rise 日出、[set] 日落：太阳中心在地平线下 50′（[Astro.SUN_HORIZON_DEG]）。
 *   一天里有两次日落时（日落逐日提前、跨过 0 点的那天），取日出以后的那次。
 * @property turns 这一天里全部的日出、日落，按先后排。
 * @property daylightMillis 太阳在这条线上方的总时长（白天时长）。
 * @property noon 正午（上中天：时角为 0），[noonAltitudeDeg] 是这时看到的高度角（含折射）。
 * @property civil 民用晨昏（中心 −6°）：start 是晨光始、end 是昏影终；[nautical] −12°、[astronomical] −18° 同理。
 *   早上没有穿过（整夜都没暗到这个程度、或者整天都在这个高度以下）时对应的一端为 null。
 * @property goldenMorning 早上的黄金时刻：太阳在 −4° 到 +6° 之间；[goldenEvening] 是傍晚的。
 */
internal data class SunDay(
    val kind: DayKind,
    val rise: Long?,
    val set: Long?,
    val turns: List<HorizonTurn>,
    val daylightMillis: Long,
    val noon: Long?,
    val noonAltitudeDeg: Double?,
    val civil: Twilight,
    val nautical: Twilight,
    val astronomical: Twilight,
    val goldenMorning: TimeWindow?,
    val goldenEvening: TimeWindow?,
)

/** 穿过地平线的一刻：[rising] 是升，不然是落。 */
internal data class HorizonTurn(val timeMillis: Long, val rising: Boolean)

/** 晨光始（[dawn]）和昏影终（[dusk]）。 */
internal data class Twilight(val dawn: Long?, val dusk: Long?)

/** 月亮这一天的升落：月亮上沿在地平线上（含折射）。每天约晚 50 分钟，所以常有一天只升不落或只落不升。 */
internal data class MoonDay(val kind: DayKind, val rise: Long?, val set: Long?)

/**
 * 一天里等间隔的几何高度角（度，已含周日视差、不含折射），画整天不落时的起伏用。
 * [fractions] 是每个采样点在这一天里的位置 0..1，和 [altitudes] 一一对应。
 */
internal class AltitudeCurve(val fractions: FloatArray, val altitudes: FloatArray) {
    val size: Int get() = altitudes.size

    /** 这一天的 [fraction] 处的高度角：相邻两个采样之间按直线算，超出两头时取两头的值。不能是空的曲线。 */
    fun altitudeAt(fraction: Float): Float {
        val i = fractions.indexOfFirst { it >= fraction }
        if (i < 0) return altitudes.last()
        if (i == 0) return altitudes.first()
        val share = (fraction - fractions[i - 1]) / (fractions[i] - fractions[i - 1])
        return altitudes[i - 1] + (altitudes[i] - altitudes[i - 1]) * share
    }

    companion object {
        val EMPTY = AltitudeCurve(FloatArray(0), FloatArray(0))
    }
}

/** 某一时刻的样子：方位、看到的高度角（含折射）。 */
internal data class BodyNow(val azimuthDeg: Double, val altitudeDeg: Double)

/** 月亮此刻：位置、照亮情况、地心距离。 */
internal data class MoonNow(val position: BodyNow, val illumination: Illumination, val distanceKm: Double)

/**
 * 按当地一天搜索升落、晨昏等时刻：先每 10 分钟算一次高度角，相邻两次跨过某个高度的，再用二分法细化到 1 秒以内。
 * 10 分钟里太阳最多走 2.5°、月亮 3° 左右，不会在两个采样之间一升一落而漏掉（极地附近擦着地平线的情况除外，
 * 那时差别只有几分钟）。
 */
internal object SkyDays {
    const val STEP_MILLIS = 10 * 60_000L
    private const val PRECISION_MILLIS = 1_000L

    /** 黄金时刻的高度范围（摄影里常用的定义）。 */
    const val GOLDEN_LOW_DEG = -4.0
    const val GOLDEN_HIGH_DEG = 6.0

    /** 一段黄金时刻首尾的高度差在这个范围内，视为先升后降（中间到顶），早上、傍晚都算它。 */
    private const val GOLDEN_DIRECTION_DEG = 1.0
    const val CIVIL_DEG = -6.0
    const val NAUTICAL_DEG = -12.0
    const val ASTRONOMICAL_DEG = -18.0

    class Samples(val times: LongArray, val values: DoubleArray) {
        val start: Long get() = times.first()
        val end: Long get() = times.last()
    }

    data class Crossing(val timeMillis: Long, val rising: Boolean)

    fun sample(startMillis: Long, endMillis: Long, f: (Long) -> Double, step: Long = STEP_MILLIS): Samples {
        require(endMillis > startMillis) { "时间段为空" }
        val n = ((endMillis - startMillis + step - 1) / step).toInt()
        val times = LongArray(n + 1) { i -> minOf(startMillis + i * step, endMillis) }
        return Samples(times, DoubleArray(n + 1) { f(times[it]) })
    }

    /** 采样之间穿过 [level] 的时刻，按时间排序。 */
    fun crossings(s: Samples, level: Double, f: (Long) -> Double): List<Crossing> = buildList {
        for (i in 1 until s.times.size) {
            val above0 = s.values[i - 1] >= level
            val above1 = s.values[i] >= level
            if (above0 != above1) add(Crossing(refine(f, s.times[i - 1], s.times[i], level, above0), rising = above1))
        }
    }

    private fun refine(f: (Long) -> Double, t0: Long, t1: Long, level: Double, aboveAtStart: Boolean): Long {
        var a = t0
        var b = t1
        while (b - a > PRECISION_MILLIS) {
            val mid = (a + b) / 2
            if ((f(mid) >= level) == aboveAtStart) a = mid else b = mid
        }
        return (a + b) / 2
    }

    /**
     * 这一天里 [inside] 成立的各段时间：以 [levels] 的全部穿越时刻切开，每段取中点判断，相邻的段合并。
     * 一天开头、结尾就在范围里的段从 0 点算起、到 24 点为止。
     */
    fun windows(s: Samples, f: (Long) -> Double, levels: List<Double>, inside: (Double) -> Boolean): List<TimeWindow> {
        val cuts = levels.flatMap { level -> crossings(s, level, f).map { it.timeMillis } }.sorted()
        val bounds = buildList {
            add(s.start)
            addAll(cuts)
            add(s.end)
        }
        val result = mutableListOf<TimeWindow>()
        for (i in 1 until bounds.size) {
            val a = bounds[i - 1]
            val b = bounds[i]
            if (b <= a || !inside(f((a + b) / 2))) continue
            val last = result.lastOrNull()
            if (last != null && last.endMillis == a) result[result.size - 1] = last.copy(endMillis = b) else result.add(TimeWindow(a, b))
        }
        return result
    }

    fun sunHorizontal(epochMillis: Long, latitudeDeg: Double, longitudeDeg: Double): Horizontal {
        val jd = Astro.julianDay(epochMillis)
        return Astro.toHorizontal(Astro.sun(jd).equatorial, jd, latitudeDeg, longitudeDeg)
    }

    fun moonHorizontal(epochMillis: Long, latitudeDeg: Double, longitudeDeg: Double): Horizontal {
        val jd = Astro.julianDay(epochMillis)
        return Astro.toHorizontal(Astro.moon(jd).equatorial, jd, latitudeDeg, longitudeDeg)
    }

    fun sunNow(epochMillis: Long, latitudeDeg: Double, longitudeDeg: Double): BodyNow {
        val h = sunHorizontal(epochMillis, latitudeDeg, longitudeDeg)
        return BodyNow(h.azimuthDeg, Astro.apparentAltitude(h.altitudeDeg))
    }

    fun moonNow(epochMillis: Long, latitudeDeg: Double, longitudeDeg: Double): MoonNow {
        val jd = Astro.julianDay(epochMillis)
        val t = Astro.ttCenturies(jd)
        val moon = Astro.moonAt(t)
        val h = Astro.toHorizontal(moon.equatorial, jd, latitudeDeg, longitudeDeg)
        return MoonNow(
            position = BodyNow(h.azimuthDeg, Astro.apparentAltitude(h.altitudeDeg)),
            illumination = Astro.illumination(Astro.sunAt(t), moon),
            distanceKm = moon.equatorial.distanceKm,
        )
    }

    /** 太阳在 [startMillis, endMillis)（当地的一天）里的各个时刻，以及画图用的高度曲线。 */
    fun sunDay(startMillis: Long, endMillis: Long, latitudeDeg: Double, longitudeDeg: Double): Pair<SunDay, AltitudeCurve> {
        val alt = { t: Long -> sunHorizontal(t, latitudeDeg, longitudeDeg).altitudeDeg }
        val s = sample(startMillis, endMillis, alt)
        val horizon = crossings(s, Astro.SUN_HORIZON_DEG, alt)
        val kind = kindOf(horizon, s.values.first() >= Astro.SUN_HORIZON_DEG)
        val daylight = windows(s, alt, listOf(Astro.SUN_HORIZON_DEG)) { it >= Astro.SUN_HORIZON_DEG }.sumOf { it.durationMillis }

        val noon = upperTransit(startMillis, endMillis, longitudeDeg)
        val golden = windows(s, alt, listOf(GOLDEN_LOW_DEG, GOLDEN_HIGH_DEG)) { it in GOLDEN_LOW_DEG..GOLDEN_HIGH_DEG }
        // 早上、傍晚按太阳在这段里是升还是降来分，不按钟点：手机时区和所在地的经度对不上时，
        // 当地的傍晚可能落在手机时间的上午。太阳整天都没升到 6°（高纬度的冬天）时，同一段先升后降，既是早上也是傍晚
        val rise = horizon.firstOrNull { it.rising }?.timeMillis
        val sets = horizon.filter { !it.rising }.map { it.timeMillis }
        val climb = { w: TimeWindow -> alt(w.endMillis) - alt(w.startMillis) }
        val day = SunDay(
            kind = kind,
            rise = rise,
            set = sets.firstOrNull { rise != null && it > rise } ?: sets.firstOrNull(),
            turns = horizon.map { HorizonTurn(it.timeMillis, it.rising) },
            daylightMillis = daylight,
            noon = noon,
            noonAltitudeDeg = noon?.let { Astro.apparentAltitude(alt(it)) },
            civil = twilight(s, CIVIL_DEG, alt),
            nautical = twilight(s, NAUTICAL_DEG, alt),
            astronomical = twilight(s, ASTRONOMICAL_DEG, alt),
            goldenMorning = golden.firstOrNull { climb(it) > -GOLDEN_DIRECTION_DEG },
            goldenEvening = golden.lastOrNull { climb(it) < GOLDEN_DIRECTION_DEG },
        )
        return day to curve(s)
    }

    /** 月亮这一天的升落和高度曲线。 */
    fun moonDay(startMillis: Long, endMillis: Long, latitudeDeg: Double, longitudeDeg: Double): Pair<MoonDay, AltitudeCurve> {
        val alt = { t: Long -> moonHorizontal(t, latitudeDeg, longitudeDeg).altitudeDeg }
        val s = sample(startMillis, endMillis, alt)
        // 上沿碰到（含折射的）地平线：中心的视高度 = −(34′ + 视半径)。视半径一天里变化不到 1%，取这一天中午的值，差别不到一秒
        val middle = Astro.moon(Astro.julianDay((startMillis + endMillis) / 2))
        val level = -(Astro.REFRACTION_AT_HORIZON_DEG + Astro.moonSemidiameterDeg(middle.equatorial.distanceKm))
        val horizon = crossings(s, level, alt)
        val day = MoonDay(
            kind = kindOf(horizon, s.values.first() >= level),
            rise = horizon.firstOrNull { it.rising }?.timeMillis,
            set = horizon.firstOrNull { !it.rising }?.timeMillis,
        )
        return day to curve(s)
    }

    /** 正午：太阳时角从负变正（上中天）。没有发生时为 null（不会出现，除非这一天不到 24 小时又恰好错过）。 */
    fun upperTransit(startMillis: Long, endMillis: Long, longitudeDeg: Double): Long? {
        val ha = { t: Long ->
            val jd = Astro.julianDay(t)
            Astro.hourAngleDeg(Astro.sun(jd).equatorial, jd, longitudeDeg)
        }
        val s = sample(startMillis, endMillis, ha)
        for (i in 1 until s.times.size) {
            val a = s.values[i - 1]
            val b = s.values[i]
            // 跳过 +180 → −180 的折返（下中天）
            if (a < 0 && b >= 0 && abs(b - a) < 90.0) return refine(ha, s.times[i - 1], s.times[i], 0.0, aboveAtStart = false)
        }
        return null
    }

    private fun twilight(s: Samples, level: Double, f: (Long) -> Double): Twilight {
        val c = crossings(s, level, f)
        return Twilight(dawn = c.firstOrNull { it.rising }?.timeMillis, dusk = c.lastOrNull { !it.rising }?.timeMillis)
    }

    private fun kindOf(horizon: List<Crossing>, upAtStart: Boolean): DayKind = when {
        horizon.isNotEmpty() -> DayKind.RISES_OR_SETS
        upAtStart -> DayKind.ALWAYS_UP
        else -> DayKind.ALWAYS_DOWN
    }

    private fun curve(s: Samples): AltitudeCurve {
        val span = (s.end - s.start).toFloat()
        return AltitudeCurve(
            fractions = FloatArray(s.times.size) { (s.times[it] - s.start) / span },
            altitudes = FloatArray(s.values.size) { s.values[it].toFloat() },
        )
    }
}

/** 月相的八个名字。主要月相（朔、上弦、望、下弦）只在前后约 12 小时内这样叫，其余是蛾眉、盈凸、亏凸、残月。 */
internal enum class MoonPhase {
    NEW, WAXING_CRESCENT, FIRST_QUARTER, WAXING_GIBBOUS, FULL, WANING_GIBBOUS, LAST_QUARTER, WANING_CRESCENT;

    companion object {
        /** 黄经差离 0 / 90 / 180 / 270° 不到这么多时用主要月相的名字：月亮每天比太阳多走约 12.2°，约 ±12 小时。 */
        const val PRINCIPAL_HALF_WIDTH_DEG = 6.0

        fun of(elongationDeg: Double): MoonPhase {
            val e = Astro.normalize(elongationDeg)
            fun near(target: Double) = abs(Astro.normalize180(e - target)) <= PRINCIPAL_HALF_WIDTH_DEG
            return when {
                near(0.0) -> NEW
                near(90.0) -> FIRST_QUARTER
                near(180.0) -> FULL
                near(270.0) -> LAST_QUARTER
                e < 90.0 -> WAXING_CRESCENT
                e < 180.0 -> WAXING_GIBBOUS
                e < 270.0 -> WANING_GIBBOUS
                else -> WANING_CRESCENT
            }
        }
    }
}
