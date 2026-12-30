package dev.toolbox.core

/**
 * 一条读数还新不新鲜，中间离开过页面的也算得对：离开时还新鲜的，从回来那一刻（[resume]）重新算起，等新读数的
 * 这一会儿接着显示它；离开时就已经过时的，回来还是过时。时刻都是 `elapsedRealtimeNanos` 基准。
 *
 * @param isFresh 页面自己的规则：在 `at` 收到的读数，到 `now` 还算不算新鲜。
 */
class KeptFreshness(private val isFresh: (at: Long, now: Long) -> Boolean) {
    @Volatile
    private var resumedAt = Long.MIN_VALUE

    @Volatile
    private var fresh = false

    /** 重新开始收读数。 */
    fun resume(now: Long) {
        resumedAt = if (fresh) now else Long.MIN_VALUE
    }

    fun check(at: Long, now: Long): Boolean = isFresh(maxOf(at, resumedAt), now).also { fresh = it }
}
