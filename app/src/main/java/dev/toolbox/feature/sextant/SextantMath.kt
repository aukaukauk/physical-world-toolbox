package dev.toolbox.feature.sextant

import dev.toolbox.core.fixed
import dev.toolbox.core.measure.NO_READING_TEXT
import dev.toolbox.core.measure.SunMath
import dev.toolbox.core.measure.TiltMath
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * 看哪个天体：
 * - [POLARIS] 北极星。它几乎就在北天极，仰角约等于纬度；夜里沿手机长边看过去瞄准。
 * - [NOON_SUN] 正午的太阳。纬度 = 太阳赤纬 ± (90° − 正午仰角)；用后置摄像头对准，不用眼睛看。
 */
enum class SextantTarget { POLARIS, NOON_SUN }

/** 正午时太阳在头顶的哪一边。北回归线以北总在南边，南回归线以南总在北边，两条线之间随季节变。 */
enum class SunSide { SOUTH, NORTH }

/** 六分仪的纯计算：瞄准线的仰角、大气折光、由仰角算纬度、格式。不依赖 Android。 */
object SextantMath {

    /** 纬度差 1° 在地面上南北差多少千米。 */
    const val KM_PER_DEGREE = 111.2f

    /** 算稳定角度至少要几条读数。 */
    const val MIN_STEADY_SAMPLES = 5

    /**
     * 瞄准线的仰角（度，向上为正），由重力向量算：沿长边瞄准是机身 +Y 轴离水平面的角度，
     * 相机瞄准是镜头光轴（机身 −Z 轴）离水平面的角度。读数无效时为 null。
     */
    fun altitude(gravity: FloatArray, target: SextantTarget): Float? {
        val tilt = TiltMath.fromGravity(gravity) ?: return null
        return when (target) {
            SextantTarget.POLARIS -> tilt.y
            SextantTarget.NOON_SUN -> tilt.total - RIGHT_ANGLE
        }
    }

    /**
     * 大气折光把天体抬高了多少度（Bennett 公式，输入是看到的仰角）。地平线附近约 0.5°，30° 以上不到 0.03°。
     * 仰角在地平线以下时按地平线算。
     */
    fun refraction(apparentDegrees: Float): Float {
        val h = apparentDegrees.coerceIn(0f, RIGHT_ANGLE).toDouble()
        val arcMinutes = 1.0 / tan(Math.toRadians(h + 7.31 / (h + 4.4)))
        return (arcMinutes / 60.0).toFloat().coerceAtLeast(0f)
    }

    /** 去掉折光以后天体真正的仰角。 */
    fun trueAltitude(apparentDegrees: Float): Float = apparentDegrees - refraction(apparentDegrees)

    /** 北极星：纬度 ≈ 仰角。看不到（在地平线以下）或读数无效时为 null。 */
    fun latitudeFromPolaris(apparentDegrees: Float): Float? {
        if (!apparentDegrees.isFinite() || apparentDegrees <= 0f) return null
        return trueAltitude(apparentDegrees).coerceIn(0f, RIGHT_ANGLE)
    }

    /**
     * 正午太阳：天顶距 = 90° − 仰角；太阳在南边时纬度 = 赤纬 + 天顶距，在北边时纬度 = 赤纬 − 天顶距。
     * 太阳在地平线以下、读数无效、结果超出 ±90° 时为 null。
     */
    fun latitudeFromNoonSun(apparentDegrees: Float, declinationDegrees: Float, side: SunSide): Float? {
        if (!apparentDegrees.isFinite() || !declinationDegrees.isFinite() || apparentDegrees <= 0f) return null
        val zenith = RIGHT_ANGLE - trueAltitude(apparentDegrees).coerceAtMost(RIGHT_ANGLE)
        val latitude = when (side) {
            SunSide.SOUTH -> declinationDegrees + zenith
            SunSide.NORTH -> declinationDegrees - zenith
        }
        return latitude.takeIf { abs(it) <= RIGHT_ANGLE }
    }

    /** 这一刻太阳的赤纬（度，北正南负）。一天里最多变 0.4°。 */
    fun sunDeclination(epochMillis: Long): Float =
        SunMath.sun(SunMath.julianDay(epochMillis)).equatorial.decDeg.toFloat()

