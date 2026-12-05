package dev.toolbox.core.permission

import android.Manifest
import android.annotation.SuppressLint
import android.os.Build
import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.gatt.gattPermissions

/**
 * 工具可以声明的权限。工具目录用它显示「所需权限」；[rememberPermissionGate] 负责申请。
 *
 * 清单里声明了麦克风、定位、相机、附近设备（蓝牙扫描、UWB 测距、发蓝牙广播、蓝牙测距）、身体活动
 * （[supportedInThisVersion]）。其余几项只用于目录展示，做到对应工具时再进清单、再接入申请流程。
 *
 * @property manifestPermissions 申请时一起提交给系统的权限。空表示不是运行时权限（例如 USB 按设备授权）。
 */
enum class AppPermission(
    @StringRes val label: Int,
    val manifestPermissions: List<String>,
    val supportedInThisVersion: Boolean,
    /** 通用的用途说明，工具没有更具体的说法时传给 `PermissionPrompt(rationale = …)`；没有为 null。 */
    @StringRes val defaultRationale: Int? = null,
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

    /**
     * 相机。和麦克风一样走 [rememberPermissionGate]：「仅本次允许」被系统收回后（系统收回权限时会结束进程），
     * 回到页面时闸门按申请记录重查，状态是 [PermissionStatus.Denied]（还能再弹对话框），不会被误判为永久拒绝。
     * 手电筒模式（`CameraManager.setTorchMode`）不需要这个权限。
     */
    CAMERA(
        R.string.permission_camera,
        listOf(Manifest.permission.CAMERA),
        true,
        defaultRationale = R.string.permission_camera_rationale,
    ),

    /**
     * 附近设备。这一版用于蓝牙扫描（蓝牙数据源），随系统版本不同：
     * - Android 12 起：`BLUETOOTH_SCAN`，清单里声明了 `neverForLocation`（不用扫描结果定位），不需要定位权限和定位开关。
     *   设备名从广播包里读，不申请 `BLUETOOTH_CONNECT`。
     * - Android 10、11：系统规定扫描蓝牙要精确位置权限，而且系统定位开关要开着（[requiresLocationOn]）；
     *   `BLUETOOTH` / `BLUETOOTH_ADMIN` 是安装时就有的权限（清单里 `maxSdkVersion="30"`）。名称也随之写作「精确位置」，
     *   「去设置」时用户在系统设置里找得到。
     * UWB 测距单独一项（[UWB_RANGING]）；以后 Wi-Fi 附近设备用到时再按它要的权限拆分。
     */
    NEARBY_DEVICES(
        nearbyDevicesLabel(Build.VERSION.SDK_INT),
        nearbyDevicesPermissions(Build.VERSION.SDK_INT),
        true,
    ),

    /**
     * UWB 测距：Android 12 起的运行时权限 `UWB_RANGING`，系统设置里归在「附近设备」这一组，名称也写作「附近设备」。
     * 和蓝牙扫描是两个权限，各自申请、各自记录（拒绝了一个不影响另一个）。不需要定位权限和定位开关。
     * Android 11 及以下没有 UWB 接口，也没有这个权限（[uwbRangingPermissions] 返回空表，闸门不会弹对话框）；
     * UWB 页在这些系统上直接显示「系统版本太低」，不用闸门。
     */
    UWB_RANGING(
        R.string.permission_nearby_devices,
        uwbRangingPermissions(Build.VERSION.SDK_INT),
        true,
    ),

    /**
     * GATT 浏览器的「选设备」：先扫描、再连接。只有 GATT 浏览器用，[NEARBY_DEVICES] 不变。
     * - Android 12 起：`BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT`，两者同属「附近的设备」权限组，系统只弹一次。
     * - Android 10、11：连接不是运行时权限；扫描仍要精确位置和系统定位开关（同 [NEARBY_DEVICES]）。
     */
    NEARBY_DEVICES_CONNECT(
        nearbyDevicesLabel(Build.VERSION.SDK_INT),
        nearbyConnectPermissions(Build.VERSION.SDK_INT),
        true,
    ),

    /**
     * GATT 浏览器带地址直接连一台设备（不扫描）：Android 12 起只要 `BLUETOOTH_CONNECT`。
     * Android 10、11 不需要运行时权限（安装时的 `BLUETOOTH` 就够），[manifestPermissions] 为空，页面直接放行（见 [gattPermissions]）。
     */
    BLUETOOTH_CONNECT(
        R.string.permission_nearby_devices,
        gattPermissions(Build.VERSION.SDK_INT),
        true,
    ),

    PHONE_STATE(R.string.permission_phone_state, listOf(Manifest.permission.READ_PHONE_STATE), false),

    /** 身体活动：计步工具读计步器、步伐检测要它（Android 10 起是运行时权限）。 */
    ACTIVITY_RECOGNITION(
        R.string.permission_activity_recognition,
        listOf(Manifest.permission.ACTIVITY_RECOGNITION),
        true,
    ),

    /** USB 由系统按设备弹窗授权，不是运行时权限。 */
    USB_DEVICE(R.string.permission_usb_device, emptyList(), false),

    /**
     * Wi-Fi RTT 测距（`WifiRttManager.startRanging`）。SDK 的 `@RequiresPermission` 是精确位置加
     * `ACCESS_WIFI_STATE`、`CHANGE_WIFI_STATE`、`NEARBY_WIFI_DEVICES`（后两个普通权限安装时就有；
     * `NEARBY_WIFI_DEVICES` 是 Android 13 起的运行时权限）。测距本身就是在推断位置，清单里的
     * `NEARBY_WIFI_DEVICES` 没有写 `neverForLocation`，所以各版本都要精确位置，系统定位开关也要开着。
     * 发请求要的 `ScanResult` 来自 `getScanResults`，那也要精确位置。见 [wifiRangingPermissions]。
     */
    WIFI_RANGING(
        wifiRangingLabel(Build.VERSION.SDK_INT),
        wifiRangingPermissions(Build.VERSION.SDK_INT),
        true,
    ),

    /**
     * 发 BLE 广播（信标发射）：Android 12 起的运行时权限 `BLUETOOTH_ADVERTISE`（「附近设备」一组）。
     * Android 10、11 靠安装时的 `BLUETOOTH_ADMIN`，[manifestPermissions] 为空，页面直接放行（做法同 [BLUETOOTH_CONNECT]）。
     */
    BLUETOOTH_ADVERTISE(
        R.string.permission_nearby_devices,
        bluetoothAdvertisePermissions(Build.VERSION.SDK_INT),
        true,
    ),

    /**
     * 手机当蓝牙外设（BLE 传感器、蓝牙键鼠）：发广播或请求「可被发现」，再加上被对方连接。
     * Android 12 起 `BLUETOOTH_ADVERTISE` + `BLUETOOTH_CONNECT`，同属「附近设备」一组，系统只弹一次；更低的系统为空。
     */
    BLUETOOTH_PERIPHERAL(
        R.string.permission_nearby_devices,
        bluetoothPeripheralPermissions(Build.VERSION.SDK_INT),
        true,
    ),

    /**
     * 蓝牙信道探测测距：Android 16 起 `BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT` + `BLUETOOTH_ADVERTISE` + `RANGING`（都在「附近设备」一组）。
     * 更低的系统没有这个接口，[manifestPermissions] 为空，页面显示「系统版本太低」，不用闸门。
     */
    BLE_CS_RANGING(
        R.string.permission_nearby_devices,
        bleCsRangingPermissions(Build.VERSION.SDK_INT),
        true,
    ),
    ;

    val isLocation: Boolean get() = this == LOCATION_APPROXIMATE || this == LOCATION_PRECISE

    /**
     * 要系统定位开关开着才能用：两种定位权限，Android 11 及以下的蓝牙扫描，以及 Wi-Fi RTT 测距。
     * 闸门据此检查定位开关（[PermissionUiState.locationEnabled]）、监听开关变化，提示里给「打开定位」。
     */
    val requiresLocationOn: Boolean
        get() = isLocation ||
            ((this == NEARBY_DEVICES || this == NEARBY_DEVICES_CONNECT) && nearbyDevicesNeedLocation(Build.VERSION.SDK_INT)) ||
            this == WIFI_RANGING
}

