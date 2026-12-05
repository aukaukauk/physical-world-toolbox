package dev.toolbox.feature.blefinder

import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.feature.blescan.BleSignalHistory
import dev.toolbox.feature.blescan.RssiPoint
import dev.toolbox.feature.blescan.translate.TEST_ADVERT_TITLE
import dev.toolbox.feature.blescan.translate.translate
import java.util.Locale
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * 蓝牙寻物的纯计算：信号 → 热度 → 提示间隔、变近变远的判断、目标的读数、换了地址的候选。
 * 不碰 Android 的类，单元测试覆盖。可调的常量都在这里，真机上调手感只动数。
 */

/** 热度 0：「刚能收到」。蓝牙扫描页的说法是低于 −85 dBm 多半隔墙，这里再放宽 10 dB。 */
const val HEAT_FLOOR_DBM = -95f

/** 热度 1：「贴着了」。蓝牙扫描页的说法是高于 −60 dBm 就在旁边，这里再放宽 15 dB 才算顶到头。 */
const val HEAT_CEIL_DBM = -45f

/** 信号不低于这个值时说「就在附近」：和热度顶到头是同一个点。 */
const val NEAR_DBM = HEAT_CEIL_DBM

/** 热度 0 时的提示间隔。 */
const val BEEP_SLOWEST_MILLIS = 1600

/**
 * 热度 1 时的提示间隔。一声「嗒」长 50 ms（[dev.toolbox.feature.metronome.MetronomeMath.CLICK_SECONDS]），
 * 再快就连成一片，听不出快慢。
 */
const val BEEP_FASTEST_MILLIS = 120

/** 两次振动至少隔这么久：马达比这更密就连成一片，分不出快慢。 */
const val VIBRATE_MIN_GAP_MILLIS = 250L

/** 目标最近一条广播在这么久之内都算「收得到」。广播慢的跟踪器 2 秒才一条，取 5 秒不会一闪一闪。 */
const val HEARD_WINDOW_NANOS = 5_000_000_000L

/** 趋势的慢线：对已经平滑过的信号再做一次时间常数 6 秒的一阶平滑。 */
const val TREND_TAU_NANOS = 6_000_000_000L

/** 选中后先等这么久再判断变近变远：慢线要先跟上来。 */
const val TREND_SETTLE_NANOS = 6_000_000_000L

/**
 * 现在的信号比慢线高出这么多（dB）才说「在变近」，低这么多才说「在变远」。
 * 平滑后同一位置每秒还抖 ±3–4 dB，两条平滑线的差比这小；朝设备走三四秒、距离减半（约 6 dB）能越过它。
 */
const val TREND_ENTER_DB = 4f

/** 回差：差值回到这么小以内才退回「差不多」，不会在门槛上来回跳。 */
const val TREND_EXIT_DB = 1f

/** 超过这么久没收到时，读数区下面多说一句为什么（可能换了地址、关机）。 */
const val LOST_HINT_SECONDS = 30

/** 选设备列表最多列这么多台。 */
const val FINDER_PICK_LIMIT = 30

/**
 * 热度 0..1：[HEAT_FLOOR_DBM] 以下为 0，[HEAT_CEIL_DBM] 以上为 1，中间按 dB 线性。
 * 按绝对信号算：发射功率小的设备贴着也可能只有半格，所以页面上说「看变近变远，不看格数」。
 */
fun heat(rssiDbm: Float): Float = ((rssiDbm - HEAT_FLOOR_DBM) / (HEAT_CEIL_DBM - HEAT_FLOOR_DBM)).coerceIn(0f, 1f)

/**
 * 提示间隔（毫秒）：热度 0 → [BEEP_SLOWEST_MILLIS]，1 → [BEEP_FASTEST_MILLIS]，中间按等比变化
 * （0.5 即 −70 dBm 时约 438 ms）。用等比而不是线性：远处每变强几个 dB，间隔的变化也听得出来。
 */
fun beepIntervalMillis(heat: Float): Int {
    val h = heat.coerceIn(0f, 1f).toDouble()
    val ratio = BEEP_FASTEST_MILLIS.toDouble() / BEEP_SLOWEST_MILLIS
    return (BEEP_SLOWEST_MILLIS * ratio.pow(h)).roundToInt()
}

/** 这一下要不要振：离上一次振动（[lastVibrateMillis]，没振过为 null）不少于 [VIBRATE_MIN_GAP_MILLIS] 才振。 */
fun shouldVibrate(nowMillis: Long, lastVibrateMillis: Long?): Boolean =
    lastVibrateMillis == null || nowMillis - lastVibrateMillis >= VIBRATE_MIN_GAP_MILLIS

/** 变近变远。 */
enum class FinderTrend {
    /** 刚选中，慢线还没跟上来。 */
    SETTLING,
    WARMER,
    COLDER,
    STEADY,
}