    /**
     * 按下按钮之前那一小段时间（[fromNanos]..[toNanos]）里的平均仰角：按下的那一下手指会把手机压歪，
     * 所以不用按下之后的读数。读数不够 [MIN_STEADY_SAMPLES] 条时为 null（调用方用当前的平滑值）。
     */
    fun steadyAltitude(samples: List<GravitySample>, fromNanos: Long, toNanos: Long, target: SextantTarget): Float? {
        var count = 0
        var sum = 0.0
        for (sample in samples) {
            if (sample.nanos !in fromNanos..toNanos) continue
            sum += altitude(sample.values, target) ?: continue
            count++
        }
        return if (count < MIN_STEADY_SAMPLES) null else (sum / count).toFloat()
    }

    /** 算出的纬度和定位的纬度差多少千米（南北方向）。 */
    fun kilometers(degrees: Float): Float = abs(degrees) * KM_PER_DEGREE

    /**
     * 这个纬度离赤道多少千米。纬度只准到 0.1°（约 11 km），取整到 10 km。
     * 没有纬度时为 null。
     */
    fun equatorKilometers(latitude: Float?): Int? =
        latitude?.takeIf { it.isFinite() }?.let { (kilometers(it) / EQUATOR_STEP_KM).roundToInt() * EQUATOR_STEP_KM }

    /** 纬度的大小，一位小数（「31.2」），不带正负号：南北由单位「°N」「°S」说明。 */
    fun formatLatitude(degrees: Float?): String =
        if (degrees == null || !degrees.isFinite()) NO_READING_TEXT else tenths(abs(degrees))

    /** 角度，一位小数，负数用 U+2212（「−23.4」）。 */
    fun formatSigned(degrees: Float?): String {
        if (degrees == null || !degrees.isFinite()) return NO_READING_TEXT
        val rounded = (degrees * 10f).roundToInt()
        return (if (rounded < 0) MINUS else "") + fixed(abs(rounded) / 10f, 1)
    }

    /** 角度的大小，一位小数，不带正负号（相差）。 */
    fun formatMagnitude(degrees: Float?): String =
        if (degrees == null || !degrees.isFinite()) NO_READING_TEXT else tenths(abs(degrees))

    /** 千米数，整数（「44」）。 */
    fun formatKilometers(km: Float): String =
        if (!km.isFinite()) NO_READING_TEXT else km.roundToInt().toString()

    private fun tenths(value: Float): String = fixed((value * 10f).roundToInt() / 10f, 1)

    private const val RIGHT_ANGLE = 90f
    private const val EQUATOR_STEP_KM = 10
    private const val MINUS = "\u2212"
}

/** 一条原始重力读数和它到达的时间（`System.nanoTime()`，和按下按钮的时间同一个基准）。 */
class GravitySample(val nanos: Long, val values: FloatArray)

/**
 * 最近一段原始重力读数的环形缓冲（记录时算「按下之前」的平均角度用）。传感器线程写、主线程读，加了锁。
 */
class GravityBuffer(private val capacity: Int = DEFAULT_CAPACITY) {
    // 刚瞄准时只用到一小段。按需增加固定大小的页，环绕后原地复用。
    private class Page {
        val times = LongArray(PAGE_SIZE)
        val axes = FloatArray(PAGE_SIZE * 3)
    }

    private val pages = arrayOfNulls<Page>((capacity + PAGE_SIZE - 1) / PAGE_SIZE)
    private var head = 0
    private var size = 0

    fun add(nanos: Long, values: FloatArray) {
        if (values.size < 3) return
        synchronized(pages) {
            val index = head / PAGE_SIZE
            val slot = head % PAGE_SIZE
            val page = pages[index] ?: Page().also { pages[index] = it }
            page.times[slot] = nanos
            values.copyInto(page.axes, destinationOffset = slot * 3, endIndex = 3)
            if (++head == capacity) head = 0
            if (size < capacity) size++
        }
    }

    /** 只在记录时复制窗口内的三轴，计算仰角时不占用传感器线程的锁。 */
    fun snapshot(from: Long = Long.MIN_VALUE, through: Long = Long.MAX_VALUE): List<GravitySample> = synchronized(pages) {
        val result = ArrayList<GravitySample>()
        var p = if (size == capacity) head else 0
        repeat(size) {
            val page = checkNotNull(pages[p / PAGE_SIZE])
            val slot = p % PAGE_SIZE
            val t = page.times[slot]
            if (t in from..through) result.add(GravitySample(t, page.axes.copyOfRange(slot * 3, slot * 3 + 3)))
            if (++p == capacity) p = 0
        }
        result
    }

    private companion object {
        /** 60 Hz 下约 4 秒。 */
        const val DEFAULT_CAPACITY = 256
        const val PAGE_SIZE = 32
    }
}
