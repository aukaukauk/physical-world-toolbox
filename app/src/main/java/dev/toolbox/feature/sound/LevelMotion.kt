package dev.toolbox.feature.sound

import kotlin.math.abs

/*
 * 声级计的电平条。新的读数每 20 ms 来一次，每一拍往最新的读数靠近一截（见 `glide`）。
 * 这里只管「走到哪了」，每一拍走几成由界面给。纯计算，单元测试覆盖。
 */

/** 电平条。画出来只有「亮几段」这一个数：没变就不用重画。 */
internal class LevelMotion(levelDb: Float) {
    private var shown = levelDb

    /** 现在亮几段。 */
    val lit: Int get() = SoundMath.litSegments(shown)

    /** 往 [levelDb] 靠近，升 [up] 成或者落 [down] 成，返回是不是还没到。 */
    fun approach(levelDb: Float, up: Float, down: Float = up): Boolean {
        shown += (levelDb - shown) * (if (levelDb > shown) up else down)
        if (abs(levelDb - shown) >= NEAR_DB) return true
        shown = levelDb
        return false
    }

    private companion object {
        /** 一段有好几分贝宽，差这么点看不出来。 */
        const val NEAR_DB = 0.05f
    }
}