/**
 * 变近还是变远：现在的信号和一条更慢的平滑线（时间常数 [tauNanos]）比，差值带回差地判断。
 * 前 [settleNanos] 是 [FinderTrend.SETTLING]。按真实的时间间隔算平滑系数，和快照来得快慢无关。
 */
class TrendTracker(
    private val tauNanos: Long = TREND_TAU_NANOS,
    private val settleNanos: Long = TREND_SETTLE_NANOS,
    private val enterDb: Float = TREND_ENTER_DB,
    private val exitDb: Float = TREND_EXIT_DB,
) {
    private var slow: Float? = null
    private var lastNanos = 0L
    private var startNanos = 0L

    /** 现在的判断；没收到新信号时保持不变。 */
    var trend: FinderTrend = FinderTrend.SETTLING
        private set

    /** 收到一个新的信号值（dBm）。时间倒退（换了时间基准）时按 0 算。 */
    fun update(rssiDbm: Float, nowNanos: Long): FinderTrend {
        val previous = slow
        if (previous == null) {
            slow = rssiDbm
            startNanos = nowNanos
            lastNanos = nowNanos
            trend = FinderTrend.SETTLING
            return trend
        }
        val dt = (nowNanos - lastNanos).coerceAtLeast(0L).toDouble()
        lastNanos = nowNanos
        val k = 1.0 - exp(-dt / tauNanos.toDouble())
        val next = (previous + (rssiDbm - previous) * k).toFloat()
        slow = next
        if (nowNanos - startNanos < settleNanos) return trend
        val diff = rssiDbm - next
        trend = when (trend) {
            FinderTrend.WARMER -> if (diff < exitDb) fresh(diff) else FinderTrend.WARMER
            FinderTrend.COLDER -> if (diff > -exitDb) fresh(diff) else FinderTrend.COLDER
            FinderTrend.SETTLING, FinderTrend.STEADY -> fresh(diff)
        }
        return trend
    }

    private fun fresh(diff: Float): FinderTrend = when {
        diff >= enterDb -> FinderTrend.WARMER
        diff <= -enterDb -> FinderTrend.COLDER
        else -> FinderTrend.STEADY
    }
}

/**
 * 寻找时每秒的读数。
 *
 * @property heard 目标最近 [HEARD_WINDOW_NANOS] 之内广播过，并且扫描正在进行。
 * @property rssiDbm 收得到时的信号（已平滑）；收不到为 null。
 * @property heat 收得到时的热度（[heat]）。
 * @property intervalMillis 收得到时的提示间隔（[beepIntervalMillis]）；收不到为 null，不提示。
 * @property silentSeconds 扫描在进行、收不到时已经多少秒没收到：从最后一条广播（从来没收到过就从开始找）和扫描最近一次
 *   重新开始两者里晚的那个算起，扫描停着（退到后台、蓝牙关着、等额度、失败）的时间不算；收得到或扫描没在进行时为 0。
 * @property resuming 扫描刚开始或刚重新开始（不到 [HEARD_WINDOW_NANOS]），目标还没收到：数据源的设备表刚清空，
 *   还说不准它在不在，不当作「没收到」。
 * @property near 信号不低于 [NEAR_DBM]。
 * @property bestDbm 这次找到现在收到过的最强信号，只增不减。
 * @property device 最近一次在设备表里时的样子；从来没见过为 null。
 * @property history 最近 60 秒的信号曲线。
 */
data class FinderReading(
    val heard: Boolean = false,
    val rssiDbm: Float? = null,
    val heat: Float? = null,
    val intervalMillis: Int? = null,
    val trend: FinderTrend = FinderTrend.SETTLING,
    val silentSeconds: Int = 0,
    val resuming: Boolean = false,
    val near: Boolean = false,
    val bestDbm: Float? = null,
    val device: BleDevice? = null,
    val history: List<RssiPoint> = emptyList(),
)

/**
 * 跟着一台目标设备：每份扫描快照（每秒）算一次 [FinderReading]。
 *
 * 目标暂时不在设备表里（扫描刚重开、表被清空）但最近一条广播还在 [HEARD_WINDOW_NANOS] 之内时，照样算收得到，
 * 用最后知道的信号，提示不会断一下。
 *
 * 扫描停过再开始（上一份不是扫描状态，或者两份之间隔了超过 [RESUME_GAP_NANOS]：退到后台又回来时数据源重新开始了扫描）
 * 时记下重新开始的时刻：「多久没收到」从这一刻起算，停着的那段不算。开始找、重新开始以后的头 [HEARD_WINDOW_NANOS] 里
 * 一次也没收到目标时是 [FinderReading.resuming]，不说「已 N 秒没收到」。
 *
 * 不是线程安全的，只在收集快照的那一个协程里用。
 */
class FinderTracker(private val trendTracker: TrendTracker = TrendTracker()) {
    private val history = BleSignalHistory()
    private var startNanos: Long? = null
    private var lastHeardNanos: Long? = null
    private var lastDevice: BleDevice? = null
    private var best: Float? = null

