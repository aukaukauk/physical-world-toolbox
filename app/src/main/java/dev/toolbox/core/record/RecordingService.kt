package dev.toolbox.core.record

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.toolbox.MainActivity
import dev.toolbox.R
import dev.toolbox.ToolboxApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 后台录制时的前台服务：挂一条通知（时长、「停止」），让系统在切走、锁屏后留着进程和传感器；拿着唤醒锁，处理器不睡，
 * 读数才不会断。录制本身在 [BackgroundRecorder] 里，它停了这个服务就跟着退。
 *
 * 只在用户点了「录制」时启动（那时 app 在前台），不会自己启动；进程被系统结束后不重启，那条记录标成「未正常结束」。
 */
class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recorder get() = (application as ToolboxApp).container.background
    private var wakeLock: PowerManager.WakeLock? = null
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            recorder.stop()
            if (recorder.state.value == null) stopSelf()
            return START_NOT_STICKY
        }
        // 系统要求启动后马上挂通知，哪怕录制已经结束了
        val state = recorder.state.value
        if (!enterForeground(state)) {
            recorder.stop()
            stopSelf()
        } else if (state == null) {
            leave()
        } else if (!watching) {
            watching = true
            stayAwake()
            scope.launch {
                recorder.state.first { it == null }
                leave()
            }
        }
        return START_NOT_STICKY
    }

    // 类型是编译期常量；ServiceCompat 按系统版本去掉旧系统不认识的
    @SuppressLint("InlinedApi")
    private fun enterForeground(state: BackgroundState?): Boolean {
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
            (if (state?.usesMicrophone == true) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(state), type)
            true
        } catch (e: RuntimeException) {
            // app 已经不在前台、麦克风权限刚被收回：系统不让挂
            Log.w(TAG, "前台服务启动失败", e)
            false
        }
    }

    private fun leave() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** 唤醒锁带期限，到期前续上：万一没走到 [onDestroy]，也不会一直占着。 */
    private fun stayAwake() {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "toolbox:recording")
            .apply { setReferenceCounted(false) }
        wakeLock = lock
        scope.launch {
            while (true) {
                lock.acquire(WAKE_MILLIS)
                delay(WAKE_MILLIS / 2)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notification(state: BackgroundState?): android.app.Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.recording_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_recording)
            .setContentTitle(state?.name ?: getString(R.string.recording_channel))
            .setContentText(getString(R.string.records_status_recording))
            .setWhen(state?.startedAtEpochMillis ?: System.currentTimeMillis())
            .setUsesChronometer(true)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, getString(R.string.recording_notification_stop), stop)
            .build()
    }

    companion object {
        private const val TAG = "RecordingService"
        private const val ACTION_STOP = "dev.toolbox.action.STOP_RECORDING"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 1
        private const val WAKE_MILLIS = 20 * 60_000L

        /** 录制已经开始（[BackgroundRecorder.start] 返回 true）之后调。 */
        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java))
    }
}
