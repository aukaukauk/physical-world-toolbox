package dev.toolbox.core.source

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * 传感器读数到达的那条线程，页面对读数的轻活（平滑、换算、拼一份状态）也在它上面做。
 *
 * 传感器一秒来一两百条读数。每条都交给 [Dispatchers.Default] 的话，收、分发、平滑、换算各在一个协程里，
 * 一条读数要叫醒两三条线程，手机放着不动也一直在切换线程，花掉的时间比计算本身多得多。
 * 都留在回调所在的线程上，一条读数从到达到算完是一口气做完的，不换线程。
 *
 * 只放几十微秒以内的计算；FFT、解析大块数据、读写文件照旧用 [Dispatchers.Default] 或 IO，免得挡住后面的读数。
 */
object SensorThread {
    /** 单元测试里没有这条线程，用 [Dispatchers.Default]。 */
    @Volatile
    var dispatcher: CoroutineDispatcher = Dispatchers.Default
        internal set
}
