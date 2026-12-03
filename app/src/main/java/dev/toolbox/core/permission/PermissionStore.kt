package dev.toolbox.core.permission

import android.content.Context
import androidx.core.content.edit

/** 申请记录的持久化。清除 app 数据时一起清掉，和系统重置权限的时机一致。 */
class PermissionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("permission_requests", Context.MODE_PRIVATE)

    fun read(permission: AppPermission) = RequestRecord(
        requestCount = prefs.getInt("${permission.name}.count", 0),
        permanentlyDenied = prefs.getBoolean("${permission.name}.permanent", false),
    )

    fun write(permission: AppPermission, record: RequestRecord) = prefs.edit {
        putInt("${permission.name}.count", record.requestCount)
        putBoolean("${permission.name}.permanent", record.permanentlyDenied)
    }
}
