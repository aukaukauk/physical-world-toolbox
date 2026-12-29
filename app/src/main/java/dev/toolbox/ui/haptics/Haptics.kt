package dev.toolbox.ui.haptics

import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import dev.toolbox.core.nav.Routes
import dev.toolbox.core.record.RecorderState

/** 调试日志的标签：`adb logcat -s ToolboxHaptics`。只有 debug 包打。 */
const val HAPTICS_LOG_TAG = "ToolboxHaptics"

/**
 * 当前的触感入口。由 [dev.toolbox.ui.theme.ToolboxTheme] 提供；主题外面（以及预览里）是什么都不做的实现。
 */
val LocalToolboxHaptics = staticCompositionLocalOf { ToolboxHaptics.silent() }

/**
 * 每种触感对应的系统触感（Compose 1.13 的 [HapticFeedbackType]，内部经 `ViewCompat.performHapticFeedback`
 * 交给 `View.performHapticFeedback`，跟随系统的触感开关和强度，不需要 VIBRATE 权限）。
 *
 * 括号里是对应的 `HapticFeedbackConstants` 和最低系统版本；更低的系统由 AndroidX 换成老常量：
 * - [HapticKind.SELECTION] → SegmentTick（SEGMENT_TICK，API 34；更低是 CONTEXT_CLICK）
 * - [HapticKind.TOGGLE_ON] / [HapticKind.TOGGLE_OFF] → ToggleOn / ToggleOff（TOGGLE_ON / OFF，API 34；更低是 CONTEXT_CLICK / CLOCK_TICK）
 * - [HapticKind.CONFIRM] / [HapticKind.REJECT] → Confirm / Reject（CONFIRM / REJECT，API 30；Android 10 上是 VIRTUAL_KEY / LONG_PRESS）
 * - [HapticKind.ARRIVE] → GestureThresholdActivate（GESTURE_THRESHOLD_ACTIVATE，API 34；更低是 CONTEXT_CLICK）
 * - [HapticKind.STEP] → SegmentFrequentTick（SEGMENT_FREQUENT_TICK，API 34；更低是 CLOCK_TICK）
 * - [HapticKind.KNOCK] / [HapticKind.KNOCK_HARD] → VirtualKey / LongPress（VIRTUAL_KEY / LONG_PRESS，各版本都有）：手正晃着，再轻就感觉不到
 */
val HapticKind.platformType: HapticFeedbackType
    get() = when (this) {
        HapticKind.SELECTION -> HapticFeedbackType.SegmentTick
        HapticKind.TOGGLE_ON -> HapticFeedbackType.ToggleOn
        HapticKind.TOGGLE_OFF -> HapticFeedbackType.ToggleOff
        HapticKind.CONFIRM -> HapticFeedbackType.Confirm
        HapticKind.REJECT -> HapticFeedbackType.Reject
        HapticKind.ARRIVE -> HapticFeedbackType.GestureThresholdActivate
        HapticKind.STEP -> HapticFeedbackType.SegmentFrequentTick
        HapticKind.KNOCK -> HapticFeedbackType.VirtualKey
        HapticKind.KNOCK_HARD -> HapticFeedbackType.LongPress
    }

/**
 * 主题用的触感入口：真机上经 [LocalHapticFeedback] 发出；debug 包每次请求打一行 [HAPTICS_LOG_TAG] 日志；
 * 预览里什么都不做。
 */
@Composable
fun rememberToolboxHaptics(feedback: HapticFeedback = LocalHapticFeedback.current): ToolboxHaptics {
    if (LocalInspectionMode.current) return remember { ToolboxHaptics.silent() }
    val context = LocalContext.current
    val debug = remember(context) { context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 }
    return remember(feedback, debug) {
        ToolboxHaptics(
            sink = { feedback.performHapticFeedback(it.platformType) },
            log = if (debug) { line -> Log.d(HAPTICS_LOG_TAG, line) } else null,
        )
    }
}

/**
 * 声明「现在不要触感」：[active] 为 true 期间整个界面的触感都被压掉，离开组合时自动解除。
 * [reason] 写进日志（例如 `recording`）。
 */
@Composable
fun QuietHaptics(active: Boolean, reason: String) {
    val haptics = LocalToolboxHaptics.current
    DisposableEffect(haptics, active, reason) {
        val token = Any()
        if (active) haptics.quiet(token, reason)
        onDispose { haptics.release(token) }
    }
}

/**
 * 单选类控件的触感：点了一个**没选中**的项时记下（[noteTap]），等页面真的把选中项换成它（`selectedIndex` 变了）
 * 才出 [HapticKind.SELECTION]。页面拒绝了这次选择（录制中锁住、要先申请权限）就不出；点已选中的不出。
 */
@Stable
class SelectionHaptic internal constructor() {
    private var pending: Int? = null

    fun noteTap(index: Int, selectedIndex: Int) {
        if (index != selectedIndex) pending = index
    }

    /**
     * 忘掉记下的点击：选中项接下来的变化不是点出来的（拖动选中块松手落位，拖动途中已经振过），不再振。
     * 也清掉之前被页面拒绝、一直留着的那一次点击。
     */
    fun forget() {
        pending = null
    }

    internal fun consume(selectedIndex: Int): Boolean = (pending == selectedIndex).also { pending = null }
}