/** GATT 浏览器「扫描并连接」在这个系统版本上申请的权限（见 [AppPermission.NEARBY_DEVICES_CONNECT]）。纯函数。 */
@SuppressLint("InlinedApi")
fun nearbyConnectPermissions(sdkInt: Int): List<String> =
    if (sdkInt >= Build.VERSION_CODES.S) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        nearbyDevicesPermissions(sdkInt)
    }

/**
 * Wi-Fi RTT 测距在这个系统版本上申请哪些权限（见 [AppPermission.WIFI_RANGING]）。纯函数，单元测试覆盖。
 * 精确位置照 Android 12 起的规定和大致位置一起申请；Android 13 起再加 `NEARBY_WIFI_DEVICES`
 * （和蓝牙扫描同属「附近设备」一组，系统只弹一个对话框问这一组）。
 */
@SuppressLint("InlinedApi")
fun wifiRangingPermissions(sdkInt: Int): List<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.NEARBY_WIFI_DEVICES)
}

/** Wi-Fi RTT 测距权限的名称：Android 12L 及以下只有精确位置；13 起是「精确位置和附近设备」。 */
@StringRes
fun wifiRangingLabel(sdkInt: Int): Int =
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) R.string.permission_wifi_ranging else R.string.permission_location_precise

/**
 * 「附近设备」在这个系统版本上实际申请哪些权限（见 [AppPermission.NEARBY_DEVICES]）。纯函数，单元测试覆盖。
 * `BLUETOOTH_SCAN` 只在 [sdkInt] ≥ 31 时返回，lint 看不出这一层判断，所以压掉 InlinedApi。
 */
