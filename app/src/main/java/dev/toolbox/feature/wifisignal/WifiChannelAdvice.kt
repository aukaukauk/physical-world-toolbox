package dev.toolbox.feature.wifisignal

import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiScanMath
import kotlin.math.max
import kotlin.math.min

/*
 * 信道建议：按看得见的热点估每个候选信道有多挤。纯计算，单元测试覆盖。
 *
 * 只知道周围有哪些热点、各占多宽、多强，不知道它们实际有多忙（路由器自己报了占用率的算进去），所以结果只是示意。
 */

/**
 * 一个候选信道。
 *
 * @property label 信道号，「1」或「36–48」。
 * @property rangeMhz 占用的频率范围。
 * @property dfs 要做雷达避让（DFS）的信道，路由器选了以后可能要等一分钟才能用，遇到雷达还会被迫换走。
 * @property score 拥挤度：大致是「相当于几个满信号、一直在忙的邻居」。
 * @property apCount 算进来的热点数（有重叠、信号不是太弱）。
 * @property current 当前连接用的就是这一个。
 */
data class ChannelCandidate(
    val label: String,
    val rangeMhz: IntRange,
    val dfs: Boolean,
    val score: Float,
    val apCount: Int,
    val current: Boolean,
)

/**
 * 一个频段的建议。
 *
 * @property candidates 候选信道，最空的在前。不含 [current] 不在候选里时另算的那一个。
 * @property best 最空的（差不多空时优先当前信道、再非 DFS、再信道号小的）。
 * @property current 当前连接所在的候选；当前信道不在候选里时是按它实际占的范围另算的一个；没连接或连在别的频段为 null。
 * @property worthSwitching 当前信道比最空的挤出 [SWITCH_MARGIN] 以上，值得换。
 */
data class ChannelAdvice(
    val candidates: List<ChannelCandidate>,
    val best: ChannelCandidate?,
    val current: ChannelCandidate?,
    val worthSwitching: Boolean,
) {
    /** 这一行要标「最空」。 */
    fun isBest(c: ChannelCandidate): Boolean = best != null && c.label == best.label

    /** [c] 和列表里最空的一个差不到 [SAME_SCORE_MARGIN]，算「最空的之一」。 */
    fun amongEmptiest(c: ChannelCandidate): Boolean {
        val lowest = candidates.minOfOrNull { it.score } ?: return false
        return nearLowest(c.score, lowest)
    }
}

/** 少挨着一个满信号的邻居才值得换。 */
const val SWITCH_MARGIN = 1.0f

/** 拥挤度相差不到这么多算差不多，优先留在当前信道（免得无谓换来换去）。 */
const val SAME_SCORE_MARGIN = 0.3f

/** 浮点比较的余量。 */
private const val EPSILON = 1e-4f

/** 拥挤度 [score] 比最低的 [lowest] 高不到 [SAME_SCORE_MARGIN]，算差不多空。 */
private fun nearLowest(score: Float, lowest: Float): Boolean = score < lowest + SAME_SCORE_MARGIN - EPSILON

/** 大陆不开放 5 GHz 的 100–144。 */
private const val COUNTRY_CN = "CN"

private class Slot(val label: String, val range: IntRange, val dfs: Boolean, val restrictedInCn: Boolean = false)

private val SLOTS_2_4 = listOf(
    Slot("1", 2402..2422, dfs = false),
    Slot("6", 2427..2447, dfs = false),
    Slot("11", 2452..2472, dfs = false),
)

private val SLOTS_5 = listOf(
    Slot("36–48", 5170..5250, dfs = false),
    Slot("52–64", 5250..5330, dfs = true),
    Slot("100–112", 5490..5570, dfs = true, restrictedInCn = true),
    Slot("116–128", 5570..5650, dfs = true, restrictedInCn = true),
    Slot("132–144", 5650..5730, dfs = true, restrictedInCn = true),
    Slot("149–161", 5735..5815, dfs = false),
)

/** 5 GHz 里要做 DFS 的范围（信道 52–144）。 */
private val DFS_RANGE_5 = 5250..5730

/**
 * 一个热点的信号算多少：−92 dBm 及以下不计，−78 dBm 及以上算满。
 * Wi-Fi 先听后发，对方信号高过前导检测门限（约 −82 dBm）就要和它轮流用信道，再强也不会更糟。
 */
fun adviceWeight(rssiDbm: Int): Float = ((rssiDbm + 92) / 14f).coerceIn(0f, 1f)

/** 一个热点有多忙：路由器报了占用率就按它（再空也留 0.25），没报的按一直在忙算。 */
fun adviceLoad(channelUtilization: Float?): Float =
    if (channelUtilization == null) 1f else 0.25f + 0.75f * channelUtilization.coerceIn(0f, 1f)

/** 重叠的 MHz ÷ 两者里窄的那个宽度，封顶 1。 */
fun adviceOverlap(candidate: IntRange, ap: WifiAccessPoint): Float {
    // 每个热点会和多个候选信道比较。直接用中心频率和半宽，保留 80+80 的第二段。
    val half = WifiScanMath.segmentMhz(ap.width) / 2
    fun overlapAt(center: Int) = max(0, min(center + half, candidate.last) - max(center - half, candidate.first))
    val second = ap.centerMhz2
    val apWidth = if (second == null) 2 * half else 4 * half
    val candidateWidth = candidate.last - candidate.first
    val overlap = overlapAt(ap.centerMhz) + if (second == null) 0 else overlapAt(second)
    val narrow = min(apWidth, candidateWidth)
    if (narrow <= 0) return 0f
    return (overlap.toFloat() / narrow).coerceAtMost(1f)
}

