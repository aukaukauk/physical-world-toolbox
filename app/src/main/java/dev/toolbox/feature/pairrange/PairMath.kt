package dev.toolbox.feature.pairrange

import dev.toolbox.feature.sonar.SonarMath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 双机声学测距的常量和换算（纯计算，单元测试覆盖）。
 *
 * 原理（定时应答）：两台手机都在录音。A 发一声 chirp，自己的麦克风在 t_AA 听到它，B 的麦克风在 t_BA 听到它；
 * B 听到后让自己的应答 chirp 在自己的录音里恰好晚 [REPLY_SECONDS] 出现（t_BB − t_BA = R），A 在 t_AB 听到这一声。
 * 两台的时钟互不相干，但各自的间隔都只在自己的录音里量：
 * `D = c/2 · [(t_AB − t_AA) − R] + (d_AA + d_BB)/2`，d_XX 是 X 自己扬声器到麦克风的距离。
 * 这里把 `x = t_AB − t_AA − R` 叫作一次测量；常数项靠「归零」消掉，不归零时读数含这几厘米。
 *
 * 门限都集中在这里，真机调参只动这些。
 */
object PairMath {
    /** chirp 长 20 ms（声呐的 4 倍，多 6 dB 能量给几米外的对方），频段和放音幅度沿用声呐。 */
    const val CHIRP_SECONDS = 0.02

    /**
     * 应答在自己录音里比听到对方晚这么久。要大于「检测延迟（约 0.1–0.15 s）+ 本机收发延迟」，并让自己那一声的混响先散掉；
     * 两机时钟差 50 ppm 时只带来 c/2·R·50e-6 ≈ 0.4 cm 的固定偏差。
     */
    const val REPLY_SECONDS = 0.5

    /** 匹配滤波每块 4096 点、每次前进 2048 点（48 kHz 时 42.7 ms）：一声最迟在到达后约 80 ms 被检出。 */
    const val FFT_SIZE = 4096
    const val HOP = 2048

    /** 往回找首达路径的范围：比最强峰早 5 ms 以内（多走 1.7 m 以内的反射）。 */
    const val BACK_SECONDS = 0.005

    /** 比最强峰早不到这么多的峰不算另一条路径（主瓣上的毛刺）。 */
    const val PATH_GAP_SECONDS = 0.00025

    /** 更早的峰至少是最强峰的这么多倍才算首达。 */
    const val FIRST_PATH_RATIO = 0.4

    /**
     * 相关峰至少比这一块包络的中位数高这么多倍（15 dB）才算听到一声。纯噪声的包络在一块里的最大值约比中位数高 9–11 dB，
     * 15 dB 以上的虚警约每几天一次。
     */
    const val DETECT_RATIO = 5.62

    /** 相关峰的绝对下限（相对模板能量）：录到的 chirp 不到满幅的万分之一（−80 dBFS）不算，同声呐。 */
    const val MIN_AMPLITUDE = 1e-4

    /** 相差不到这么多的两个事件只留前一个：一声在块交界两边各报一次。 */
    const val DEDUPE_SECONDS = 0.002

    /** 自己那一声的落点和预期差在这以内，算正常落地。 */
    const val OWN_TOLERANCE = 0.002

    /**
     * 重新锁定：落点和预期差超过 [OWN_TOLERANCE] 但在这以内、幅度不低于上一声自己的 [OWN_RELOCK_AMPLITUDE] 倍，
     * 也认作自己的并当场改偏移。放音欠载时系统补的静音一般是几毫秒，之后每一帧都晚出来这么多；
     * 50 ms 以内也不会是对方的正常回应（最早在 0.5 s 后）。
     */
    const val OWN_RELOCK = 0.05
    const val OWN_RELOCK_AMPLITUDE = 0.5

    /** 自己发声后、认下对方一声后这么久之内听到的一律不理（回声）；对方的正常回应最早在 [REPLY_SECONDS] 后。 */
    const val ACCEPT_AFTER_OWN = 0.4

    /** 量程窗：x 在这之间才算一次测量（约 −0.5 到 25 m）。 */
    const val MIN_X = -0.003
    const val MAX_X = 0.150

    /** 自己的一声过了预期落点这么久还没听到，算没等到。 */
    const val MISS_SECONDS = 0.25

    /** 连着这么多声没等到，偏移作废、重新自举。 */
    const val MAX_MISSES = 3

