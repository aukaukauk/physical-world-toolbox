package dev.toolbox.feature.altitude

import kotlin.math.sqrt

/** 海拔落在主读数区那座山的什么高度。纯函数，单元测试覆盖。 */
internal object PeakGeometry {
    /** 山顶代表的海拔：珠穆朗玛峰，8848.86 m。 */
    const val SUMMIT_METERS = 8848.86

    /** 海平面和山顶在山坡上的位置（0 山脚，1 山尖）。两头各让出一截：圆点不被圆角切掉，也不盖住山尖。 */
    const val SEA_LEVEL = 0.17f
    const val SUMMIT = 0.93f

    /**
     * 圆点在山坡上的位置，按海拔的平方根取：多数人在几百米以下，按比例画全挤在山脚。
     * 海平面以下按海平面、超过山顶按山顶；没有有效海拔时为 null。
     */
    fun spot(altitudeMeters: Double?): Float? {
        if (altitudeMeters == null || !altitudeMeters.isFinite()) return null
        val share = sqrt((altitudeMeters / SUMMIT_METERS).coerceIn(0.0, 1.0)).toFloat()
        return SEA_LEVEL + (SUMMIT - SEA_LEVEL) * share
    }
}
