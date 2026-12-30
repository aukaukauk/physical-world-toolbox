package dev.toolbox.core.permission

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 做「申请定位权限 / 去设置 / 去打开定位」这一步并等结果：返回最终是否可以用定位。指南针、海拔、电波钟用它。
 *
 * - 申请：等权限闸门发出「本次申请结束」（系统返回申请结果），不按计时猜，系统对话框出来得多慢都行。
 * - 去设置 / 去打开定位：没有申请结果可等，按页面离开再回到前台算；回来时闸门已重新检查过状态。
 */
internal suspend fun awaitPermissionOutcome(gate: PermissionGate, lifecycle: Lifecycle): Boolean =
    when (gate.state.nextAction) {
        PermissionAction.NONE -> gate.state.isReady
        PermissionAction.REQUEST -> gate.requestAndAwait().isReady
        PermissionAction.OPEN_APP_SETTINGS, PermissionAction.OPEN_LOCATION_SETTINGS -> {
            gate.performNextAction()
            awaitReturnFromSettings(gate, lifecycle)
        }
    }

/**
 * 打开系统设置页后，等用户回来再看能不能用定位。
 * 打开设置页会让页面立刻离开前台；万一没离开（设置页没打开），等一会儿后按当时的状态算，免得按钮一直没反应。
 */
private suspend fun awaitReturnFromSettings(gate: PermissionGate, lifecycle: Lifecycle): Boolean {
    val ready = snapshotFlow { gate.state.isReady }
    val firstEvent = withTimeoutOrNull(SETTINGS_LEAVE_TIMEOUT_MILLIS) {
        merge(
            ready.filter { it }.map { Outcome.READY },
            lifecycle.currentStateFlow.filter { !it.isAtLeast(Lifecycle.State.RESUMED) }.map { Outcome.LEFT },
        ).first()
    }
    return when (firstEvent) {
        Outcome.READY -> true
        null -> gate.state.isReady
        Outcome.LEFT -> {
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            withTimeoutOrNull(500) { ready.first { it } } ?: false
        }
    }
}

private enum class Outcome { READY, LEFT }

private const val SETTINGS_LEAVE_TIMEOUT_MILLIS = 3_000L
