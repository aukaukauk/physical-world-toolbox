package dev.toolbox.feature.inputtest

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.TimerFrameClock
import dev.toolbox.core.source.frameTicks
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * 手柄与键盘页的 ViewModel：把事件交给 [InputTestSession]，每帧最多拼一次界面状态。
 *
 * 所有方法都在主线程调（事件来自 Activity 的分发，设备变化的回调挂在主线程的 Handler 上），所以 session 不加锁。
 * 事件到来时只改 session、标一下「脏了」；选中手柄时没有事件也每秒刷新两次，让「上报频率」在停下后变成「—」、
 * 「一直没反应」的提示按时出现。
 *
 * @param now 和事件时间同一个基准的时钟（`SystemClock.uptimeMillis`）。
 * @param idleClock 没有事件时每秒那两次刷新用的节拍，不用和屏幕对齐。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InputTestViewModel(
    initialDevices: List<InputDeviceInfo>,
    private val now: () -> Long = SystemClock::uptimeMillis,
    private val clock: FrameClock = DisplayFrameClock,
    idleClock: FrameClock = TimerFrameClock,
) : ViewModel() {

    private val session = InputTestSession().apply { setDevices(initialDevices, now()) }

    private val dirty = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 选中的是手柄，要定时刷新（[InputTestSession.padSelected]）。 */
    private val timed = MutableStateFlow(session.padSelected)

    // 只在主线程读写
    private var restJob: Job? = null

    val state: StateFlow<InputTestUiState> =
        merge(dirty, timed.flatMapLatest { if (it) frameTicks(idleClock, IDLE_REFRESH_HZ).map { } else emptyFlow<Unit>() })
            .onStart { emit(Unit) }
            .perFrame(clock)
            .map { session.snapshot(now()) }
            .stateInScreen(viewModelScope, session.snapshot(now()))

    fun onDevices(devices: List<InputDeviceInfo>) {
        session.setDevices(devices, now())
        markDirty()
    }

    fun isListed(deviceId: Int): Boolean = session.isListed(deviceId)

    fun shouldRelist(deviceId: Int): Boolean = session.shouldRelist(deviceId)

    fun markUnlisted(deviceId: Int) = session.markUnlisted(deviceId)

    /** 手柄各轴的轴号；不是列表里的手柄返回 null（这时摇杆事件不归本页处理）。 */
    fun axesOf(deviceId: Int): IntArray? = session.axesOf(deviceId)

    fun onKey(deviceId: Int, down: Boolean, code: Int, scanCode: Int, name: String) {
        session.onKey(deviceId, down, code, scanCode, name)
        markDirty()
    }

    fun onMotionSample(deviceId: Int, timeMillis: Long, values: FloatArray) {
        session.onMotionSample(deviceId, timeMillis, values)
        markDirty()
    }

    fun select(deviceId: Int) {
        session.select(deviceId)
        markDirty()
    }

    fun clearTrails() {
        session.clearTrails()
        markDirty()
    }

    fun clearKeys() {
        session.clearKeys()
        markDirty()
    }

    /** 「测量摇杆漂移」：没在测就开始，正在测就作废。 */
    fun toggleRest() {
        if (session.restMeasuring) {
            session.cancelRest()
            restJob?.cancel()
            markDirty()
            return
        }
        if (!session.startRest(now())) return
        restJob?.cancel()
        // 摇杆不动时系统不发事件，所以按帧取最近值，不等事件
        restJob = viewModelScope.launch {
            frameTicks(clock).takeWhile { session.restTick(now()).also { markDirty() } }.collect { }
        }
        markDirty()
    }

    /** 页面能不能收到事件（前台、转场走完、没在离开）。收不到时清掉「按着」的状态、作废正在测的摇杆漂移。 */
    fun setListening(listening: Boolean) {
        if (listening) return
        session.pause()
        restJob?.cancel()
        restJob = null
        markDirty()
    }

    private fun markDirty() {
        timed.value = session.padSelected
        dirty.tryEmit(Unit)
    }

    private companion object {
        /** 没有事件时的刷新频率。 */
        const val IDLE_REFRESH_HZ = 2
    }
}
