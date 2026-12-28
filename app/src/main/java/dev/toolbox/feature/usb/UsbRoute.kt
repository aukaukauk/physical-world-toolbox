package dev.toolbox.feature.usb

import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlinx.coroutines.launch

/**
 * USB 的入口。签名固定，导航图直接调用。
 *
 * 这里接上要 Context 的部分：插拔和授权广播、相机增减回调、授权用的 PendingIntent、相机权限、外接相机预览会话；
 * 以及前后台：退后台时让 ViewModel 关串口，回前台时重新列设备。
 */
@Composable
fun UsbRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel {
        UsbViewModel(
            usb = appContext.getSystemService(UsbManager::class.java),
            cameraManager = appContext.getSystemService(CameraManager::class.java),
            hostSupported = it.hardware.has(Hardware.USB_HOST),
            options = it.options.of(ToolId.USB),
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val terminal by vm.terminal.collectAsStateWhenSettled()
    val cameraGate = rememberPermissionGate(AppPermission.CAMERA)
    val session = rememberExternalCameraSession()
    val previewStatus by session.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    UsbBroadcasts(
        onDevicesChanged = {
            vm.refresh()
            vm.refreshCameras()
        },
        onPermission = vm::onPermissionResult,
    )
    CameraAvailability(onChanged = vm::refreshCameras)

    // 前后台跟 Activity：退后台关串口；回来重新列设备（不在的时候可能插拔过）
    val host = (LocalActivity.current as? LifecycleOwner) ?: LocalLifecycleOwner.current
    DisposableEffect(host, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.refresh()
                Lifecycle.Event.ON_STOP -> vm.onBackground()
                else -> Unit
            }
        }
        host.lifecycle.addObserver(observer)
        onDispose { host.lifecycle.removeObserver(observer) }
    }

    UsbScreen(
        state = state,
        terminal = terminal,
        previewStatus = previewStatus,
        cameraPermission = cameraGate.state,
        onBack = nav::back,
        onSelectDevice = vm::select,
        onTab = vm::setTab,
        onPrimary = {
            when (state.primary) {
                UsbPrimary.RESCAN -> {
                    vm.refresh()
                    vm.refreshCameras()
                }
                UsbPrimary.AUTHORIZE -> vm.requestPermission(UsbHost.permissionIntent(appContext))
                UsbPrimary.OPEN_SERIAL -> vm.openSerial()
                UsbPrimary.CLOSE_SERIAL -> vm.closeSerial()
                UsbPrimary.OPEN_PREVIEW -> scope.launch {
                    // 相机权限只在用户点「打开预览」时申请
                    if (cameraGate.state.isReady || cameraGate.requestAndAwait().isReady) vm.setPreview(true)
                }
                UsbPrimary.CLOSE_PREVIEW -> vm.setPreview(false)
                UsbPrimary.UNSUPPORTED, UsbPrimary.OPENING_SERIAL, UsbPrimary.CDC_ONLY, UsbPrimary.NOT_SERIAL, UsbPrimary.NO_CAMERA -> Unit
            }
        },
        onDisconnect = vm::disconnect,
        onSend = vm::send,
        onCoding = vm::setCoding,
        onMode = vm::setMode,
        onEnding = vm::setEnding,
        onClear = vm::clearTerminal,
        onSelectCamera = vm::selectCamera,
        onCameraPermission = cameraGate::performNextAction,
        onRetryPreview = session::retry,
        cameraPreview = { camera, modifier ->
            ExternalCameraPreview(session, camera, active = state.previewOn && cameraGate.state.isReady, modifier = modifier)
        },
    )
}
