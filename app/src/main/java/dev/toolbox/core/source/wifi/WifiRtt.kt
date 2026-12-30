package dev.toolbox.core.source.wifi

/*
 * Wi-Fi RTT（802.11mc / 802.11az 往返时间）测距的数据和纯计算：一轮测距的结果、系统状态码的归类、发起的节奏。
 * 不碰 Android 的类，单元测试覆盖。Android 那一侧在 WifiRttRanger。
 */

/** 一个接入点这一轮的结果。 */
enum class RttResultStatus {
    SUCCESS,

    /** 这一次没有测到（接入点没回应、信号太弱、被干扰）。 */
    FAIL,

    /** 系统说接入点不支持 802.11mc。 */
    NOT_SUPPORTED_BY_AP,

    /** 系统缓存的扫描结果里已经没有这个接入点（走远了、关了），这一轮没有发给它。 */
    NOT_IN_SCAN,
}

/**
 * 一个接入点一轮测距的结果。只有 [status] 是 [RttResultStatus.SUCCESS] 时数值才有。
 *
 * @property bssid 接入点 MAC 地址（小写）。
 * @property distanceMm 距离（毫米）；近距离时可能是负数（系统照实给出，见 [WifiRttMath.NEAR_FIELD_MM]）。
 * @property stdDevMm 系统给的这一轮多次测量的标准差（毫米）。
 * @property rssiDbm 测距帧的信号强度。
 * @property attempted 这一轮尝试测量的次数（一轮里固件会连发好几次）。
 * @property successful 其中成功的次数，距离由它们算出。
 */
data class RttResult(
    val bssid: String,
    val status: RttResultStatus,
    val distanceMm: Int? = null,
    val stdDevMm: Int? = null,
    val rssiDbm: Int? = null,
    val attempted: Int? = null,
    val successful: Int? = null,
)

/** 整轮都没有结果的原因（`onRangingFailure` 或者发起时就失败）。 */
enum class RttFailure {
    /** 系统没说原因（`STATUS_CODE_FAIL`）。 */
    UNSPECIFIED,

    /** 测距不可用（`STATUS_CODE_FAIL_RTT_NOT_AVAILABLE`）：Wi-Fi 关了、开着热点、定位关了。 */
    NOT_AVAILABLE,

    /** 没有权限（`SecurityException`）。 */
    NO_PERMISSION,

    /** 等了 [WifiRttMath.ROUND_TIMEOUT_MILLIS] 还没有回调。 */
    TIMEOUT,

    /** 要测的接入点都不在系统缓存的扫描结果里，这一轮没有发出去。 */
    NO_TARGETS,

    /** 系统拒绝了请求（参数不对、别的异常）。 */
    REJECTED,
}

/**
 * 一轮测距。
 *
 * @property finishedMillis 这一轮结束的时间（`elapsedRealtime` 毫秒）。
 * @property durationMillis 从发起到回调用了多久。
 * @property results 每个接入点一条（含 [RttResultStatus.NOT_IN_SCAN] 的）。[failure] 不为 null 时为空，
 *   只有 [RttFailure.NO_TARGETS] 例外：每个要测的接入点一条 [RttResultStatus.NOT_IN_SCAN]。
 */
data class RttRound(
    val finishedMillis: Long,
    val durationMillis: Long,
    val results: List<RttResult>,
    val failure: RttFailure? = null,
)

/** 纯计算：系统状态码的归类、发起节奏。 */
object WifiRttMath {

    /** 测距周期：大约每秒一轮。前一轮没回来不发下一轮。 */
    const val PERIOD_MILLIS = 1_000L

    /** 一轮最多等多久回调；超过就当失败，开始下一轮（系统偶尔不回调）。 */
    const val ROUND_TIMEOUT_MILLIS = 10_000L

    /** 两轮之间至少隔这么久，即使上一轮花的时间超过了周期（不连着发，给 Wi-Fi 留出空闲）。 */
    const val MIN_GAP_MILLIS = 100L

    /** 1 米以内测距不准，可能出现负数。 */
    const val NEAR_FIELD_MM = 1_000

    /**
     * 这一轮结束后，等多久再发下一轮：让两轮的开始相隔 [periodMillis]；这一轮本身超过周期时只隔 [MIN_GAP_MILLIS]。
     * @param elapsedMillis 这一轮从发起到结束用了多久。
     */
    fun delayBeforeNext(elapsedMillis: Long, periodMillis: Long = PERIOD_MILLIS): Long =
        (periodMillis - elapsedMillis.coerceAtLeast(0L)).coerceAtLeast(MIN_GAP_MILLIS)

    /** `RangingResult.getStatus()` → [RttResultStatus]（0 成功、2 不支持 802.11mc，其余都是失败）。 */
    fun resultStatusOf(code: Int): RttResultStatus = when (code) {
        STATUS_SUCCESS -> RttResultStatus.SUCCESS
        STATUS_RESPONDER_DOES_NOT_SUPPORT_IEEE80211MC -> RttResultStatus.NOT_SUPPORTED_BY_AP
        else -> RttResultStatus.FAIL
    }

    /** `onRangingFailure(code)` → [RttFailure]（2 是测距不可用，其余没说原因）。 */
    fun failureOf(code: Int): RttFailure = when (code) {
        STATUS_CODE_FAIL_RTT_NOT_AVAILABLE -> RttFailure.NOT_AVAILABLE
        else -> RttFailure.UNSPECIFIED
    }

    /** 信号从强到弱，一样强按地址。选目标和显示列表沿用同一比较规则。 */
    internal val strength = Comparator<WifiAccessPoint> { a, b ->
        val rssi = b.rssiDbm.compareTo(a.rssiDbm)
        if (rssi != 0) rssi else a.bssid.compareTo(b.bssid)
    }

    /**
     * 这一轮发给哪些接入点：[focus]（页面上选中的）排第一，其余按信号从强到弱，最多 [maxPeers] 个
     * （系统规定一次请求最多几个，`RangingRequest.getMaxPeers()`）。只取能测距的（[WifiAccessPoint.rangeable]）。
     */
    fun targets(aps: List<WifiAccessPoint>, focus: String?, maxPeers: Int): List<String> {
        if (maxPeers <= 0) return emptyList()
        val peers = ArrayList<WifiAccessPoint>()
        for (ap in aps) if (ap.rangeable) peers.add(ap)
        val order = if (focus == null) strength else Comparator { a, b ->
            val left = a.bssid == focus
            val right = b.bssid == focus
            if (left == right) strength.compare(a, b) else if (left) -1 else 1
        }
        peers.sortWith(order)
        return List(minOf(peers.size, maxPeers)) { peers[it].bssid }
    }

    // 系统常量（RangingResult / RangingResultCallback），抄在这里让纯计算不依赖 Android 类
    const val STATUS_SUCCESS = 0
    const val STATUS_RESPONDER_DOES_NOT_SUPPORT_IEEE80211MC = 2
    const val STATUS_CODE_FAIL_RTT_NOT_AVAILABLE = 2
}
