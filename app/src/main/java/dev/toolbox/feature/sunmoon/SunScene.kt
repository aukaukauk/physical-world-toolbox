package dev.toolbox.feature.sunmoon

/** 主读数区中间的大字写什么。 */
internal sealed interface SunHeadline {
    /** 离下一次日落、日出还有多少分钟。 */
    data class UntilSunset(val minutes: Long) : SunHeadline
    data class UntilSunrise(val minutes: Long) : SunHeadline

    /** 看的不是今天（或者往后一天多都等不到升落）：没有倒计时可写，写这一天的白天时长。 */
    data class Daylight(val millis: Long) : SunHeadline
    data object AlwaysUp : SunHeadline
    data object AlwaysDown : SunHeadline
}

/**
 * 太阳主图怎么画（纯数据）。
 *
 * @property arcProgress 太阳在日出到日落的弧上走到哪了，0 是日出、1 是日落；在地平线下、或者整天不落时为 null。
 */
internal data class SunScene(
    val kind: DayKind,
    val arcProgress: Float?,
    val headline: SunHeadline,
) {
    companion object {
        private const val MINUTE_MILLIS = 60_000L

        /**
         * [day] 这一天的 [momentMillis] 那一刻。
         *
         * @param today 看的是不是今天：换到别的日期时没有倒计时。
         */
        fun of(day: SkyDayReport, momentMillis: Long, today: Boolean): SunScene {
            val sun = day.sun
            return when (sun.kind) {
                DayKind.ALWAYS_UP -> SunScene(sun.kind, null, SunHeadline.AlwaysUp)
                DayKind.ALWAYS_DOWN -> SunScene(sun.kind, null, SunHeadline.AlwaysDown)
                DayKind.RISES_OR_SETS -> {
                    val up = isUp(sun, momentMillis)
                    SunScene(
                        kind = sun.kind,
                        arcProgress = if (up) {
                            progress(
                                millis = momentMillis,
                                from = sun.turns.lastOrNull { it.rising && it.timeMillis <= momentMillis }?.timeMillis,
                                to = sun.turns.firstOrNull { !it.rising && it.timeMillis > momentMillis }?.timeMillis,
                                length = sun.daylightMillis,
                            )
                        } else {
                            null
                        },
                        headline = (if (today) countdown(day, momentMillis, up) else null) ?: SunHeadline.Daylight(sun.daylightMillis),
                    )
                }
            }
        }

        /** 太阳这时在不在地平线上：看上一次是升还是落；这一天还没升落过，就和第一次相反。 */
        fun isUp(sun: SunDay, millis: Long): Boolean =
            sun.turns.lastOrNull { it.timeMillis <= millis }?.rising
                ?: sun.turns.firstOrNull()?.let { !it.rising }
                ?: (sun.kind == DayKind.ALWAYS_UP)

        /** 从 [from] 走到 [to] 要 [length]：走到几成了。已经过了 [from] 就从它起算，不然从 [to] 往回算。 */
        private fun progress(millis: Long, from: Long?, to: Long?, length: Long): Float {
            val span = length.coerceAtLeast(1).toDouble()
            val done = when {
                from != null && millis >= from -> (millis - from) / span
                to != null -> 1 - (to - millis) / span
                else -> 0.5
            }
            return done.toFloat().coerceIn(0f, 1f)
        }

        private fun countdown(day: SkyDayReport, millis: Long, up: Boolean): SunHeadline? {
            // 有的日子有两次日落（或日出），所以找现在以后的第一次
            val next = day.sun.turns.firstOrNull { it.rising != up && it.timeMillis > millis }?.timeMillis
                ?: (if (up) day.nextSunset else day.nextSunrise)?.takeIf { it > millis }
                ?: return null
            // 两头都先舍到整分钟再减，和页面上写的钟点对得上（15:30 离 19:46 是 4:16）
            val minutes = Math.floorDiv(next, MINUTE_MILLIS) - Math.floorDiv(millis, MINUTE_MILLIS)
            return if (up) SunHeadline.UntilSunset(minutes) else SunHeadline.UntilSunrise(minutes)
        }
    }
}

/** 月相圆盘的几何。 */
internal object MoonFace {
    /** 亮的一侧在不在右边：北半球盈月右边亮，南半球倒过来看，左右相反。 */
    fun litOnRight(waxing: Boolean, southern: Boolean): Boolean = waxing != southern

    /**
     * 明暗交界线在赤道上的横坐标（圆盘半径为 1，向右为正），[fraction] 是照亮比例：
     * 0 时和亮的那侧边缘重合（没有亮面），0.5 时是中线，1 时到了另一侧边缘。
     */
    fun terminator(fraction: Float, litOnRight: Boolean): Float =
        (if (litOnRight) -1f else 1f) * (2f * fraction.coerceIn(0f, 1f) - 1f)
}
