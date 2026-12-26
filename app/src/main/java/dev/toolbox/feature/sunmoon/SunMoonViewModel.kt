package dev.toolbox.feature.sunmoon

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** 页面上看哪一个。 */
internal enum class SkyBody { SUN, MOON }

/** 位置从哪来、到了没有。 */
internal sealed interface PlaceState {
    /** 还没开始拿（没有权限、定位开关关着，或者页面还没展开）。 */
    data object Waiting : PlaceState

    data object Locating : PlaceState

    data class Located(val latitude: Double, val longitude: Double, val accuracyMeters: Float?) : PlaceState

    /** 定位没有返回结果（超时、没有可用的定位方式）。 */
    data object Unavailable : PlaceState
}

/**
 * 选定那一天（当地日期）的结果：和具体时刻无关，换日期、换地点、换时区时才重算。
 *
 * @property nextSunrise 次日的日出，[nextSunset] 是次日的第一次日落：今天的已经过了，倒计时就数到它。没有时为 null。
 */
internal data class SkyDayReport(
    val dayStartMillis: Long,
    val dayEndMillis: Long,
    val sun: SunDay,
    val sunCurve: AltitudeCurve,
    val moon: MoonDay,
    val nextSunrise: Long?,
    val nextSunset: Long?,
)

/**
 * 显示的那一刻：太阳、月亮的位置和月相。
 *
 * @property moonAgeDays 距上一次新月的天数。
 */
internal data class SkyMoment(
    val sun: BodyNow,
    val moon: MoonNow,
    val moonAgeDays: Double,
    val nextFullMillis: Long,
    val nextNewMillis: Long,
) {
    val moonPhase: MoonPhase get() = MoonPhase.of(moon.illumination.elongationDeg)
}

/**
 * 太阳 / 月亮的界面状态（纯数据）。
 *
 * @property moment 显示的时刻（手机时区）：平时是现在，锁定后停在锁定那一刻；换了日期时是那一天的同一个钟点。
 * @property day 选定那一天的升落、晨昏；还没有位置时为 null。
 * @property now [moment] 那一刻的位置和月相；还没有位置时为 null。
 */
internal data class SunMoonUiState(
    val body: SkyBody = SkyBody.SUN,
    val place: PlaceState = PlaceState.Waiting,
    val moment: ZonedDateTime? = null,
    val dateOffsetDays: Int = 0,
    val locked: Boolean = false,
    val day: SkyDayReport? = null,
    val now: SkyMoment? = null,
) {
    /** 显示的时刻在这一天里的位置 0..1（画曲线上的标记用）。 */
    val dayFraction: Float?
        get() {
            val d = day ?: return null
            val m = moment ?: return null
            val t = m.toInstant().toEpochMilli()
            return ((t - d.dayStartMillis).toDouble() / (d.dayEndMillis - d.dayStartMillis)).toFloat().coerceIn(0f, 1f)
        }

    val located: PlaceState.Located? get() = place as? PlaceState.Located
}

/** 把位置、日期、时刻变成界面要的结果（纯函数，单元测试覆盖）。 */
internal object SunMoonModel {

    /** 显示的时刻：[baseMillis]（现在或锁定的那一刻）在 [zone] 里的钟点，搬到 [dateOffsetDays] 天后的那一天。 */
    fun moment(baseMillis: Long, dateOffsetDays: Int, zone: ZoneId): ZonedDateTime {
        val base = Instant.ofEpochMilli(baseMillis).atZone(zone)
        if (dateOffsetDays == 0) return base
        // 夏令时切换造成的空档或重叠由 atZone 处理（顺延到切换之后、取较早的偏移）
        return base.toLocalDate().plusDays(dateOffsetDays.toLong()).atTime(base.toLocalTime()).atZone(zone)
    }

    /** 当地日期 [date] 的 0 点到次日 0 点（夏令时切换的那天是 23 或 25 小时）。 */
    fun dayBounds(date: LocalDate, zone: ZoneId): Pair<Long, Long> =
        date.atStartOfDay(zone).toInstant().toEpochMilli() to date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    fun dayReport(date: LocalDate, zone: ZoneId, latitude: Double, longitude: Double): SkyDayReport {
        val (start, end) = dayBounds(date, zone)
        val (sun, sunCurve) = SkyDays.sunDay(start, end, latitude, longitude)
        val (moon, _) = SkyDays.moonDay(start, end, latitude, longitude)
        val (nextStart, nextEnd) = dayBounds(date.plusDays(1), zone)
        val (next, _) = SkyDays.sunDay(nextStart, nextEnd, latitude, longitude)
        return SkyDayReport(start, end, sun, sunCurve, moon, next.rise, next.turns.firstOrNull { !it.rising }?.timeMillis)
    }