/**
 * [band] 的信道建议；6 GHz、60 GHz 热点很少，不给（返回 null）。
 *
 * @param connectedBssid 当前连接；它自己和同一台路由器在同一个主信道上的别的网络不算邻居。国家码取它广播的。
 */
fun channelAdvice(band: WifiBand, aps: List<WifiAccessPoint>, connectedBssid: String?): ChannelAdvice? {
    val slots = when (band) {
        WifiBand.GHZ_2_4 -> SLOTS_2_4
        WifiBand.GHZ_5 -> SLOTS_5
        WifiBand.GHZ_6, WifiBand.GHZ_60 -> return null
    }
    val connected = connectedBssid?.let { b -> aps.firstOrNull { it.bssid.equals(b, ignoreCase = true) } }
    val country = connected?.beacon?.countryCode
    val usable = slots.filter { !(it.restrictedInCn && country == COUNTRY_CN) }
    val neighbors = aps.filter { ap ->
        ap.band == band &&
            (connected == null || !(ap.bssid == connected.bssid || (ap.frequencyMhz == connected.frequencyMhz && sameDevice(ap.bssid, connected.bssid))))
    }
    val currentOnBand = connected?.takeIf { it.band == band }
    fun holds(range: IntRange): Boolean {
        val f = currentOnBand?.frequencyMhz ?: return false
        return f - 10 >= range.first && f + 10 <= range.last
    }

    fun candidate(label: String, range: IntRange, dfs: Boolean, current: Boolean): ChannelCandidate {
        var score = 0f
        var count = 0
        for (ap in neighbors) {
            val weight = adviceWeight(ap.rssiDbm)
            if (weight <= 0f) continue
            val overlap = adviceOverlap(range, ap)
            if (overlap <= 0f) continue
            score += weight * adviceLoad(ap.beacon?.channelUtilization) * overlap
            count++
        }
        return ChannelCandidate(label, range, dfs, score, count, current)
    }

    val listed = usable.map { candidate(it.label, it.range, it.dfs, holds(it.range)) }
    val sorted = listed.sortedWith(
        compareBy<ChannelCandidate> { it.score }.thenBy { it.dfs }.thenBy { it.rangeMhz.first },
    )
    val current = sorted.firstOrNull { it.current } ?: currentOnBand?.let { ap ->
        val range = WifiScanMath.occupiedRanges(ap).first()
        val dfs = band == WifiBand.GHZ_5 && range.first < DFS_RANGE_5.last && range.last > DFS_RANGE_5.first
        candidate(ap.channel?.toString() ?: ap.frequencyMhz.toString(), range, dfs, current = true)
    }
    val lowest = sorted.firstOrNull()?.score
    val best = if (lowest == null) {
        null
    } else {
        val close = sorted.filter { nearLowest(it.score, lowest) }
        close.firstOrNull { it.current } ?: close.minWith(compareBy<ChannelCandidate> { it.dfs }.thenBy { it.rangeMhz.first })
    }
    // 最空的排第一，其余照拥挤度
    val ordered = if (best == null) sorted else listOf(best) + sorted.filter { it !== best }
    val worth = best != null && current != null && current.score - best.score >= SWITCH_MARGIN - EPSILON
    return ChannelAdvice(ordered, best, current, worth)
}

/** 建议卡上的一句结论该说哪种。 */
sealed interface AdviceVerdict {
    /** 还没有扫描结果。 */
    data object NoResults : AdviceVerdict

    /** 这个频段热点很少（6 GHz、60 GHz），不用挑。 */
    data object Sparse : AdviceVerdict

    /** 没连在这个频段：只说哪个最空。 */
    data class Best(val label: String) : AdviceVerdict

    /** 当前信道挤得多，建议换到 [label]。 */
    data class Switch(val label: String, val currentScore: Float, val bestScore: Float) : AdviceVerdict

    /** 当前信道 [label] 已经是最空的之一，不用换。 */
    data class Stay(val label: String) : AdviceVerdict

    /** 当前信道不算最空，但比最空的 [label] 挤得不到 [SWITCH_MARGIN]，换不换都行。 */
    data class Close(val label: String, val currentScore: Float, val bestScore: Float) : AdviceVerdict
}

/**
 * 结论的分支。先看有没有扫描结果，再看这个频段给不给建议，最后才看当前连接：
 * 有热点但频段是 6 GHz 时说「很少」，连在别的频段时说「最空」而不是「不用换」。
 * 不值得换时，只有当前信道确实和最空的差不多才说「最空的之一」，否则如实说别的信道稍空一些。
 *
 * @param hasResults 这次扫描有热点（任何频段）。
 */
fun adviceVerdict(hasResults: Boolean, advice: ChannelAdvice?): AdviceVerdict {
    val best = advice?.best
    val current = advice?.current
    return when {
        !hasResults -> AdviceVerdict.NoResults
        best == null -> AdviceVerdict.Sparse
        current == null -> AdviceVerdict.Best(best.label)
        advice.worthSwitching -> AdviceVerdict.Switch(best.label, current.score, best.score)
        advice.amongEmptiest(current) -> AdviceVerdict.Stay(current.label)
        else -> AdviceVerdict.Close(best.label, current.score, best.score)
    }
}
