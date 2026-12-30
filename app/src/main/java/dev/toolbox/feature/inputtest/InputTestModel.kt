package dev.toolbox.feature.inputtest

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import dev.toolbox.core.fixed as plainDecimals
import dev.toolbox.core.measure.NO_READING_TEXT
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * 手柄与键盘页的纯数据和纯函数。用到的 InputDevice / KeyEvent / MotionEvent 常量都是编译期整数，
 * 不调用任何 Android 方法，可以在 JVM 单元测试里直接用。
 */

/** 页面认的两种外接设备。鼠标、触控板、遥控器这类不列。 */
enum class DeviceKind { GAMEPAD, KEYBOARD }

/** 设备的一个轴：系统声明的范围和死区（`flat`，0 表示没声明）。[name] 是去掉 `AXIS_` 的系统名。 */
data class AxisInfo(val axis: Int, val name: String, val min: Float, val max: Float, val flat: Float)

/** 一个键：键码和去掉 `KEYCODE_` 的系统名。 */
data class KeyRef(val code: Int, val name: String)

/** 一台外接设备，从系统的 InputDevice 抄出来的纯数据。 */
data class InputDeviceInfo(
    val id: Int,
    val name: String,
    val vendorId: Int,
    val productId: Int,
    val kind: DeviceKind,
    /** 系统给手柄排的号（1 起）；0 表示没排号。 */
    val controllerNumber: Int,
    /** 摇杆类的轴（`SOURCE_JOYSTICK`），按系统列出的顺序。 */
    val axes: List<AxisInfo>,
    /** 标准手柄键里设备自己声明有的（`InputDevice.hasKeys`），按 [StandardButtons.ALL] 的顺序。 */
    val declaredKeys: List<KeyRef>,
    val hasVibrator: Boolean,
    val batteryPercent: Int?,
)

private infix fun Int.has(source: Int): Boolean = (this and source) == source

/**
 * 按系统报的来源判断是哪种设备：带手柄或摇杆来源的算手柄（很多手柄同时报键盘来源）；
 * 否则带键盘来源、而且是字母键盘的算键盘；其余（遥控器、只有几个键的设备、鼠标）返回 null。
 */
fun deviceKind(sources: Int, keyboardType: Int): DeviceKind? = when {
    sources has InputDevice.SOURCE_GAMEPAD || sources has InputDevice.SOURCE_JOYSTICK -> DeviceKind.GAMEPAD
    sources has InputDevice.SOURCE_KEYBOARD && keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC -> DeviceKind.KEYBOARD
    else -> null
}

/**
 * 这个按键事件要不要由测试页吃掉：设备外接、不是虚拟设备，而且事件来源是键盘、手柄或方向键。
 * 手机自己的音量键（内置设备）、屏幕手势产生的返回（虚拟键盘设备）、鼠标右键的返回（来源是鼠标）都不吃。
 */
fun shouldConsumeKey(external: Boolean, virtual: Boolean, source: Int): Boolean =
    external && !virtual &&
        (source has InputDevice.SOURCE_KEYBOARD || source has InputDevice.SOURCE_GAMEPAD || source has InputDevice.SOURCE_DPAD)

/** 标准手柄键：按键卡先列设备声明有的这几个。名字和 `KeyEvent.keyCodeToString` 去掉前缀以后一样。 */
object StandardButtons {
    val DPAD_UP = KeyRef(KeyEvent.KEYCODE_DPAD_UP, "DPAD_UP")
    val DPAD_DOWN = KeyRef(KeyEvent.KEYCODE_DPAD_DOWN, "DPAD_DOWN")
    val DPAD_LEFT = KeyRef(KeyEvent.KEYCODE_DPAD_LEFT, "DPAD_LEFT")
    val DPAD_RIGHT = KeyRef(KeyEvent.KEYCODE_DPAD_RIGHT, "DPAD_RIGHT")

    /** 四个方向，按「上下左右」。 */
    val DPAD: List<KeyRef> = listOf(DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT)

    val ALL: List<KeyRef> = listOf(
        KeyRef(KeyEvent.KEYCODE_BUTTON_A, "BUTTON_A"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_B, "BUTTON_B"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_X, "BUTTON_X"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_Y, "BUTTON_Y"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_L1, "BUTTON_L1"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_R1, "BUTTON_R1"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_L2, "BUTTON_L2"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_R2, "BUTTON_R2"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_THUMBL, "BUTTON_THUMBL"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_THUMBR, "BUTTON_THUMBR"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_START, "BUTTON_START"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_SELECT, "BUTTON_SELECT"),
        KeyRef(KeyEvent.KEYCODE_BUTTON_MODE, "BUTTON_MODE"),
    ) + DPAD

    val CODES: IntArray = ALL.map { it.code }.toIntArray()
}