    fun skyMoment(epochMillis: Long, latitude: Double, longitude: Double): SkyMoment {
        val jd = Astro.julianDay(epochMillis)
        return SkyMoment(
            sun = SkyDays.sunNow(epochMillis, latitude, longitude),
            moon = SkyDays.moonNow(epochMillis, latitude, longitude),
            moonAgeDays = jd - Astro.previousPhase(jd, 0.0),
            nextFullMillis = Astro.epochMillis(Astro.nextPhase(jd, 180.0)),
            nextNewMillis = Astro.epochMillis(Astro.nextPhase(jd, 0.0)),
        )
    }
}

/**
 * 太阳 / 月亮。纯计算：位置用一次性的大致位置（页面拿到权限、展开完以后调用 [setActive] 才去取），
 * 时区用手机的时区。界面每秒刷新一次（页面不在前台时不刷新）；一天的升落、晨昏只在日期或地点变了时重算。
 */
internal class SunMoonViewModel(private val location: LocationSource) : ViewModel() {

    private data class Controls(
        val body: SkyBody = SkyBody.SUN,
        val dateOffsetDays: Int = 0,
        val lockedAtMillis: Long? = null,
    )

    private val controls = MutableStateFlow(Controls())
    private val place = MutableStateFlow<PlaceState>(PlaceState.Waiting)
    private var locateJob: Job? = null

    /** 权限和定位开关都到位、页面也展开完了：第一次时去取大致位置。之后位置留着，不重复定位。 */
    fun setActive(ready: Boolean) {
        if (ready) {
            if (place.value == PlaceState.Waiting) locate()
        } else if (place.value == PlaceState.Locating) {
            locateJob?.cancel()
            place.value = PlaceState.Waiting
        }
    }

    /** 上次没拿到位置，再试一次。 */
    fun retryLocation() = locate()

    private fun locate() {
        locateJob?.cancel()
        place.value = PlaceState.Locating
        locateJob = viewModelScope.launch {
            // 退到后台时数据源会注销这次请求，回到前台再接着定位
            val fix = location.currentApproximate()
            place.value = if (fix != null) {
                Log.i(TAG, "located via ${fix.provider} ±${fix.accuracyMeters} m")
                PlaceState.Located(fix.latitude, fix.longitude, fix.accuracyMeters)
            } else {
                Log.i(TAG, "no location")
                PlaceState.Unavailable
            }
        }
    }

    fun selectBody(body: SkyBody) = controls.update { it.copy(body = body) }

    fun shiftDate(days: Int) = controls.update {
        it.copy(dateOffsetDays = (it.dateOffsetDays + days).coerceIn(-MAX_DATE_OFFSET_DAYS, MAX_DATE_OFFSET_DAYS))
    }

    fun backToToday() = controls.update { it.copy(dateOffsetDays = 0) }

    /** 锁定：显示的时刻停在现在；再点一次跟着时间走。 */
    fun toggleLock() = controls.update {
        if (it.lockedAtMillis != null) it.copy(lockedAtMillis = null) else it.copy(lockedAtMillis = System.currentTimeMillis())
    }

    /** 每秒一次（对齐到整秒），只在页面收集状态时走。 */
    private val clock: Flow<Long> = flow {
        while (true) {
            val now = System.currentTimeMillis()
            emit(now)
            delay(1_000L - now % 1_000L)
        }
    }

    private data class DayKey(val date: LocalDate, val zone: ZoneId, val latitude: Double, val longitude: Double)

    // 只在下面这一条流（单个收集者，按顺序执行）里读写
    private var cachedKey: DayKey? = null
    private var cachedDay: SkyDayReport? = null

    val state: StateFlow<SunMoonUiState> =
        combine(place, controls, clock) { p, c, now -> build(p, c, now) }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, SunMoonUiState(moment = ZonedDateTime.now()))

    private fun build(p: PlaceState, c: Controls, nowMillis: Long): SunMoonUiState {
        val zone = ZoneId.systemDefault()
        val moment = SunMoonModel.moment(c.lockedAtMillis ?: nowMillis, c.dateOffsetDays, zone)
        val base = SunMoonUiState(
            body = c.body,
            place = p,
            moment = moment,
            dateOffsetDays = c.dateOffsetDays,
            locked = c.lockedAtMillis != null,
        )
        if (p !is PlaceState.Located) return base
        val key = DayKey(moment.toLocalDate(), zone, p.latitude, p.longitude)
        val day = cachedDay?.takeIf { cachedKey == key }
            ?: SunMoonModel.dayReport(key.date, zone, p.latitude, p.longitude).also {
                cachedKey = key
                cachedDay = it
            }
        return base.copy(day = day, now = SunMoonModel.skyMoment(moment.toInstant().toEpochMilli(), p.latitude, p.longitude))
    }

    private companion object {
        const val TAG = "SunMoon"

        /** 日期最多前后 100 年：算法在这个范围里的误差仍远小于显示的精度。 */
        const val MAX_DATE_OFFSET_DAYS = 36_525
    }
}