    /** 上一份快照的时间；上一份不是扫描状态时为 null。 */
    private var lastScanningNanos: Long? = null

    /** 扫描最近一次停过又开始的时刻；开始找以来没停过为 null。 */
    private var resumedNanos: Long? = null

    /** 开始找或扫描重新开始以后收到过目标。 */
    private var heardSinceResume = false

    fun onSnapshot(snapshot: BleScanSnapshot, address: String): FinderReading {
        val now = snapshot.timestampNanos
        val first = startNanos == null
        val start = startNanos ?: now.also { startNanos = it }
        val scanning = snapshot.state == BleScanState.SCANNING
        if (scanning) {
            val last = lastScanningNanos
            if (!first && (last == null || now - last > RESUME_GAP_NANOS)) {
                resumedNanos = now
                heardSinceResume = false
            }
        }
        lastScanningNanos = now.takeIf { scanning }
        val live = snapshot.devices.firstOrNull { it.address == address }
        if (live != null) {
            lastDevice = live
            val heardAt = lastHeardNanos
            if (heardAt == null || live.lastSeenNanos > heardAt) lastHeardNanos = live.lastSeenNanos
        }
        history.add(now, listOfNotNull(live))
        val heardAt = lastHeardNanos
        val device = lastDevice
        val heard = scanning && heardAt != null && device != null && now - heardAt <= HEARD_WINDOW_NANOS
        val rssi = if (heard) device.rssiDbm else null
        val trend = if (rssi != null) trendTracker.update(rssi, now) else trendTracker.trend
        if (rssi != null) best = best?.coerceAtLeast(rssi) ?: rssi
        val h = rssi?.let(::heat)
        if (rssi != null) heardSinceResume = true
        val listening = scanning && rssi == null
        val silentSince = (heardAt ?: start).let { from -> resumedNanos?.let { maxOf(from, it) } ?: from }
        return FinderReading(
            heard = rssi != null,
            rssiDbm = rssi,
            heat = h,
            intervalMillis = h?.let(::beepIntervalMillis),
            trend = trend,
            silentSeconds = if (listening) ((now - silentSince) / NANOS_PER_SECOND).toInt().coerceAtLeast(0) else 0,
            resuming = listening && !heardSinceResume && now - (resumedNanos ?: start) < HEARD_WINDOW_NANOS,
            near = rssi != null && rssi >= NEAR_DBM,
            bestDbm = best,
            device = device,
            history = history.points(address),
        )
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L

        /** 数据源每秒一份；两份之间超过 2.5 秒就当中间停过、数据源重新开始了扫描。偶尔晚到一份不算。 */
        const val RESUME_GAP_NANOS = 2_500_000_000L
    }
}

/**
 * 目标从设备表里消失后，「可能是它换了地址」的那一台：当前快照里**恰好有一台**别的地址的设备，并且
 * - 广播名非空、和目标相同，认出来的第一条名称（[translate]）也相同；或者
 * - 两台都是测试广播（公司编号 0xFFFF，另一台手机的「信标发射」默认发这种），数据完全相同。
 *
 * 目标还在表里、没有名称又不是测试广播、或者有两台以上像它的（旁边可能有同款），都返回 null。只给候选，不自动换。
 */
fun sameLooking(target: BleDevice, snapshot: BleScanSnapshot): BleDevice? {
    if (snapshot.devices.any { it.address == target.address }) return null
    val name = target.name?.takeIf { it.isNotBlank() }
    val test = testAdvertData(target)
    if (name == null && test == null) return null
    val targetTitle = translate(target).firstOrNull()?.title
    val matches = snapshot.devices.filter { other ->
        val byName = name != null && other.name == name && translate(other).firstOrNull()?.title == targetTitle
        val byTest = test != null && testAdvertData(other) == test
        byName || byTest
    }
    return matches.singleOrNull()
}

/** 测试广播（认出来的是 [TEST_ADVERT_TITLE]）的数据；不是测试广播为 null。 */
private fun testAdvertData(device: BleDevice): BleBytes? {
    val ad = device.advertising ?: return null
    if (translate(device).none { it.title == TEST_ADVERT_TITLE }) return null
    return ad.manufacturerData.firstOrNull { it.companyId == TEST_COMPANY_ID }?.data
}

/** 蓝牙组织留给测试用的公司编号。 */
private const val TEST_COMPANY_ID = 0xFFFF

/** 页面上的数字格式：`Locale.ROOT`，负号用「−」。 */
internal object FinderFormat {

    /** 整数 dBm，四舍五入，负号用「−」；舍入成 0 的不带负号。 */
    fun dbm(value: Float): String {
        val v = value.roundToInt()
        return if (v < 0) "−${-v}" else v.toString()
    }

    /** 提示间隔按秒、一位小数：438 → 「0.4」。 */
    fun seconds(millis: Int): String = String.format(Locale.ROOT, "%.1f", millis / 1000.0)
}
