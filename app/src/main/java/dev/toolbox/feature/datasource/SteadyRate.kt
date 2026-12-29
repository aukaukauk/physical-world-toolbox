package dev.toolbox.feature.datasource

import kotlin.math.abs

/**
 * 「实际采样率」该写多少。
 *
 * 实测值只看最近一秒，读数的时间戳又多少有点抖，常常在「99」「100」「101」之间一秒跳几十次：看不清，
 * 每跳一次资料卡还要重排一遍。所以写上去以后不急着改：差得多（[FAR_GRIDS] 格以上）马上换；差得少时看
 * 最近一二十次平均差了多少，到大半格才换。一格是写得出的最后一位（10 Hz 以上是 1，以下是 0.1）；写着的和新测的
 * 分在 10 Hz 两边时按细的算，不然从 9.9 涨到 10.6 只差 0.7，永远够不上大半格。
 *
 * 纯计算，不碰 Android API。
 */
class SteadyRate {
    private var shown: Float? = null

    /** 最近这些次和 [shown] 平均差多少。 */
    private var drift = 0f

    /** 新来一个实测值 [hz]，返回该写的数，已经取到写得出的那一位；写不出时为 null。 */
    fun of(hz: Float?): Float? {
        val text = hz?.let(DetailFormat::rate)
        val was = shown
        if (text == null || was == null) return show(text?.toFloat())
        val grid = if (minOf(hz, was) >= WHOLE_FROM_HZ) 1f else 0.1f
        val off = hz - was
        if (abs(off) >= grid * FAR_GRIDS) return show(text.toFloat())
        drift += (off - drift) * SHARE
        if (abs(drift) < grid * ENOUGH_GRIDS) return was
        return show(DetailFormat.rate(was + drift)?.toFloat())
    }

    private fun show(value: Float?): Float? {
        shown = value
        drift = 0f
        return value
    }

    private companion object {
        /** 从这里起取整，见 [DetailFormat.rate]。 */
        const val WHOLE_FROM_HZ = 10f
        const val FAR_GRIDS = 3f
        const val ENOUGH_GRIDS = 0.75f

        /** 每次算进去多少：大约是最近 15 次的平均。 */
        const val SHARE = 1f / 15f
    }
}
