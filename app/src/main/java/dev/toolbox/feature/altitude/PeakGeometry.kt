package dev.toolbox.feature.altitude

import kotlin.math.sqrt

/** 海拔落在主读数区那座山的什么高度。纯函数，单元测试覆盖。 */
internal object PeakGeometry {
    /** 山顶代表的海拔：珠穆朗玛峰，8848.86 m。 */
    const val SUMMIT_METERS = 8848.86

    /** 水底代表的海拔：校准时能填的最低海拔，比最低的陆地（死海岸边，约 −430 m）再低一点。 */
    const val FLOOR_METERS = -500.0

    /** 水底、海平面和山顶在山坡上的位置（0 山脚，1 山尖）。两头各让出一截：圆点不被圆角切掉，也不盖住山尖。 */
    const val FLOOR = 0.13f
    const val SEA_LEVEL = 0.36f
    const val SUMMIT = 0.93f

    /**
     * 圆点在山坡上的位置，从海平面往上、往下都按平方根取：多数人在几百米以下，按比例画全挤在水面上。
     * 比水底还低按水底、超过山顶按山顶；没有有效海拔时为 null。
     */
    fun spot(altitudeMeters: Double?): Float? {
        if (altitudeMeters == null || !altitudeMeters.isFinite()) return null
        val (end, endMeters) = if (altitudeMeters < 0) FLOOR to FLOOR_METERS else SUMMIT to SUMMIT_METERS
        val share = sqrt((altitudeMeters / endMeters).coerceAtMost(1.0)).toFloat()
        return SEA_LEVEL + (end - SEA_LEVEL) * share
    }
}
