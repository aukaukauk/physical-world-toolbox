package dev.toolbox.ui.theme

import kotlin.math.ln

/*
 * 页面收回卡片时，内容怎么跟着框走。框自己的曲线是 [PageMotion.ContainerClose]。
 *
 * 内容的交接（盖底色、露出卡片上的字）按框这一帧的实际大小算，不另外计时：
 * 掉一两帧、换一种返回方式、展开到一半就返回，框和内容总是对得上。
 */

/**
 * 高度从 [from] 缩到 [to]，现在是 [now]：走完了几成（0 还没动，1 到了）。
 * 按比例算：人看大小看的是比例，快到卡片时的 100 像素比刚离开整屏时的 100 像素显眼得多。
 */
internal fun closeDone(from: Float, to: Float, now: Float): Float =
    if (from <= 0f || to <= 0f || now <= 0f || from <= to) 0f else (ln(from / now) / ln(from / to)).coerceIn(0f, 1f)

/**
 * 收回时内容怎么交接：底色先盖住页面，盖满以后再淡出、露出卡片上的字。只看框走完了几成。
 *
 * 展开到一半就返回时，从当时的样子接着走：[start] 是那时框的位置，[startCover] 是那时底色盖住的程度。
 */
internal class CloseHandOver(private val start: Float, private val startCover: Float) {
    private fun ramp(done: Float, from: Float, to: Float): Float {
        val left = 1f - start
        val now = if (left <= 0f) 1f else (done - start) / left
        return ((now - from) / (to - from)).coerceIn(0f, 1f)
    }

    /** 底色盖住页面的程度。 */
    fun cover(done: Float): Float {
        val ramp = ramp(done, COVER_FROM, COVER_TO)
        // 盖满就是整 1：下面拿它判断能不能开始淡出，不能差一个浮点误差
        return if (ramp >= 1f) 1f else startCover + (1f - startCover) * ramp
    }

    /** 盖满以后，这块底色还剩多浓。 */
    fun left(done: Float): Float = 1f - ramp(done, FADE_FROM, FADE_TO)

    private companion object {
        const val COVER_FROM = 0.42f
        const val COVER_TO = 0.66f

        // 底色没盖满时下面不画卡片（见 `PageLayer.kt` 的 PageOverlay），所以淡出要在盖满之后才开始
        const val FADE_FROM = 0.68f
        const val FADE_TO = 0.88f
    }
}