/** 一个摇杆用的两个轴。 */
data class StickAxes(val x: Int, val y: Int)

/**
 * 左右摇杆、扳机、方向键各对应哪个轴。安卓对手柄只有约定、没有强制，所以按常见情况推：
 *
 * - 左摇杆 X、Y。
 * - 有扳机轴（LTRIGGER / RTRIGGER，或 BRAKE / GAS）时：扳机取前者、没有取后者（报 LTRIGGER 的手柄通常同时报同样的 BRAKE，
 *   不重复显示）；右摇杆 Z、RZ，没有就 RX、RY。
 * - 没有扳机轴时：Z、RZ、RX、RY 都有 → 右摇杆 RX、RY，扳机 Z、RZ（[triggersGuessed]，没有键位表的手柄常这样报）；
 *   只有 Z、RZ 或只有 RX、RY → 当右摇杆。
 * - 方向键 HAT_X、HAT_Y（−1 是左 / 上）。
 */
data class GamepadLayout(
    val left: StickAxes?,
    val right: StickAxes?,
    val leftTrigger: Int?,
    val rightTrigger: Int?,
    val triggersGuessed: Boolean,
    val hat: StickAxes?,
) {
    val hasSticks: Boolean get() = left != null || right != null

    companion object {
        fun from(axes: Set<Int>): GamepadLayout {
            fun pair(x: Int, y: Int) = if (x in axes && y in axes) StickAxes(x, y) else null
            fun first(a: Int, b: Int) = when {
                a in axes -> a
                b in axes -> b
                else -> null
            }
            val left = pair(MotionEvent.AXIS_X, MotionEvent.AXIS_Y)
            val hat = pair(MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y)
            val zrz = pair(MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ)
            val rxry = pair(MotionEvent.AXIS_RX, MotionEvent.AXIS_RY)
            val lt = first(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE)
            val rt = first(MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)
            if (lt != null || rt != null) {
                return GamepadLayout(left, zrz ?: rxry, lt, rt, triggersGuessed = false, hat = hat)
            }
            if (zrz != null && rxry != null) {
                return GamepadLayout(left, rxry, zrz.x, zrz.y, triggersGuessed = true, hat = hat)
            }
            return GamepadLayout(left, zrz ?: rxry, null, null, triggersGuessed = false, hat = hat)
        }
    }
}

/** 方向键轴换成按着的方向键：小于 −0.5 是左 / 上，大于 0.5 是右 / 下。 */
fun hatKeys(hatX: Float, hatY: Float): Set<Int> =
    hats[hatPosition(hatX) + 3 * hatPosition(hatY)]

private fun hatPosition(value: Float): Int = when {
    value < -HAT_THRESHOLD -> 1
    value > HAT_THRESHOLD -> 2
    else -> 0
}

// 共九种方向组合。事件密集时按位置取只读集合，仍按先横后纵的顺序发键。
private val hats = Array(9) { i ->
    buildSet {
        when (i % 3) {
            1 -> add(KeyEvent.KEYCODE_DPAD_LEFT)
            2 -> add(KeyEvent.KEYCODE_DPAD_RIGHT)
        }
        when (i / 3) {
            1 -> add(KeyEvent.KEYCODE_DPAD_UP)
            2 -> add(KeyEvent.KEYCODE_DPAD_DOWN)
        }
    }
}

private const val HAT_THRESHOLD = 0.5f

/** 页面上的数字格式。都用 `Locale.ROOT`，负号是 U+2212。 */
object InputTestFormat {
    private const val MINUS = '−'

    /** 轴值：`+0.012`、`−0.004`；四舍五入为 0 时写 `0.000`，不带符号。 */
    fun signed3(v: Float): String {
        if (!v.isFinite()) return NO_READING_TEXT
        val digits = plainDecimals(abs(v), 3)
        if (digits == "0.000") return digits
        return (if (v < 0) MINUS else '+') + digits
    }

    /** 不带正号的定点数（范围、死区、偏移、扳机值）。负数用 U+2212，四舍五入为 0 时不带负号。 */
    fun fixed(v: Float, decimals: Int): String {
        if (!v.isFinite()) return NO_READING_TEXT
        val digits = plainDecimals(abs(v), decimals)
        val zero = digits.all { it == '0' || it == '.' }
        return if (v < 0 && !zero) MINUS + digits else digits
    }

    /** 百分数一位小数，不带「%」：0.041 → `4.1`。 */
    fun percent1(fraction: Float): String = fixed(fraction * 100f, 1)

    /** 上报频率取整：125.3 → `125`。 */
    fun hz(v: Float): String = if (v.isFinite()) v.roundToInt().toString() else NO_READING_TEXT

    /** VID / PID：四位大写十六进制。 */
    fun hex4(v: Int): String = String.format(Locale.ROOT, "%04X", v and 0xFFFF)
}
