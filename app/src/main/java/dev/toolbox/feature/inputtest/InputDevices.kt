package dev.toolbox.feature.inputtest

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationEffect
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import dev.toolbox.core.input.ExternalInputTap
import kotlin.math.roundToInt

/**
 * 系统的输入设备 → [InputDeviceInfo]，以及震动。这一页里和系统版本有关的判断都在这个文件。
 *
 * 只列外接（`isExternal`，API 29 起有，正好是最低版本）、不是虚拟设备的手柄和字母键盘（[deviceKind]）。
 */
internal object InputDevices {

    fun list(context: Context): List<InputDeviceInfo> {
        val manager = context.getSystemService(InputManager::class.java) ?: return emptyList()
        return manager.inputDeviceIds.asList().mapNotNull { id -> InputDevice.getDevice(id)?.let(::info) }
    }

    /** 让这台手柄震 300 毫秒。设备没有马达、系统不支持、中途出错都当没有，不报错。 */
    fun vibrate(deviceId: Int) {
        runCatching {
            val device = InputDevice.getDevice(deviceId) ?: return
            val effect = VibrationEffect.createOneShot(VIBRATE_MILLIS, VibrationEffect.DEFAULT_AMPLITUDE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                device.vibratorManager.vibrate(CombinedVibration.createParallel(effect))
            } else {
                @Suppress("DEPRECATION")
                device.vibrator.vibrate(effect)
            }
        }
    }

    /** 键码的系统名，去掉 `KEYCODE_`；键码未知时为空（页面改写扫描码）。 */
    fun keyName(code: Int): String =
        if (code == KeyEvent.KEYCODE_UNKNOWN) "" else KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")

    private fun info(device: InputDevice): InputDeviceInfo? {
        if (!device.isExternal || device.isVirtual) return null
        val kind = deviceKind(device.sources, device.keyboardType) ?: return null
        val axes = device.motionRanges
            .filter { it.isFromSource(InputDevice.SOURCE_JOYSTICK) }
            .distinctBy { it.axis }
            .map { AxisInfo(it.axis, MotionEvent.axisToString(it.axis).removePrefix("AXIS_"), it.min, it.max, it.flat) }
        val declared = if (kind == DeviceKind.GAMEPAD) {
            val has = device.hasKeys(*StandardButtons.CODES)
            StandardButtons.ALL.filterIndexed { i, _ -> has.getOrElse(i) { false } }
        } else {
            emptyList()
        }
        return InputDeviceInfo(
            id = device.id,
            name = device.name.orEmpty(),
            vendorId = device.vendorId,
            productId = device.productId,
            kind = kind,
            controllerNumber = device.controllerNumber,
            axes = axes,
            declaredKeys = declared,
            hasVibrator = runCatching { hasVibrator(device) }.getOrDefault(false),
            batteryPercent = runCatching { batteryPercent(device) }.getOrNull(),
        )
    }

    private fun hasVibrator(device: InputDevice): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            device.vibratorManager.vibratorIds.isNotEmpty()
        } else {
            @Suppress("DEPRECATION")
            device.vibrator.hasVibrator()
        }

    private fun batteryPercent(device: InputDevice): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val battery = device.batteryState
        val capacity = battery.capacity
        if (!battery.isPresent || capacity.isNaN()) return null
        return (capacity * 100f).roundToInt().coerceIn(0, 100)
    }

    private const val VIBRATE_MILLIS = 300L
}

/**
 * 测试页挂到 [ExternalInputTap] 上的监听者：从事件里当场取数交给 ViewModel，不保留事件对象。
 *
 * - 摇杆：来源是摇杆、动作是 MOVE、设备在列表里才处理（吃掉）；其余（鼠标悬停、滚轮）照常分发。
 *   手柄事件是成批来的，先按顺序处理历史采样，再处理当前值。
 * - 按键：[shouldConsumeKey] 为真、并且设备在列表里才处理（吃掉）。设备不在列表里（刚连上、列表回调还没到）
 *   时重列一次；重列后还不在（媒体键、翻页笔这类不列的设备），到设备列表下次变化前都直接放过，不再重列。
 *   长按的重复事件只吃掉、不记，也不触发重列。
 */
internal class InputTapListener(
    private val context: Context,
    private val vm: InputTestViewModel,
) : ExternalInputTap.Listener {

    // 按设备的轴数复用，不每个事件分配
    private var buffer = FloatArray(0)

    override fun onMotion(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.actionMasked != MotionEvent.ACTION_MOVE) return false
        val id = event.deviceId
        val axes = vm.axesOf(id) ?: return false
        if (buffer.size != axes.size) buffer = FloatArray(axes.size)
        val values = buffer
        for (h in 0 until event.historySize) {
            for (i in axes.indices) values[i] = event.getHistoricalAxisValue(axes[i], h)
            vm.onMotionSample(id, event.getHistoricalEventTime(h), values)
        }
        for (i in axes.indices) values[i] = event.getAxisValue(axes[i])
        vm.onMotionSample(id, event.eventTime, values)
        return true
    }

    override fun onKey(event: KeyEvent): Boolean {
        val id = event.deviceId
        if (!vm.isListed(id)) {
            if (event.repeatCount > 0 || !vm.shouldRelist(id)) return false
            val device = event.device ?: return false
            if (!shouldConsumeKey(device.isExternal, device.isVirtual, event.source)) return false
            vm.onDevices(InputDevices.list(context))
            if (!vm.isListed(id)) {
                vm.markUnlisted(id)
                return false
            }
        } else if (!shouldConsumeKey(external = true, virtual = false, source = event.source)) {
            // 列表里的设备都是外接、非虚拟的；只看这个事件的来源（键盘带触控板时，触控板的返回是鼠标来源）
            return false
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                vm.onKey(id, down = true, code = event.keyCode, scanCode = event.scanCode, name = InputDevices.keyName(event.keyCode))
            }
            KeyEvent.ACTION_UP -> vm.onKey(id, down = false, code = event.keyCode, scanCode = event.scanCode, name = "")
        }
        return true
    }
}
