package dev.toolbox.feature.hid

/*
 * 蓝牙遥控的报告描述符和几种输入报告的拼装。纯函数，不碰安卓，单元测试覆盖。
 *
 * 描述符里有三个应用集合，各用一个报告编号：
 * - 键盘（1）：8 字节 `[修饰键, 保留, 键1…键6]`；
 * - 鼠标（2）：4 字节 `[按键位, dx, dy, 滚轮]`，后三项是 −127…127 的有符号数；
 * - 多媒体键（3）：2 字节小端的用途编号（HID Usage Tables 的 Consumer 页），0 表示松开；
 * - 横滚（4）：1 字节，−127…127，归在鼠标里。单独一个编号：以前配对过的电脑记着旧的描述符，
 *   改动鼠标报告的长度会让整个鼠标失灵，多一个不认识的编号只是横滚不起作用，重新配对就好。
 */

/** 键盘报告的编号。 */
const val REPORT_KEYBOARD = 1

/** 鼠标报告的编号。 */
const val REPORT_MOUSE = 2

/** 多媒体键报告的编号。 */
const val REPORT_CONSUMER = 3

/** 横滚报告的编号。 */
const val REPORT_PAN = 4

/** 各种报告的字节数（不含报告编号，系统在发送时自己加）。 */
const val KEYBOARD_REPORT_SIZE = 8
const val MOUSE_REPORT_SIZE = 4
const val CONSUMER_REPORT_SIZE = 2
const val PAN_REPORT_SIZE = 1

/** 鼠标报告里位移和滚轮的上下限。 */
const val MOUSE_AXIS_LIMIT = 127

/** 鼠标左键、右键、中键在按键位里的位置。 */
const val MOUSE_LEFT = 0x01
const val MOUSE_RIGHT = 0x02
const val MOUSE_MIDDLE = 0x04

/** 修饰键位：左 Ctrl、左 Shift、左 Alt、左 GUI（Windows 键、Mac 的 Command）。 */
const val MODIFIER_LEFT_CTRL = 0x01
const val MODIFIER_LEFT_SHIFT = 0x02
const val MODIFIER_LEFT_ALT = 0x04
const val MODIFIER_LEFT_GUI = 0x08

private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

/** 报告描述符，143 字节。逐项的含义见各段注释，`hidItems` 能把它拆回一项一项。 */
val HID_DESCRIPTOR: ByteArray = bytes(
    // 键盘：Usage Page (Generic Desktop) / Usage (Keyboard) / Collection (Application) / Report ID 1
    0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, REPORT_KEYBOARD,
    // 修饰键：Usage Page (Keyboard)，用途 0xE0–0xE7，8 个 1 位的变量
    0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
    // 保留字节（常量）
    0x75, 0x08, 0x95, 0x01, 0x81, 0x01,
    // 六个按键槽：用途 0x00–0x73 的数组（到 F24）
    0x75, 0x08, 0x95, 0x06, 0x15, 0x00, 0x25, 0x73, 0x05, 0x07, 0x19, 0x00, 0x29, 0x73, 0x81, 0x00,
    0xC0,
    // 鼠标：Usage (Mouse) / Collection (Application) / Report ID 2 / Usage (Pointer) / Collection (Physical)
    0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, 0x85, REPORT_MOUSE, 0x09, 0x01, 0xA1, 0x00,
    // 三个按键（Button 页 1–3），各 1 位，再补 5 位常量凑满一个字节
    0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x03, 0x81, 0x02,
    0x75, 0x05, 0x95, 0x01, 0x81, 0x01,
    // X、Y、滚轮：−127…127，各 8 位，相对量
    0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x03, 0x81, 0x06,
    // 横滚：Report ID 4，Usage Page (Consumer) / Usage (AC Pan)，−127…127，8 位，相对量
    0x85, REPORT_PAN, 0x05, 0x0C, 0x0A, 0x38, 0x02, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x01, 0x81, 0x06,
    0xC0, 0xC0,
    // 多媒体键：Usage Page (Consumer) / Usage (Consumer Control) / Collection (Application) / Report ID 3
    0x05, 0x0C, 0x09, 0x01, 0xA1, 0x01, 0x85, REPORT_CONSUMER,
    // 一个 16 位的用途编号，0x000–0x3FF 的数组
    0x15, 0x00, 0x26, 0xFF, 0x03, 0x19, 0x00, 0x2A, 0xFF, 0x03, 0x75, 0x10, 0x95, 0x01, 0x81, 0x00,
    0xC0,
)

