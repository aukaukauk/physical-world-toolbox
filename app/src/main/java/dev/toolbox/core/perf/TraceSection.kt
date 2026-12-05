package dev.toolbox.core.perf

import android.os.Trace

/**
 * 在 systrace / Perfetto 的时间线上标出一段 [name]（`android.os.Trace`，所有包里都有，没开抓取时几乎不花时间），
 * 同时量这段用了多少毫秒，交给调用方打日志。相机、AR 的打开和释放各步骤用它，真机上对照 logcat 和 Perfetto 看卡在哪一步。
 *
 * 只能在同一个线程上开始和结束，所以只包同步执行的代码。
 */
inline fun traceMillis(name: String, block: () -> Unit): Long {
    val begin = System.nanoTime()
    Trace.beginSection(name)
    try {
        block()
    } finally {
        Trace.endSection()
    }
    return (System.nanoTime() - begin) / 1_000_000
}