@SuppressLint("InlinedApi")
fun nearbyDevicesPermissions(sdkInt: Int): List<String> =
    if (sdkInt >= Build.VERSION_CODES.S) {
        listOf(Manifest.permission.BLUETOOTH_SCAN)
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

/**
 * UWB 测距在这个系统版本上申请哪些权限（见 [AppPermission.UWB_RANGING]）。纯函数，单元测试覆盖。
 * `UWB_RANGING` 只在 [sdkInt] ≥ 31 时返回，lint 看不出这一层判断，所以压掉 InlinedApi。
 */
@SuppressLint("InlinedApi")
fun uwbRangingPermissions(sdkInt: Int): List<String> =
    if (sdkInt >= Build.VERSION_CODES.S) listOf(Manifest.permission.UWB_RANGING) else emptyList()

/** Android 11 及以下扫描蓝牙要定位权限和定位开关；12 起声明了 neverForLocation 就不用。 */
fun nearbyDevicesNeedLocation(sdkInt: Int): Boolean = sdkInt < Build.VERSION_CODES.S

/** 「附近设备」在这个系统版本上的名称：11 及以下系统设置里没有「附近设备」，写作「精确位置」。 */
@StringRes
fun nearbyDevicesLabel(sdkInt: Int): Int =
    if (nearbyDevicesNeedLocation(sdkInt)) R.string.permission_location_precise else R.string.permission_nearby_devices

/** 发 BLE 广播在这个系统版本上申请哪些权限（见 [AppPermission.BLUETOOTH_ADVERTISE]）。纯函数，单元测试覆盖。 */
@SuppressLint("InlinedApi")
fun bluetoothAdvertisePermissions(sdkInt: Int): List<String> =
    if (sdkInt >= Build.VERSION_CODES.S) listOf(Manifest.permission.BLUETOOTH_ADVERTISE) else emptyList()

/** 手机当蓝牙外设在这个系统版本上申请哪些权限（见 [AppPermission.BLUETOOTH_PERIPHERAL]）。 */
@SuppressLint("InlinedApi")
fun bluetoothPeripheralPermissions(sdkInt: Int): List<String> =
    if (sdkInt >= Build.VERSION_CODES.S) {
        listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        emptyList()
    }

/** 蓝牙信道探测测距在这个系统版本上申请哪些权限（见 [AppPermission.BLE_CS_RANGING]）。 */
@SuppressLint("InlinedApi")
fun bleCsRangingPermissions(sdkInt: Int): List<String> =
    if (sdkInt >= Build.VERSION_CODES.BAKLAVA) {
        listOf(
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.RANGING,
        )
    } else {
        emptyList()
    }