@Composable
fun rememberSelectionHaptic(selectedIndex: Int, origin: String): SelectionHaptic {
    val haptics = LocalToolboxHaptics.current
    val tracker = remember { SelectionHaptic() }
    LaunchedEffect(selectedIndex) {
        if (tracker.consume(selectedIndex)) haptics.perform(HapticKind.SELECTION, origin)
    }
    return tracker
}

/**
 * 「用户动了一下、值真的变了才出」的触感（步进器）：[noteAction] 记下用户的操作，[value] 变了以后出一次 [kind]。
 * 到头了（值没变）不出。
 */
@Stable
class ChangeHaptic internal constructor() {
    private var pending = false

    fun noteAction() {
        pending = true
    }

    internal fun consume(): Boolean = pending.also { pending = false }
}

@Composable
fun rememberChangeHaptic(value: Any?, kind: HapticKind, origin: String): ChangeHaptic {
    val haptics = LocalToolboxHaptics.current
    val tracker = remember { ChangeHaptic() }
    LaunchedEffect(value) {
        if (tracker.consume()) haptics.perform(kind, origin)
    }
    return tracker
}

/**
 * 开关类状态的触感：[on] 由 false 变 true 出 [HapticKind.TOGGLE_ON]，反过来出 [HapticKind.TOGGLE_OFF]。
 * 进入页面时的初始状态不出。按状态出，不按点击出：没开成（闪光灯被占用）就不振。
 */
@Composable
fun ToggleHaptic(on: Boolean, origin: String) {
    val haptics = LocalToolboxHaptics.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val last = remember { booleanArrayOf(on) }
    LaunchedEffect(on) {
        if (on != last[0]) {
            last[0] = on
            // 退到后台时页面自己关掉（闪光、发声）：用户不在看，不振
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                haptics.perform(if (on) HapticKind.TOGGLE_ON else HapticKind.TOGGLE_OFF, origin)
            }
        }
    }
}

/**
 * 「结果出来了」的触感：[value] 变了以后调 [kind]（旧值、新值），它返回哪一种就出哪一种，返回 null 不出。
 * 进入页面时已经有的状态不出。用在后台做完一件事才知道结果的地方（保存文件、写标签、连接设备）；
 * 规则写成页面模型里的纯函数，这里只负责在变化时调它。
 */
@Composable
fun <T> TransitionHaptic(value: T, origin: String, kind: (from: T, to: T) -> HapticKind?) {
    val haptics = LocalToolboxHaptics.current
    val currentKind by rememberUpdatedState(kind)
    val last = remember { LastValue(value) }
    LaunchedEffect(value) {
        val from = last.value
        if (from != value) {
            last.value = value
            currentKind(from, value)?.let { haptics.perform(it, origin) }
        }
    }
}

private class LastValue<T>(var value: T)

/**
 * 读数驱动的「到位」触感：每次参数变化喂给 [detector]（见 [ArrivalDetector] 的回差、间隔、屏蔽期），
 * 它说到位了就出 [HapticKind.ARRIVE]。单独一个可组合函数，参数没变时跳过，不随整页重组。
 *
 * @param inside 在目标上（和页面的视觉强调同一个判定）。
 * @param beyondExit 离开得够远，可以重新上膛。
 */
@Composable
fun ArrivalHaptic(detector: ArrivalDetector, inside: Boolean, beyondExit: Boolean, origin: String) {
    val haptics = LocalToolboxHaptics.current
    SideEffect {
        if (detector.update(inside, beyondExit, System.nanoTime())) haptics.perform(HapticKind.ARRIVE, origin)
    }
}

/** 按带符号偏差判定的「到位」触感（指南针），见 [ArrivalDetector.update]。 */
@Composable
fun ArrivalHaptic(detector: ArrivalDetector, offset: Float?, enter: Float, exit: Float, origin: String) {
    val haptics = LocalToolboxHaptics.current
    SideEffect {
        if (detector.update(offset, enter, exit, System.nanoTime())) haptics.perform(HapticKind.ARRIVE, origin)
    }
}

/**
 * 所在页面是不是「敏感页面」：工具页看目录里这个工具声明的数据源，数据源页看这个数据源（[HapticPages]）。
 * 从导航图给页面的 [NavBackStackEntry]（页面里的 [LocalLifecycleOwner]）读路由；导航图外面（预览）算敏感。
 */
@Composable
fun rememberPageVibrationSensitive(): Boolean {
    val owner = LocalLifecycleOwner.current
    return remember(owner) {
        val entry = owner as? NavBackStackEntry
        HapticPages.isSensitive(entry?.destination?.route, entry?.arguments?.getString(Routes.ARG_SOURCE))
    }
}

/**
 * 录制按钮的触感和安静（规则见 [RecordingHaptics]）：敏感页面录制期间登记安静，录制器状态变化时出确认 / 拒绝。
 * 进入页面时录制器已经处在的状态（例如从记录详情页回来时的「已保存」）不出。
 */
@Composable
fun RecordingHapticsEffect(state: RecorderState, origin: String = "RecordButton") {
    val sensitive = rememberPageVibrationSensitive()
    QuietHaptics(active = RecordingHaptics.quietWhile(state, sensitive), reason = "recording")
    val haptics = LocalToolboxHaptics.current
    val last = remember { arrayOf(state) }
    // 录制中每 250 ms 换一个新的 Recording（时长、行数），按状态的种类触发，不按每一份
    LaunchedEffect(state::class) {
        val kind = RecordingHaptics.feedback(last[0], state, sensitive)
        last[0] = state
        if (kind != null) haptics.perform(kind, origin)
    }
}
