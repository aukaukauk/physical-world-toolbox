package dev.toolbox.core.permission

import android.Manifest
import androidx.annotation.StringRes
import dev.toolbox.R

/**
 * 工具可以声明的权限。工具目录用它显示「所需权限」；[rememberPermissionGate] 负责申请。
 *
 * v0.0.1 只在清单里声明了麦克风和定位（[supportedInThisVersion]）。其余几项只用于目录展示，
 * 做到对应工具时再进清单、再接入申请流程。
 *
 * @property manifestPermissions 申请时一起提交给系统的权限。空表示不是运行时权限（例如 USB 按设备授权）。
 */
enum class AppPermission(
    @StringRes val label: Int,
    val manifestPermissions: List<String>,
    val supportedInThisVersion: Boolean,
) {
    MICROPHONE(R.string.permission_microphone, listOf(Manifest.permission.RECORD_AUDIO), true),

    /** 大致位置。只申请 COARSE，系统对话框里只出现「大致位置」。 */
    LOCATION_APPROXIMATE(
        R.string.permission_location_approximate,
        listOf(Manifest.permission.ACCESS_COARSE_LOCATION),
        true,
    ),

    /** 精确位置。Android 12 起必须和 COARSE 一起申请；用户可能只给大致位置，见 [PermissionStatus.ApproximateOnly]。 */
    LOCATION_PRECISE(
        R.string.permission_location_precise,
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        true,
    ),

    CAMERA(R.string.permission_camera, listOf(Manifest.permission.CAMERA), false),

    /** 附近设备：蓝牙扫描 / 连接、Wi-Fi 附近设备、UWB。具体权限随系统版本不同，做到时再定。 */
    NEARBY_DEVICES(R.string.permission_nearby_devices, emptyList(), false),

    PHONE_STATE(R.string.permission_phone_state, listOf(Manifest.permission.READ_PHONE_STATE), false),

    ACTIVITY_RECOGNITION(
        R.string.permission_activity_recognition,
        listOf(Manifest.permission.ACTIVITY_RECOGNITION),
        false,
    ),

    /** USB 由系统按设备弹窗授权，不是运行时权限。 */
    USB_DEVICE(R.string.permission_usb_device, emptyList(), false),
    ;

    val isLocation: Boolean get() = this == LOCATION_APPROXIMATE || this == LOCATION_PRECISE
}
