package dev.toolbox.core.permission

/** 一个权限当前的状态。纯数据，预览里可以直接构造。 */
sealed interface PermissionStatus {
    /** 还没申请过：显示用途说明和「允许」按钮。 */
    data object NotRequested : PermissionStatus

    /** 已授权。 */
    data object Granted : PermissionStatus

    /** 被拒绝过，但还能再弹系统对话框：按钮仍是「允许」。 */
    data object Denied : PermissionStatus

    /** 被永久拒绝，系统不会再弹对话框：按钮改为跳到系统设置。 */
    data object PermanentlyDenied : PermissionStatus

    /**
     * 申请精确位置，用户只给了大致位置。
     * @property canUpgrade 还能弹对话框请求升级为精确位置；false 时只能去系统设置改。
     */
    data class ApproximateOnly(val canUpgrade: Boolean) : PermissionStatus
}

/**
 * 权限闸门交给界面的完整状态。
 *
 * @property locationEnabled 系统定位开关；不需要定位开关的权限（见 [AppPermission.requiresLocationOn]）恒为 true。
 */
data class PermissionUiState(
    val permission: AppPermission,
    val status: PermissionStatus,
    val locationEnabled: Boolean = true,
) {
    /** 权限到位且（定位类）系统定位开关打开，可以订阅数据源了。 */
    val isReady: Boolean get() = status == PermissionStatus.Granted && locationEnabled

    /** 下一步该做什么。界面按它决定显示哪个按钮。 */
    val nextAction: PermissionAction
        get() = when (val s = status) {
            PermissionStatus.Granted ->
                if (locationEnabled) PermissionAction.NONE else PermissionAction.OPEN_LOCATION_SETTINGS
            PermissionStatus.NotRequested, PermissionStatus.Denied -> PermissionAction.REQUEST
            PermissionStatus.PermanentlyDenied -> PermissionAction.OPEN_APP_SETTINGS
            is PermissionStatus.ApproximateOnly ->
                if (s.canUpgrade) PermissionAction.REQUEST else PermissionAction.OPEN_APP_SETTINGS
        }
}

enum class PermissionAction { NONE, REQUEST, OPEN_APP_SETTINGS, OPEN_LOCATION_SETTINGS }
