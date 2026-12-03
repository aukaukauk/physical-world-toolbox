package dev.toolbox.core.source

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestCoroutineScheduler

/** 测试用的帧时钟：虚拟时间里每 [periodMillis] 一帧（帧在 periodMillis 的整数倍上），返回帧时间（纳秒）。 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class TestFrameClock(
    private val scheduler: TestCoroutineScheduler,
    private val periodMillis: Long = 10,
) : FrameClock {
    override suspend fun awaitFrame(): Long {
        val now = scheduler.currentTime
        val next = (now / periodMillis + 1) * periodMillis
        delay(next - now)
        return next * 1_000_000L
    }
}
