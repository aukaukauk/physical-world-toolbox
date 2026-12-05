package dev.toolbox.core.source.gnss

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssNavigationMessage
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.Executor

/**
 * 一条导航电文（`GnssNavigationMessage` 的拷贝）。
 *
 * @property type 电文类型，`星座号 × 256 + 子类型`（GPS L1 C/A 是 0x0101，Galileo I/NAV 是 0x0601）。
 * @property messageId GPS 子帧 4、5 是页号 1–25，子帧 1–3 是 −1；其余星座见系统文档。
 * @property submessageId GPS、北斗是子帧号 1–5，Galileo I/NAV 是字类型。
 * @property status 系统的校验结果：0 未知、1 校验通过、2 校验没过但已修正。
 * @property data 原始字节（系统数组的拷贝，大端、高位在前）。之后谁也不改它。
 */
class GnssNavMessage(
    val type: Int,
    val svid: Int,
    val messageId: Int,
    val submessageId: Int,
    val status: Int,
    val data: ByteArray,
)

/**
 * 导航电文数据源发出的一条：状态变化（[message] 为 null）或收到一条电文（状态 [GnssRawStatus.RUNNING]）。
 * 时间戳是回调到达的时刻（电文本身不带开机时钟时间）。
 */
data class GnssNavReading(
    val status: GnssRawStatus,
    val message: GnssNavMessage?,
    override val timestampNanos: Long,
) : Reading

/**
 * 导航电文数据源（`LocationManager.registerGnssNavigationMessageCallback`），每收到一条电文发一份 [GnssNavReading]。
 * 只给「导航电文」一个工具用，所以没有 `DataSourceId`、不进数据源列表。
 *
 * - 订阅时注册电文回调，同时向 GPS 提供者请求每秒一次的定位把接收机拉起来（同 [GnssMeasurementSource]），定位结果丢掉。
 * - Android 12 起系统不再通过 `onStatusChanged` 报「不支持」，改看 `GnssCapabilities.hasNavigationMessages()`；
 *   能力位说不支持时先发一份 [GnssRawStatus.NOT_SUPPORTED]，照样注册（有的机型能力位报错），真收到电文就改成正在运行。
 * - 没有精确位置权限、没有 GPS 提供者时不注册，发一份 [GnssRawStatus.NOT_ALLOWED] / [GnssRawStatus.NOT_SUPPORTED] 后结束。
 * - 电文是一阵一阵来的（北斗 D2 每颗星约 0.6 秒一条），回调里只 `trySend`，后面带 512 条丢最旧的缓冲。
 *
 * 日志标签 `GnssNavMessageSource` 打印每次注册和注销。
 */
class GnssNavigationMessageSource(
    private val context: Context,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) {
    private val manager: LocationManager? = context.getSystemService(LocationManager::class.java)

    // 回调在这条线程上拷贝数据，不占主线程
    private val handler: Handler by lazy { Handler(HandlerThread("gnss-navmsg").apply { start() }.looper) }
    private val executor = Executor { handler.post(it) }

    @SuppressLint("MissingPermission")
    val readings: SharedFlow<GnssNavReading> = callbackFlow {
        val lm = manager
        fun status(value: GnssRawStatus) = GnssNavReading(value, null, SystemClock.elapsedRealtimeNanos())

        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (lm == null || !lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            Log.i(TAG, "没有 GPS，不注册")
            trySend(status(GnssRawStatus.NOT_SUPPORTED))
            close()
            return@callbackFlow
        }
        if (!fine) {
            Log.i(TAG, "没有精确位置权限，不注册")
            trySend(status(GnssRawStatus.NOT_ALLOWED))
            close()
            return@callbackFlow
        }

        val capable = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || hasNavigationMessages(lm)
        trySend(status(if (capable) GnssRawStatus.STARTING else GnssRawStatus.NOT_SUPPORTED))

        val callback = object : GnssNavigationMessage.Callback() {
            override fun onGnssNavigationMessageReceived(event: GnssNavigationMessage) {
                val message = GnssNavMessage(
                    type = event.type,
                    svid = event.svid,
                    messageId = event.messageId,
                    submessageId = event.submessageId,
                    status = event.status,
                    data = event.data.copyOf(),
                )
                trySend(GnssNavReading(GnssRawStatus.RUNNING, message, SystemClock.elapsedRealtimeNanos()))
            }

            // Android 12 起这个回调只会报一次 READY，不能靠它判断「不支持」；以前的系统照它走
            @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
            override fun onStatusChanged(code: Int) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
                val next = when (code) {
                    GnssNavigationMessage.Callback.STATUS_NOT_SUPPORTED -> GnssRawStatus.NOT_SUPPORTED
                    GnssNavigationMessage.Callback.STATUS_LOCATION_DISABLED -> GnssRawStatus.LOCATION_DISABLED
                    else -> return
                }
                Log.i(TAG, "onStatusChanged $code")
                trySend(status(next))
            }
        }
        // 只为让接收机保持工作，结果不用
        val keepAlive = LocationListener { }
        val registered = try {
            val ok = register(lm, callback)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, keepAlive, handler.looper)
            ok
        } catch (e: SecurityException) {
            Log.w(TAG, "注册被拒绝", e)
            lm.unregisterGnssNavigationMessageCallback(callback)
            lm.removeUpdates(keepAlive)
            trySend(status(GnssRawStatus.NOT_ALLOWED))
            close()
            return@callbackFlow
        }
        if (!registered && capable) {
            Log.i(TAG, "registerGnssNavigationMessageCallback 返回 false")
            trySend(status(GnssRawStatus.NOT_SUPPORTED))
        }
        Log.i(TAG, "register sdk=${Build.VERSION.SDK_INT} capable=$capable registered=$registered")
        awaitClose {
            lm.unregisterGnssNavigationMessageCallback(callback)
            lm.removeUpdates(keepAlive)
            Log.i(TAG, "unregister")
        }
    }
        .buffer(BUFFER_CAPACITY, BufferOverflow.DROP_OLDEST)
        .shareWhileForeground(foreground, scope)

    @SuppressLint("MissingPermission")
    private fun register(lm: LocationManager, callback: GnssNavigationMessage.Callback): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lm.registerGnssNavigationMessageCallback(executor, callback)
        } else {
            @Suppress("DEPRECATION")
            lm.registerGnssNavigationMessageCallback(callback, handler)
        }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun hasNavigationMessages(lm: LocationManager): Boolean =
        runCatching { lm.gnssCapabilities.hasNavigationMessages() }.getOrDefault(true)

    private companion object {
        const val TAG = "GnssNavMessageSource"
        const val BUFFER_CAPACITY = 512
    }
}
