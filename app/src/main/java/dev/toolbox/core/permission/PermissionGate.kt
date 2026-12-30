package dev.toolbox.core.permission

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first

/**
 * 一个权限的闸门：持有当前状态，提供申请、去设置、去打开定位三个动作。
 * 用 [rememberPermissionGate] 在页面里拿到它；状态变化会触发重组。
 *
 * 状态在这些时候重新检查：进入页面、申请返回、页面回到前台（用户可能在系统设置里改过）、
 * 系统定位开关变化（下拉快捷开关不会让页面 pause，所以单独监听广播）。
 */
@Stable
class PermissionGate internal constructor(
    val permission: AppPermission,
    private val context: Context,
    private val store: PermissionStore,
) {
    // 创建时同步算出真实状态：已授权时进入页面，第一帧就不会画出权限提示
    var state: PermissionUiState by mutableStateOf(currentState())
        private set

    internal lateinit var launcher: ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>>

    private var requestStartedAt = 0L
    private var rationaleBeforeRequest = false
    internal var pausedDuringRequest = false
    internal var requesting = false
    internal var wasAttached = false

    private val _requestResults = MutableSharedFlow<PermissionUiState>(extraBufferCapacity = 1)

    /**
     * 「本次申请结束」的信号：系统每返回一次申请结果（状态已按结果更新）发出一次，值是更新后的状态。
     * 只在 [request] 弹出的系统对话框有结果时发出；去设置页、去打开定位不经过这里。
     * 需要按申请结果决定下一步的页面（指南针的真北）等它，不要按生命周期或计时去猜。
     * 没有订阅者时不缓存；要先订阅再申请，可以直接用 [requestAndAwait]。
     */
    val requestResults: SharedFlow<PermissionUiState> = _requestResults.asSharedFlow()

    /** 弹系统对话框。状态为 [PermissionAction.REQUEST] 时调用。 */
    fun request() {
        if (permission.manifestPermissions.isEmpty() || requesting) return
        requesting = true
        pausedDuringRequest = false
        rationaleBeforeRequest = rationale()
        requestStartedAt = SystemClock.elapsedRealtime()
        launcher.launch(permission.manifestPermissions.toTypedArray())
    }

    /**
     * 弹系统对话框，挂起到系统返回申请结果，返回更新后的状态。对话框出来得多慢都不会误判。
     * 已有一次申请在进行时，等那一次的结果；这个权限不能申请（没在清单里声明）时直接返回当前状态。
     */
    suspend fun requestAndAwait(): PermissionUiState {
        if (permission.manifestPermissions.isEmpty()) return state
        return coroutineScope {
            // 先订阅再申请：结果不会在订阅之前到达而丢掉
            val result = async(start = CoroutineStart.UNDISPATCHED) { requestResults.first() }
            request()
            result.await()
        }
    }

    /** 打开本 app 的系统设置页（应用信息）。永久拒绝后用。 */
    fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        startSafely(intent, fallback = Intent(Settings.ACTION_SETTINGS))
    }

    /** 打开系统定位设置。定位开关关着时用。 */
    fun openLocationSettings() {
        startSafely(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), fallback = Intent(Settings.ACTION_SETTINGS))
    }

    /** 按 [PermissionUiState.nextAction] 做对应的事，给只有一个按钮的界面用。 */
    fun performNextAction() = when (state.nextAction) {
        PermissionAction.REQUEST -> request()
        PermissionAction.OPEN_APP_SETTINGS -> openAppSettings()
        PermissionAction.OPEN_LOCATION_SETTINGS -> openLocationSettings()
        PermissionAction.NONE -> Unit
    }

    internal fun onResult() {
        requesting = false
        val elapsed = SystemClock.elapsedRealtime() - requestStartedAt
        val rationaleAfter = rationale()
        val dialogShown = PermissionLogic.looksLikeDialogShown(
            elapsedMillis = elapsed,
            activityPaused = pausedDuringRequest,
            rationaleBefore = rationaleBeforeRequest,
            rationaleAfter = rationaleAfter,
        )
        val granted = grants()
        val satisfied = PermissionLogic.resolve(permission, granted, false, RequestRecord(1)) == PermissionStatus.Granted
        val record = PermissionLogic.afterRequest(store.read(permission), satisfied, rationaleAfter, dialogShown)
        Log.i(
            TAG,
            "$permission result satisfied=$satisfied elapsed=${elapsed}ms paused=$pausedDuringRequest " +
                "rationale=$rationaleBeforeRequest->$rationaleAfter dialogShown=$dialogShown -> $record",
        )
        store.write(permission, record)
        refresh()
        _requestResults.tryEmit(state)
    }

    internal fun refresh() {
        state = currentState()
    }

    private fun currentState(): PermissionUiState {
        var record = store.read(permission)
        val status = PermissionLogic.snapshot(permission, grants(), record, ::rationale)
        // 用户在系统设置里授权过：旧的「永久拒绝」不再成立。以后再被收回时先试着弹对话框，
        // 系统不弹的话 onResult 会重新判定为永久拒绝。
        if (status == PermissionStatus.Granted && record.permanentlyDenied) {
            record = record.copy(permanentlyDenied = false)
            store.write(permission, record)
        }
        return PermissionUiState(
            permission,
            status,
            locationEnabled = if (permission.requiresLocationOn) locationEnabled() else true,
        )
    }

    private fun grants(): Map<String, Boolean> = permission.manifestPermissions.associateWith {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun rationale(): Boolean {
        val activity = context.findActivity() ?: return false
        return permission.manifestPermissions.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
    }

    private fun locationEnabled(): Boolean =
        context.getSystemService(LocationManager::class.java)?.let { LocationManagerCompat.isLocationEnabled(it) } == true

    private fun startSafely(intent: Intent, fallback: Intent) {
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            context.startActivity(fallback)
        }
    }

    private companion object {
        const val TAG = "PermissionGate"
    }
}

/**
 * 页面里拿到某个权限的闸门。只有 [AppPermission.supportedInThisVersion] 的权限能真正申请
 * （其余的没在清单里声明，系统会直接拒绝）。
 *
 * 用法：
 * ```
 * val gate = rememberPermissionGate(AppPermission.MICROPHONE)
 * LaunchedEffect(gate.state.isReady) { viewModel.setActive(gate.state.isReady) }
 * if (!gate.state.isReady) PermissionPrompt(gate, rationale = stringResource(R.string.xxx))
 * ```
 */
@Composable
fun rememberPermissionGate(permission: AppPermission): PermissionGate {
    val context = LocalContext.current
    val gate = remember(permission, context) { PermissionGate(permission, context, PermissionStore(context)) }
    gate.launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        gate.onResult()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(gate, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> gate.refresh()
                Lifecycle.Event.ON_PAUSE -> if (gate.requesting) gate.pausedDuringRequest = true
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // 已在前台时，注册就会收到 ON_RESUME。刚创建时也已同步查过，无需在同一帧连查两次。
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && gate.wasAttached) {
            gate.refresh()
        }
        gate.wasAttached = true
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (permission.requiresLocationOn) {
        DisposableEffect(gate) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) = gate.refresh()
            }
            val filter = IntentFilter(LocationManager.MODE_CHANGED_ACTION).apply {
                addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            onDispose { context.unregisterReceiver(receiver) }
        }
    }
    return gate
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