    /** 自举声排在当前已渲染位置之后这么久；放完以后再等 [BOOT_SETTLE_SECONDS] 才结算（检测要时间）。 */
    const val BOOT_LEAD_SECONDS = 0.2
    const val BOOT_SETTLE_SECONDS = 0.6

    /** 探测声排在当前已渲染位置之后这么久。 */
    const val PROBE_LEAD_SECONDS = 0.1

    /** 应答至少要比已渲染位置晚这么久才排得上，否则算来不及。 */
    const val REPLY_MARGIN_SECONDS = 0.02

    /**
     * 空闲多久发一声探测：每次在这之间随机。链路上每台约 1 s 发一声，不会触发；两台同时探测时靠随机错开，
     * 范围放宽到 2 s 宽，两台的计时对齐后再撞的机会小一些。
     */
    const val PROBE_IDLE_MIN_SECONDS = 1.5
    const val PROBE_IDLE_MAX_SECONDS = 3.5

    /** 断档重置后，等已经排出去的那一声放完再过这么久才自举，免得它落进自举窗。 */
    const val RESET_QUIET_SECONDS = 0.3

    /** 保留最近几次测量；攒够 [MIN_SHOWN] 次才显示中位数（挡掉启动时碰巧落进量程窗的探测声）。 */
    const val RECENT = 5
    const val MIN_SHOWN = 3

    /** 测量最多保留这么久。 */
    const val RECENT_MAX_AGE_SECONDS = 5.0

    /** 这么久没有新测量就算对方不见了。 */
    const val LOST_SECONDS = 3.0

    /** 连续这么多次来不及应答，说明这台当不了应答的一方。 */
    const val LATE_STREAK_LIMIT = 3

    /** 回应偏差超过这么多个录音采样算「不准」，连续 [REPLY_BAD_STREAK] 次就亮红标签。 */
    const val REPLY_BAD_SAMPLES = 3
    const val REPLY_BAD_STREAK = 3

    /** 发出的 chirp：6–16 kHz、20 ms、Hann 窗，幅度同声呐。 */
    fun chirp(sampleRate: Int, amplitude: Double = SonarMath.CHIRP_AMPLITUDE): FloatArray =
        SonarMath.chirp(sampleRate, amplitude, seconds = CHIRP_SECONDS)

    /** x 在量程窗内。 */
    fun inRange(x: Double): Boolean = x in MIN_X..MAX_X

    /** 最近几次测量的中位数；不到 [MIN_SHOWN] 次为 null。 */
    fun shownMedian(recent: List<Double>): Double? =
        if (recent.size < MIN_SHOWN) null else SonarMath.median(recent)

    /** 距离（m）：声速 / 2 ×（中位数 − 归零值）；不到 [MIN_SHOWN] 次为 null。 */
    fun distance(recent: List<Double>, zeroX: Double?, speed: Double): Double? =
        shownMedian(recent)?.let { speed / 2 * (it - (zeroX ?: 0.0)) }

    /** 波动（m）：最近几次的极差的一半换成距离；不到 [MIN_SHOWN] 次为 null。 */
    fun spread(recent: List<Double>, speed: Double): Double? {
        if (recent.size < MIN_SHOWN) return null
        return speed / 2 * (recent.max() - recent.min()) / 2
    }

    /** 距离两位小数：「2.37」「−0.02」；四舍五入为 0 时是「0.00」，不带负号。 */
    fun formatDistance(meters: Double?): String? = meters?.takeIf { it.isFinite() }?.let {
        val text = String.format(Locale.ROOT, "%.2f", abs(it))
        if (it < 0 && !isZero(text)) "−$text" else text
    }

    /** 波动换成厘米、一位小数：「1.2」（「±」和单位由页面从资源拼上）。 */
    fun formatSpread(meters: Double?): String? =
        meters?.takeIf { it.isFinite() }?.let { String.format(Locale.ROOT, "%.1f", it * 100) }

    /** 信噪比取整：「18」「−3」。 */
    fun formatSnr(db: Double?): String? = db?.takeIf { it.isFinite() }?.let {
        val v = it.roundToInt()
        if (v < 0) "−${-v}" else "$v"
    }

    /** 回应偏差换成微秒、带符号：「+10」「−4」；为 0 时是「0」。 */
    fun formatReplyError(seconds: Double?): String? = seconds?.takeIf { it.isFinite() }?.let {
        val us = (it * 1e6).roundToInt()
        when {
            us > 0 -> "+$us"
            us < 0 -> "−${-us}"
            else -> "0"
        }
    }

    private fun isZero(text: String): Boolean = text.all { it == '0' || it == '.' }
}
