package dev.toolbox.ui.components

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.animation.AnimationUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.core.measure.DigitPacer

/*
 * 跟着传感器跳的读数怎么传。
 *
 * 读数每秒变几十次。把格式化好的字符串当参数一层层往下传的话，每变一次，从读状态的地方到写数字的地方整条都要重组，
 * 重组又让页面重新布局、整个窗口重画，真正变了的只是几个数字。所以读数控件（[NumericText]、[HeroReading]、[ReadingCard]、
 * [FadingReading] 等）都另有一个收 `() -> String` 的版本：谁写数字谁去读，读到的变了只更新那几个字，页面一次都不重组。
 *
 * 页面里的写法：Route 不用 `by` 取值，把 `State` 传给页面；页面里跟着读数变的都写成 `{ state.value… }`，
 * 决定版式的（有没有读数、出错没有、录没录）用 [rememberStructure] 取出来，变了才重组。
 *
 * 图形每帧跟着读数走，数字不用：换多快统一在这里按 [DigitPace] 控制，页面只管给最新的。
 */

/**
 * 从一直在变的状态里取出决定版式的那部分，变了才重组。
 *
 * 结果和 `derivedStateOf` 一样。但后者被组合读着时，依赖的状态每变一次，Compose 都要走一趟重组的流程去问它变了没有，
 * 读数一秒来六十次就白走六十趟；这里在组合外面盯着，没变就到此为止。
 *
 * @param keys [calculation] 用到的东西换成了另一个对象（不是状态的值变了）时从头来，和 `remember` 一样。
 * @param calculation 取哪些、怎么拼。结果按内容比较，里面别放跟着读数变的数。
 */
@Composable
fun <R> rememberStructure(vararg keys: Any?, calculation: () -> R): State<R> = remember(*keys) { Structure(calculation) }

private class Structure<R>(private val calculation: () -> R) : State<R>, RememberObserver, Watched {
    private val kept = mutableStateOf(Snapshot.withoutReadObservation(calculation))

    override val value: R get() = kept.value

    /** 重新算一次，记下算的时候读了哪些状态，它们再变时又会来。 */
    override fun refresh() {
        kept.value = StructureWatcher.read(this, calculation)
    }

    override fun onRemembered() = refresh()

    override fun onForgotten() = StructureWatcher.forget(this)

    override fun onAbandoned() = Unit
}

/** 用到的状态变了，要重新算一次的东西。 */
private interface Watched {
    fun refresh()
}

/** 盯着各个 [Watched] 用到的状态。整个应用一份，只在主线程上用。 */
private object StructureWatcher {
    private val main = Handler(Looper.getMainLooper())
    private val observer = SnapshotStateObserver { changed ->
        if (Looper.myLooper() === main.looper) round(changed) else main.post { round(changed) }
    }.apply { start() }
    private val refresh: (Watched) -> Unit = { it.refresh() }

    /** 这一轮通知是几点，0 是不在一轮里。 */
    private var roundAt = 0L

    /**
     * 现在几点。同一轮通知、同一帧里问到的都一样。
     *
     * 一处读数可能有两份（[ReadingCardRow] 里一份用来量字号，一份画出来），各按各的节奏换字。钟只要差一毫秒，两份就会
     * 慢慢错开，一份换了、另一份还没换：数字没变，字号却在跳。
     */
    fun now(): Long = if (roundAt != 0L) roundAt else AnimationUtils.currentAnimationTimeMillis()

    private fun round(notify: () -> Unit) {
        val outer = roundAt
        if (outer == 0L) roundAt = SystemClock.uptimeMillis()
        try {
            notify()
        } finally {
            roundAt = outer
        }
    }

    fun <R> read(of: Watched, calculation: () -> R): R {
        var result: R? = null
        observer.observeReads(of, refresh) { result = calculation() }
        @Suppress("UNCHECKED_CAST")
        return result as R
    }

    fun forget(of: Watched) = observer.clear(of)

    fun at(millis: Long, action: Runnable) = main.postAtTime(action, millis)

    fun cancel(action: Runnable) = main.removeCallbacks(action)
}

/**
 * 一个一直在变的读数。
 *
 * [text] 由写数字的控件在自己更新时读；[absent] 只在「有没有读数」变了时才通知，组合里可以放心读。
 *
 * @param source 已格式化好的读数，还没有时是 null 或者 [missing]。
 */
