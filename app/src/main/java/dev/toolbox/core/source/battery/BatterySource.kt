package dev.toolbox.core.source.battery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.DataSource
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.util.concurrent.atomic.AtomicReference

/** 电流多久读一次：每秒 4 次。系统的电流值本身一般也就每秒更新一两次，再快没有意义。 */
const val BATTERY_POLL_MILLIS = 250L

/**
 * 电池数据源。
 *
 * - 电压、温度、电量、充电状态、电源、健康、类型、循环次数来自粘性广播 `ACTION_BATTERY_CHANGED`：
 *   订阅时注册接收器（注册当下就拿到最近一份），状态变了系统再发。
 * - 电流来自 `BatteryManager.getIntProperty(BATTERY_PROPERTY_CURRENT_NOW)`，没有广播，只能轮询：
 *   有人订阅时每 [BATTERY_POLL_MILLIS] 读一次，和最近一份广播状态一起发出。单位和正负号按 [BatteryCurrent] 换算，
 *   换算器跨订阅保留，同一台机器认出来的约定不用每次重认。
 * - 电量计的剩余电荷（`BATTERY_PROPERTY_CHARGE_COUNTER`）和系统估的充满时间（`computeChargeTimeRemaining()`）
 *   约每秒读一次，附在读数上（[BatteryCounters]）；本机不报的为 null。没接电源时系统对充满时间一律答「算不出」，不去问。
 * - 没有订阅者或 app 不在前台时注销接收器、停止轮询（[shareWhileForeground]）。
 *
 * 日志标签 `BatterySource` 打印每次注册、注销，和认出来的电流约定（单位、正负号），在真机上对照用。
 */
class BatterySource(
    private val context: Context,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
    private val pollMillis: Long = BATTERY_POLL_MILLIS,
) : DataSource<BatteryReading> {
    override val key: SourceKey = DataSourceId.BATTERY.key
    override val id = DataSourceId.BATTERY
    override val info: BatteryInfo = BatteryInfo()

    private val manager: BatteryManager? = context.getSystemService(BatteryManager::class.java)

    private val normalizer = CurrentNormalizer { c ->
        Log.i(TAG, "current convention unit=${c.unit} inverted=${c.inverted}")
    }

    // 广播在这条线程上收，不占主线程
    private val handler: Handler by lazy { Handler(HandlerThread("battery").apply { start() }.looper) }

    override val readings: SharedFlow<BatteryReading> = flow {
        val latest = AtomicReference(BatteryState.UNKNOWN)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                latest.set(intent.toBatteryState())
            }
        }
        val sticky = ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            null,
            handler,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        sticky?.let { latest.set(it.toBatteryState()) }
        Log.i(TAG, "register")
        try {
            emitAll(
                batteryPolling(
                    intervalMillis = pollMillis,
                    readRawCurrent = ::readRawCurrent,
                    latestState = latest::get,
                    normalizer = normalizer,
                    clockNanos = SystemClock::elapsedRealtimeNanos,
                    readCounters = ::readCounters,
                ),
            )
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
            Log.i(TAG, "unregister")
        }
    }
        // getIntProperty 是一次跨进程调用，放在 IO 上
        .flowOn(Dispatchers.IO)
        .shareWhileForeground(foreground, scope)

    /** 只跟着广播走的那部分：电量、温度、电源。不读电流，只显示这几样的地方（首页的格子）用它。 */
    val states: SharedFlow<BatteryState> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(intent.toBatteryState())
            }
        }
        val sticky = ContextCompat.registerReceiver(
            context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), null, handler, ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        sticky?.let { trySend(it.toBatteryState()) }
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }
        .conflate()
        .flowOn(Dispatchers.IO)
        .shareWhileForeground(foreground, scope)

    private fun readRawCurrent(): Int =
        manager?.let { runCatching { it.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }.getOrNull() }
            ?: BatteryCurrent.UNSUPPORTED

    private fun readCounters(state: BatteryState): BatteryCounters {
        val m = manager ?: return BatteryCounters.NONE
        return BatteryMath.counters(
            chargeCounter = runCatching { m.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) }.getOrNull(),
            chargeTimeRemaining = if (state.plugged == BatteryPlugged.NONE) null else runCatching { m.computeChargeTimeRemaining() }.getOrNull(),
        )
    }

    private fun Intent.toBatteryState(): BatteryState = BatteryMath.parseState(
        int = { k -> if (hasExtra(k)) getIntExtra(k, 0) else null },
        string = { k -> getStringExtra(k) },
        sdkInt = Build.VERSION.SDK_INT,
    )

    private companion object {
        const val TAG = "BatterySource"
    }
}

/**
 * 轮询循环：立即读一次，之后每 [intervalMillis] 一次，直到被取消。不碰 Android 对象，单元测试用虚拟时间覆盖。
 *
 * @param readRawCurrent 读系统的电流整数；本机不上报时返回 [BatteryCurrent.UNSUPPORTED]。
 * @param latestState 最近一份广播状态。
 * @param readCounters 读剩余电荷、充满时间，传进去的是同一刻的 [latestState]；变得慢，每 [countersEvery] 次轮询读一次（默认约每秒），
 *   中间沿用上一次的。
 */
internal fun batteryPolling(
    intervalMillis: Long,
    readRawCurrent: () -> Int,
    latestState: () -> BatteryState,
    normalizer: CurrentNormalizer,
    clockNanos: () -> Long,
    readCounters: (BatteryState) -> BatteryCounters = { BatteryCounters.NONE },
    countersEvery: Int = COUNTERS_EVERY_POLLS,
): Flow<BatteryReading> = flow {
    require(intervalMillis > 0) { "轮询间隔必须为正" }
    require(countersEvery > 0) { "计数的读取间隔必须为正" }
    var counters = BatteryCounters.NONE
    var tick = 0
    while (true) {
        val state = latestState()
        val current = normalizer.next(readRawCurrent(), state)
        if (tick == 0) counters = readCounters(state)
        tick = (tick + 1) % countersEvery
        emit(
            BatteryReading(
                currentMilliAmps = current,
                state = state,
                timestampNanos = clockNanos(),
                chargeCounterMicroAmpHours = counters.chargeCounterMicroAmpHours,
                chargeTimeRemainingMillis = counters.chargeTimeRemainingMillis,
            ),
        )
        delay(intervalMillis)
    }
}

/** 剩余电荷、充满时间每隔几次轮询读一次：250 ms × 4 ≈ 1 秒。 */
internal const val COUNTERS_EVERY_POLLS = 4
