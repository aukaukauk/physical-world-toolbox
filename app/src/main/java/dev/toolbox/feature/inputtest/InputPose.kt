package dev.toolbox.feature.inputtest

import android.view.KeyEvent
import kotlin.math.hypot
import kotlin.math.max

/** 画上的一个摇杆：[x]、[y] 在单位圆里；推出去了或按下去了是 [active]。 */
data class StickPose(val x: Float = 0f, val y: Float = 0f, val active: Boolean = false)

/** 手柄图照着画的样子。扳机 0..1，[pressed] 是按着的键码。 */
data class PadPose(
    val left: StickPose = StickPose(),
    val right: StickPose = StickPose(),
    val leftTrigger: Float = 0f,
    val rightTrigger: Float = 0f,
    val pressed: Set<Int> = emptySet(),
)

/** 手柄现在的读数换成图上的样子。没有扳机轴的手柄，扳机按键按着就算按到底。 */
fun padPose(pad: PadView, keys: KeysView): PadPose {
    val pressed = keys.pressedCodes + pad.dpad
    fun stick(view: StickView?, thumb: Int): StickPose {
        val down = thumb in pressed
        if (view == null || !view.hasData || !view.x.isFinite() || !view.y.isFinite()) return StickPose(active = down)
        val reach = hypot(view.x, view.y)
        // 方形行程的摇杆推到角上会超出单位圆，画的时候收回圆上
        val scale = if (reach > 1f) 1f / reach else 1f
        return StickPose(view.x * scale, view.y * scale, active = down || reach > max(view.flat, STILL_RADIUS))
    }
    fun trigger(view: TriggerView?, button: Int): Float = max(view?.fraction ?: 0f, if (view == null && button in pressed) 1f else 0f)
    return PadPose(
        left = stick(pad.left, KeyEvent.KEYCODE_BUTTON_THUMBL),
        right = stick(pad.right, KeyEvent.KEYCODE_BUTTON_THUMBR),
        leftTrigger = trigger(pad.leftTrigger, KeyEvent.KEYCODE_BUTTON_L2),
        rightTrigger = trigger(pad.rightTrigger, KeyEvent.KEYCODE_BUTTON_R2),
        pressed = pressed,
    )
}

/** 离中心这么近算没推，漂移不该让摇杆一直亮着。 */
private const val STILL_RADIUS = 0.1f

/** 漂移那一格写什么：[offset] 有数时写数，否则写 [note] 对应的话；都没有是还没测。 */
data class DriftReading(val offset: Float? = null, val note: DriftNote? = null)

enum class DriftNote { ABSENT, MOVED, NO_DATA }

/** 一个摇杆的漂移。[present]：手柄有没有这个摇杆；[measuring]：正在测，旧结果先不写。 */
fun driftReading(rest: StickRest?, present: Boolean, measuring: Boolean): DriftReading = when {
    !present -> DriftReading(note = DriftNote.ABSENT)
    measuring || rest == null -> DriftReading()
    rest.result.moved -> DriftReading(note = DriftNote.MOVED)
    rest.noData -> DriftReading(note = DriftNote.NO_DATA)
    else -> DriftReading(offset = rest.result.offset)
}

/** 键盘图上的一个键：键码和宽度（1 是字母键那么宽）。 */
data class KeyCap(val code: Int, val units: Float = 1f)

/** 键盘图画的键：主键区五行，每行一样宽。功能键、方向键、数字小键盘不在图上，按了照样记进列表。 */
object KeyboardLayout {
    const val ROW_UNITS = 15f

    val rows: List<List<KeyCap>> = listOf(
        listOf(KeyCap(KeyEvent.KEYCODE_GRAVE)) +
            (KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9).map { KeyCap(it) } +
            caps(KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_EQUALS) +
            KeyCap(KeyEvent.KEYCODE_DEL, 2f),
        listOf(KeyCap(KeyEvent.KEYCODE_TAB, 1.5f)) +
            letters("QWERTYUIOP") + caps(KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.KEYCODE_RIGHT_BRACKET) +
            KeyCap(KeyEvent.KEYCODE_BACKSLASH, 1.5f),
        listOf(KeyCap(KeyEvent.KEYCODE_CAPS_LOCK, 1.75f)) +
            letters("ASDFGHJKL") + caps(KeyEvent.KEYCODE_SEMICOLON, KeyEvent.KEYCODE_APOSTROPHE) +
            KeyCap(KeyEvent.KEYCODE_ENTER, 2.25f),
        listOf(KeyCap(KeyEvent.KEYCODE_SHIFT_LEFT, 2.25f)) +
            letters("ZXCVBNM") + caps(KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_SLASH) +
            KeyCap(KeyEvent.KEYCODE_SHIFT_RIGHT, 2.75f),
        listOf(
            KeyCap(KeyEvent.KEYCODE_CTRL_LEFT, 1.25f),
            KeyCap(KeyEvent.KEYCODE_META_LEFT, 1.25f),
            KeyCap(KeyEvent.KEYCODE_ALT_LEFT, 1.25f),
            KeyCap(KeyEvent.KEYCODE_SPACE, 6.25f),
            KeyCap(KeyEvent.KEYCODE_ALT_RIGHT, 1.25f),
            KeyCap(KeyEvent.KEYCODE_META_RIGHT, 1.25f),
            KeyCap(KeyEvent.KEYCODE_MENU, 1.25f),
            KeyCap(KeyEvent.KEYCODE_CTRL_RIGHT, 1.25f),
        ),
    )

    private fun caps(vararg codes: Int) = codes.map { KeyCap(it) }

    /** 键码里字母是连着排的。 */
    private fun letters(text: String) = text.map { KeyCap(KeyEvent.KEYCODE_A + (it - 'A')) }
}
