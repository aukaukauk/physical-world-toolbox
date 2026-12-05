package dev.toolbox.feature.hid

import dev.toolbox.ui.haptics.HapticKind

/*
 * 蓝牙键鼠的链路状态机：系统的回调、用户的操作、超时都变成 [HidEvent]，[HidSession.reduce] 算出下一个状态。
 * 纯函数，单元测试覆盖；系统调用在 HidLink 里，这里只管状态。
 */

/** 链路走到哪一步。 */
enum class HidPhase {
    /** 系统没有开放 HID 设备服务（取不到代理或一直没回应）。终态。 */
    UNSUPPORTED,
    BLUETOOTH_OFF,

    /** 没开始（可能还在等代理）。 */
    IDLE,

    /** 已向系统注册，等它回话。 */
    REGISTERING,

    /** 已注册，等主机连上来或用户点一台设备。 */
    WAITING_HOST,
    CONNECTING,
    CONNECTED,

    /** 没能开始，或注册被系统收回了。 */
    FAILED,
}

/** 没能开始的原因。 */
enum class HidFailure {
    /** 系统拒绝注册：多半是别的应用正占着。 */
    REFUSED,

    /** 注册以后被系统收回了。 */
    REVOKED,

    /** 系统在限定时间内没有回应注册。 */
    TIMEOUT,
}

/**
 * 链路的状态。
 *
 * @property proxyReady 拿到了系统的 HID 设备代理，可以注册。
 * @property hostName 正在连或已连上的主机名；系统没给名字时为 null。
 * @property hostAddress 正在连或已连上的主机地址（只用来对得上回调，界面上只显示末两段）。
 */
data class HidLinkState(
    val phase: HidPhase = HidPhase.IDLE,
    val proxyReady: Boolean = false,
    val failure: HidFailure? = null,
    val hostName: String? = null,
    val hostAddress: String? = null,
) {
    /** 已向系统注册（或正在注册）：这时本机扮着键鼠，离开要注销。 */
    val registered: Boolean
        get() = phase == HidPhase.REGISTERING || phase == HidPhase.WAITING_HOST ||
            phase == HidPhase.CONNECTING || phase == HidPhase.CONNECTED

    val connected: Boolean get() = phase == HidPhase.CONNECTED

    /** 可以点「开始」。 */
    val canStart: Boolean get() = proxyReady && (phase == HidPhase.IDLE || phase == HidPhase.FAILED)
}

/** 驱动状态机的事件。 */
sealed interface HidEvent {
    /** 拿到了系统的 HID 设备代理。 */
    data object ProxyReady : HidEvent

    /** 代理断了（蓝牙被关时系统会断开它）；蓝牙再开时重新取。 */
    data object ProxyLost : HidEvent

    /** 取不到代理，或在限定时间内没回应：系统不给这项服务。 */
    data object ProxyUnavailable : HidEvent

    data class Bluetooth(val on: Boolean) : HidEvent

    /** 调了注册，[accepted] 是系统当场的答复（false 是当场拒绝）。 */
    data class RegisterSent(val accepted: Boolean) : HidEvent

    /** 系统回调：注册状态变了。 */
    data class AppStatus(val registered: Boolean) : HidEvent

    /** 系统回调：某台主机的连接状态变了，[state] 同 `BluetoothProfile.STATE_*`（0 断开、1 正在连、2 已连、3 正在断）。 */
    data class Host(val name: String?, val address: String, val state: Int) : HidEvent

    /** 用户点了一台已配对的设备，正在发起连接。 */
    data class Connect(val name: String?, val address: String) : HidEvent

    /** 注册等太久了。 */
    data object Timeout : HidEvent

    /** 用户停止，或页面离开。 */
    data object Stop : HidEvent
}

/** `BluetoothProfile.STATE_*` 的值（android.bluetooth.BluetoothProfile），纯文件里不引用安卓。 */
object HostState {
    const val DISCONNECTED = 0
    const val CONNECTING = 1
    const val CONNECTED = 2
    const val DISCONNECTING = 3
}

object HidSession {