@Stable
internal class LiveReading(source: () -> String?, missing: String?, last: LastText, pace: DigitPace) : RememberObserver {
    // 有没有、写什么都要问，只格式化一次；格式化出来还是那几个字时也不往下通知
    private val now = derivedStateOf { source()?.takeIf { it != missing } }
    private val gone = Structure { now.value == null }
    private val digits = PacedDigits({ now.value }, last, pace)

    val absent: Boolean get() = gone.value

    /** 有读数时是读数；读数没了以后停在最后一次的，淡出时画的还是它。 */
    val text: () -> String = { digits.value }

    override fun onRemembered() {
        gone.onRemembered()
        digits.refresh()
    }

    override fun onForgotten() {
        gone.onForgotten()
        digits.stop()
    }

    override fun onAbandoned() = Unit
}

/** 按 [DigitPacer] 的节奏换的字，读数再快也只有真的换字时才通知写数字的控件。 */
private class PacedDigits(private val source: () -> String?, private val last: LastText, pace: DigitPace) : State<String>, Watched {
    private val pacer = DigitPacer(pace)
    private val written = mutableStateOf(last.value)
    private var due = NOT_WAITING
    private val retry = Runnable {
        // 按约好的时刻算，不按醒来的时刻：一起约的两份算出来才一样
        val millis = due
        due = NOT_WAITING
        offer(StructureWatcher.read(this, source), millis)
    }

    init {
        offer(Snapshot.withoutReadObservation(source), StructureWatcher.now())
    }

    override val value: String get() = written.value

    override fun refresh() = offer(StructureWatcher.read(this, source), StructureWatcher.now())

    private fun offer(text: String?, millis: Long) {
        var wait = pacer.offer(text, millis)
        // 只差几毫秒就算到了，不然又要等下一个读数
        if (wait in 1..NEAR_MILLIS) wait = pacer.offer(text, millis + wait)
        if (wait > 0L) {
            // 读数还在来的话，到点以后来的头一个就换上了，和图形画在同一帧。这里晚一点，只管不再来的时候补上最后一个：
            // 准点去换多半落在曲线不画的那一帧，一秒要多画好几帧
            val at = millis + wait + SPARE_MILLIS
            // 已经约好更早的就不再约
            if (at < due) {
                StructureWatcher.cancel(retry)
                due = at
                StructureWatcher.at(at, retry)
            }
            return
        }
        cancelRetry()
        if (text != null) {
            last.value = text
            written.value = text
        }
    }

    fun stop() {
        cancelRetry()
        StructureWatcher.forget(this)
    }

    private fun cancelRetry() {
        if (due == NOT_WAITING) return
        StructureWatcher.cancel(retry)
        due = NOT_WAITING
    }

    private companion object {
        const val NOT_WAITING = Long.MAX_VALUE

        /** 不到 60 Hz 的半帧。 */
        const val NEAR_MILLIS = 8L

        /** 比 20 Hz 的一拍长；一秒来 10 个的（数据源列表）也等得到下一个。 */
        const val SPARE_MILLIS = 60L
    }
}

/** 最后一次的读数，不是状态。 */
internal class LastText(var value: String = "")

/** 页面锁定着，读数停住了；由 [ToolScaffold] 的 `held` 提供。 */
internal val LocalReadingsHeld = compositionLocalOf { false }

/**
 * 见 [LiveReading]。[missing] 是「没有读数」时 [source] 给的字；只认 null 时传 null。[pace] 是数字换多快。
 *
 * 有两种时候不等节奏，当时就写最新的：
 * - 按下锁定（[LocalReadingsHeld]）：不然最后那一下等到按下以后才换，看着像没锁住；
 * - 单位 [unit] 换了：不然新的单位配着旧的数（「1.00 cm」）。
 */
@Composable
internal fun rememberLiveReading(
    missing: String?,
    pace: DigitPace = DigitPace.MAIN,
    unit: String? = null,
    source: () -> String?,
): LiveReading {
    val last = remember { LastText() }
    val now = if (LocalReadingsHeld.current) DigitPace.DIRECT else pace
    return remember(source, missing, now, unit) { LiveReading(source, missing, last, now) }
}

/** 直接写数字、不管有没有读数的地方：把 [source] 放慢到 [pace]。 */
@Composable
internal fun rememberPacedText(pace: DigitPace = DigitPace.CALM, source: () -> String): () -> String =
    rememberLiveReading(missing = null, pace, source = source).text

/** 读数控件过渡时画着的内容：写什么、单位是什么。 */
internal data class ShownReading(val text: () -> String, val unit: String?) {
    companion object {
        val Blank = ShownReading({ "" }, null)
    }
}
