package dev.toolbox.feature.gatt

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled

/**
 * BLE GATT 浏览器的入口（导航图直接调用，签名固定）。
 *
 * [address] 为 null（从目录进来）时先在本页选设备：要「附近设备」的扫描 + 连接（[AppPermission.NEARBY_DEVICES_CONNECT]）；
 * 带地址（从蓝牙扫描页的设备详情进来）时直接连，只要连接权限（[AppPermission.BLUETOOTH_CONNECT]，Android 11 及以下不需要）。
 *
 * 返回：在本页选的设备，返回键先断开回到列表；带地址进来的，返回键回上一页。不会叠两层 GATT 页。
 * 退到后台（Activity ON_STOP）断开；页面开始离开时立即断开；连接只在页面展开完以后开始。
 */
@Composable
fun GattRoute(nav: AppNavigator, address: String?) {
    val context = LocalContext.current
    val vm = appViewModel(key = "gatt-${address ?: "pick"}") {
        GattViewModel(context.applicationContext, it.sources.bluetooth, address, it.hardware.has(Hardware.BLUETOOTH_LE))
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(if (address == null) AppPermission.NEARBY_DEVICES_CONNECT else AppPermission.BLUETOOTH_CONNECT)
    val permissionReady = permissionReady(gate.state)
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()

    LaunchedEffect(permissionReady) { vm.setPermission(permissionReady) }
    LaunchedEffect(settled) { vm.setSettled(settled) }
    LaunchedEffect(leaving) { if (leaving) vm.onLeaving() }

    // 前后台跟 Activity：退后台断开并释放连接；回来不自动重连
    val host = (LocalActivity.current as? LifecycleOwner) ?: LocalLifecycleOwner.current
    DisposableEffect(host, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> vm.onBackground()
                Lifecycle.Event.ON_START -> vm.onForeground()
                else -> Unit
            }
        }
        host.lifecycle.addObserver(observer)
        onDispose { host.lifecycle.removeObserver(observer) }
    }

    val inDevice = state.stage == GattStage.DEVICE && state.fromPicker
    BackHandler(enabled = inDevice) { vm.backToPick() }

    GattScreen(
        state = state,
        permission = gate.state,
        permissionReady = permissionReady,
        actions = GattActions(
            onBack = { if (inDevice) vm.backToPick() else nav.back() },
            onPermissionAction = gate::performNextAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onToggleScan = vm::toggleScan,
            onPick = vm::pick,
            onReconnect = vm::reconnect,
            onDisconnect = vm::disconnect,
            onOtherDevice = vm::backToPick,
            onToggleService = vm::toggleService,
            onExpandAll = vm::setAllExpanded,
            onSelect = vm::select,
            onRead = vm::read,
            onWrite = vm::write,
            onToggleSubscribe = vm::toggleSubscribe,
            onClearLog = vm::clearLog,
            onReadDescriptor = vm::readDescriptor,
        ),
    )
}

/**
 * 权限到位没有。只连接时 Android 11 及以下没有运行时权限（[AppPermission.BLUETOOTH_CONNECT] 的列表为空），直接放行；
 * 其余看闸门（含 Android 11 及以下扫描要的定位开关）。
 */
internal fun permissionReady(state: PermissionUiState): Boolean =
    state.permission.manifestPermissions.isEmpty() || state.isReady

/**
 * 打开系统的蓝牙设置页，让用户自己打开蓝牙。不调用已经过时的「请求打开蓝牙」接口。
 */
private fun openBluetoothSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}
