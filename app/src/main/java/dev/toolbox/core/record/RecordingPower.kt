package dev.toolbox.core.record

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import dev.toolbox.core.settings.AppSettings

/**
 * 系统的省电策略会不会打断录制。有的系统在切到别的应用后把整个进程冻住，前台服务和唤醒锁都不算数，
 * 只有用户把本应用设成不受限制才躲得开，所以开始录制前提示一次。
 */
interface RecordingPower {
    /** 开始录制前要不要提示。 */
    fun shouldAsk(): Boolean

    /** 勾了「不再提醒」。 */
    fun stopAsking()

    /** 打开系统的应用信息页，省电策略在里面。 */
    fun openSettings()
}

/**
 * @param unrestricted 本应用现在是不是不受省电限制。
 * @param open 打开系统的应用信息页。
 */
class SettingsRecordingPower(
    private val settings: AppSettings,
    private val unrestricted: () -> Boolean,
    private val open: () -> Unit,
) : RecordingPower {
    override fun shouldAsk(): Boolean = settings.preferences.value.powerPrompt && !unrestricted()

    override fun stopAsking() = settings.update { it.copy(powerPrompt = false) }

    override fun openSettings() = open()

    companion object {
        fun forApp(context: Context, settings: AppSettings): RecordingPower {
            val app = context.applicationContext
            return SettingsRecordingPower(
                settings,
                // 各家的「无限制」「不受限制」都会把应用加进系统的省电白名单
                unrestricted = { app.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(app.packageName) },
                open = {
                    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
                    try {
                        app.startActivity(details.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: ActivityNotFoundException) {
                        app.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
            )
        }
    }
}
