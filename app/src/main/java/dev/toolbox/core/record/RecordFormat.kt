package dev.toolbox.core.record

import dev.toolbox.core.fixed
import dev.toolbox.core.tr
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * 录制相关的数字格式（纯函数，单元测试覆盖）。界面、按钮、列表、详情页都用这一份，写法一致。
 * 数字不分语言，单位用国际写法；中文的「今天 / 昨天」在页面里按 [RecordTime] 取文案。
 */
object RecordFormat {

    /** 时长：「0:05」「2:13」「1:02:03」（列表、详情页，同设计稿）。负数当 0。 */
    fun duration(millis: Long): String = clock(millis.coerceAtLeast(0) / 1000, "%d:%02d")

    /** 录制按钮上的计时：「00:12」「12:34」「1:02:03」，分钟补足两位，跳秒时宽度不变。 */
    fun timer(nanos: Long): String = clock(nanos.coerceAtLeast(0) / 1_000_000_000, "%02d:%02d")

    /** 满一小时写「时:分:秒」，不满时按 [underHour] 写分和秒。 */
    private fun clock(seconds: Long, underHour: String): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, underHour, m, s)
    }

    /**
     * 文件大小，按 1000 进位：「512 B」「12.3 KB」「125 KB」「1.5 MB」「2.0 GB」。
     * 小于 100 时一位小数，否则取整。
     */
    fun bytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0)
        if (b < 1000) return "$b B"
        val units = arrayOf("KB", "MB", "GB")
        var value = b / 1000.0
        var unit = 0
        // 先取整再比较：999.96 KB 四舍五入后是 1000，要进到 MB
        while (unit < units.lastIndex && roundForDisplay(value) >= 1000.0) {
            value /= 1000.0
            unit++
        }
        val text = if (value < 99.95) fixed(value, 1) else fixed(value, 0)
        return "$text ${units[unit]}"
    }

    private fun roundForDisplay(value: Double): Double =
        if (value < 99.95) Math.round(value * 10) / 10.0 else Math.round(value).toDouble()

    /** 行数，千分位：「6,650」。 */
    fun rows(rows: Long): String = String.format(Locale.ROOT, "%,d", rows.coerceAtLeast(0))
}

/** 记录的开始时间该怎么写：今天 / 昨天只写时刻，今年写月日，更早写年月日。 */
data class RecordTime(val kind: Kind, val year: Int, val month: Int, val day: Int, val clock: String) {
    enum class Kind { TODAY, YESTERDAY, THIS_YEAR, EARLIER }

    companion object {
        fun of(epochMillis: Long, nowMillis: Long, zone: ZoneId): RecordTime {
            val t = Instant.ofEpochMilli(epochMillis).atZone(zone)
            val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
            val date = t.toLocalDate()
            val kind = when {
                date == today -> Kind.TODAY
                date == today.minusDays(1) -> Kind.YESTERDAY
                date.year == today.year -> Kind.THIS_YEAR
                else -> Kind.EARLIER
            }
            return RecordTime(kind, t.year, t.monthValue, t.dayOfMonth, String.format(Locale.ROOT, "%02d:%02d", t.hour, t.minute))
        }
    }
}

/** 录制的默认标题。 */
object RecordTitles {
    /**
     * 「工具名 + 月日 时:分」，例如「声级计 12月3日 20:45」「Level Dec 3 20:45」。标题是写进记录里的数据，ViewModel 里
     * 按当时的语言生成，不经过资源，换了语言也不改。用户可以在详情页改名。
     */
    fun default(toolName: String, epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(epochMillis).atZone(zone)
        val day = tr("${t.monthValue}月${t.dayOfMonth}日", "${MONTHS[t.monthValue - 1]} ${t.dayOfMonth}")
        return String.format(Locale.ROOT, "%s %s %02d:%02d", toolName, day, t.hour, t.minute)
    }

    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** 两种语言的写法都认：换语言以前录的也要去得掉。 */
    private val DEFAULT_TIME = Regex(""" (\d{1,2}月\d{1,2}日|(${MONTHS.joinToString("|")}) \d{1,2}) \d{2}:\d{2}$""")

    /** 标题去掉 [default] 加在后面的时间：旁边已经写着开始时间，不用再写一遍。自己改过的名字原样返回。 */
    fun withoutTime(title: String): String = title.replace(DEFAULT_TIME, "").ifBlank { title }
}