/** 键盘报告：一个修饰键字节和最多一个按键（[usage] 为 0 表示没有按键）。 */
fun keyboardReport(modifiers: Int, usage: Int): ByteArray {
    val report = ByteArray(KEYBOARD_REPORT_SIZE)
    report[0] = modifiers.toByte()
    report[2] = usage.toByte()
    return report
}

/** 键盘报告：修饰键和同时按着的几个键，超过六个的不发。 */
fun keyboardReport(modifiers: Int, usages: List<Int>): ByteArray {
    val report = ByteArray(KEYBOARD_REPORT_SIZE)
    report[0] = modifiers.toByte()
    usages.take(KEYBOARD_REPORT_SIZE - 2).forEachIndexed { i, usage -> report[2 + i] = usage.toByte() }
    return report
}

/** 鼠标报告。位移和滚轮超出 ±127 的部分夹掉。 */
fun mouseReport(buttons: Int, dx: Int, dy: Int, wheel: Int): ByteArray = byteArrayOf(
    buttons.toByte(),
    dx.coerceIn(-MOUSE_AXIS_LIMIT, MOUSE_AXIS_LIMIT).toByte(),
    dy.coerceIn(-MOUSE_AXIS_LIMIT, MOUSE_AXIS_LIMIT).toByte(),
    wheel.coerceIn(-MOUSE_AXIS_LIMIT, MOUSE_AXIS_LIMIT).toByte(),
)

/** 横滚报告，向右为正。 */
fun panReport(pan: Int): ByteArray = byteArrayOf(pan.coerceIn(-MOUSE_AXIS_LIMIT, MOUSE_AXIS_LIMIT).toByte())

/** 多媒体键报告：16 位用途编号，小端。 */
fun consumerReport(usage: Int): ByteArray = byteArrayOf((usage and 0xFF).toByte(), ((usage shr 8) and 0xFF).toByte())

/** 某个报告编号的全零报告（松开所有键、不动）。不认识的编号为 null。 */
fun idleReport(id: Int): ByteArray? = reportSize(id)?.let(::ByteArray)

/** 某个报告编号的字节数；不认识的编号为 null。 */
fun reportSize(id: Int): Int? = when (id) {
    REPORT_KEYBOARD -> KEYBOARD_REPORT_SIZE
    REPORT_MOUSE -> MOUSE_REPORT_SIZE
    REPORT_CONSUMER -> CONSUMER_REPORT_SIZE
    REPORT_PAN -> PAN_REPORT_SIZE
    else -> null
}

/** 描述符里的一项（短格式）：类型（0 主项、1 全局、2 局部）、标签、数据（按小端读出的无符号数）和它在描述符里的起点。 */
data class HidItem(val type: Int, val tag: Int, val data: Long, val size: Int, val offset: Int) {
    /** 前缀字节里的「类型 + 标签」部分（去掉长度位），例如 Collection 是 0xA0、Report ID 是 0x84。 */
    val code: Int get() = (tag shl 4) or (type shl 2)
}

/**
 * 把描述符逐项拆开（只认短格式，HID 1.11 §6.2.2.2）。遇到长格式项或末尾不够一项时抛 [IllegalArgumentException]。
 */
fun hidItems(descriptor: ByteArray): List<HidItem> {
    val items = mutableListOf<HidItem>()
    var i = 0
    while (i < descriptor.size) {
        val prefix = descriptor[i].toInt() and 0xFF
        require(prefix != LONG_ITEM_PREFIX) { "long item at $i" }
        val size = when (prefix and 0x03) {
            3 -> 4
            else -> prefix and 0x03
        }
        require(i + 1 + size <= descriptor.size) { "truncated item at $i" }
        var data = 0L
        for (b in 0 until size) data = data or ((descriptor[i + 1 + b].toLong() and 0xFF) shl (8 * b))
        items += HidItem(type = (prefix shr 2) and 0x03, tag = prefix shr 4, data = data, size = size, offset = i)
        i += 1 + size
    }
    return items
}

private const val LONG_ITEM_PREFIX = 0xFE