    fun reduce(state: HidLinkState, event: HidEvent): HidLinkState {
        if (state.phase == HidPhase.UNSUPPORTED) return state
        return when (event) {
            HidEvent.ProxyReady -> state.copy(proxyReady = true)
            HidEvent.ProxyLost -> if (state.registered) {
                idle(state, HidPhase.FAILED).copy(proxyReady = false, failure = HidFailure.REVOKED)
            } else {
                state.copy(proxyReady = false)
            }
            HidEvent.ProxyUnavailable -> HidLinkState(phase = HidPhase.UNSUPPORTED)
            is HidEvent.Bluetooth -> when {
                !event.on -> idle(state, HidPhase.BLUETOOTH_OFF).copy(failure = null)
                state.phase == HidPhase.BLUETOOTH_OFF -> state.copy(phase = HidPhase.IDLE)
                else -> state
            }
            is HidEvent.RegisterSent -> when {
                !state.canStart -> state
                event.accepted -> state.copy(phase = HidPhase.REGISTERING, failure = null)
                else -> idle(state, HidPhase.FAILED).copy(failure = HidFailure.REFUSED)
            }
            is HidEvent.AppStatus -> when {
                event.registered && state.phase == HidPhase.REGISTERING -> state.copy(phase = HidPhase.WAITING_HOST)
                // 不是自己停的（自己停时已先回到 IDLE）：没注册成，或者注册被收回
                !event.registered && state.phase == HidPhase.REGISTERING ->
                    idle(state, HidPhase.FAILED).copy(failure = HidFailure.REFUSED)
                !event.registered && state.registered -> idle(state, HidPhase.FAILED).copy(failure = HidFailure.REVOKED)
                else -> state
            }
            is HidEvent.Host -> host(state, event)
            is HidEvent.Connect -> if (state.phase == HidPhase.WAITING_HOST) {
                state.copy(phase = HidPhase.CONNECTING, hostName = event.name, hostAddress = event.address)
            } else {
                state
            }
            HidEvent.Timeout -> if (state.phase == HidPhase.REGISTERING) {
                idle(state, HidPhase.FAILED).copy(failure = HidFailure.TIMEOUT)
            } else {
                state
            }
            HidEvent.Stop -> when (state.phase) {
                HidPhase.BLUETOOTH_OFF -> state
                else -> idle(state, HidPhase.IDLE).copy(failure = null)
            }
        }
    }

    private fun host(state: HidLinkState, event: HidEvent.Host): HidLinkState {
        // 注册之前或刚注册时的回调不算数
        if (state.phase != HidPhase.WAITING_HOST && state.phase != HidPhase.CONNECTING && state.phase != HidPhase.CONNECTED) {
            return state
        }
        val sameHost = state.hostAddress == null || state.hostAddress == event.address
        return when (event.state) {
            HostState.CONNECTED -> state.copy(
                phase = HidPhase.CONNECTED,
                hostName = event.name ?: state.hostName.takeIf { sameHost },
                hostAddress = event.address,
            )
            HostState.CONNECTING -> if (state.phase == HidPhase.CONNECTED && !sameHost) {
                state
            } else {
                state.copy(phase = HidPhase.CONNECTING, hostName = event.name ?: state.hostName.takeIf { sameHost }, hostAddress = event.address)
            }
            // 别的主机断开不影响当前这台
            HostState.DISCONNECTED -> if (sameHost) {
                state.copy(phase = HidPhase.WAITING_HOST, hostName = null, hostAddress = null)
            } else {
                state
            }
            else -> state
        }
    }

    /** 回到没注册的某个阶段，主机信息清掉。 */
    private fun idle(state: HidLinkState, phase: HidPhase) =
        state.copy(phase = phase, hostName = null, hostAddress = null)

    /** 状态变化时的触感：连上了 [HapticKind.CONFIRM]，没能开始 [HapticKind.REJECT]，其余不振。 */
    fun outcomeHaptic(from: HidPhase, to: HidPhase): HapticKind? = when {
        from == to -> null
        to == HidPhase.CONNECTED -> HapticKind.CONFIRM
        to == HidPhase.FAILED -> HapticKind.REJECT
        else -> null
    }
}
