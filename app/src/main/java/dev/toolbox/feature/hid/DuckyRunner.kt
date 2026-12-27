package dev.toolbox.feature.hid

import kotlinx.coroutines.delay
import kotlinx.coroutines.yield

/**
 * 把脚本一行一行变成输入报告发出去。一份脚本用一个，跑完或取消以后扔掉。
 * 按住的键（HOLD）一直带在后面的键盘、鼠标报告里，直到 RELEASE；跑完时由 [run] 全部松开，取消时由调用方补发全零报告。
 *
 * @param send 排一条报告。
 * @param gapMillis 按下和松开之间、两个键之间隔多久。
 * @param onLine 开始做第几行（从 0 数）。
 * @param waitForButton 挂起到用户点了「继续」。
 */
class DuckyRunner(
    private val send: (id: Int, data: ByteArray) -> Unit,
    private val gapMillis: Long,
    private val onLine: (Int) -> Unit,
    private val waitForButton: suspend () -> Unit,
) {
    private var defaultDelay = 0L
    private var stringDelay = 0L
    private var nextStringDelay: Long? = null

    /** 按住的键，最早按住的在前。同一个键按两次只算一次。 */
    private val held = LinkedHashSet<HeldKey>()

    private val heldModifiers get() = held.fold(0) { bits, key -> bits or key.stroke.modifiers }
    private val heldUsages get() = held.map { it.stroke.usage }.filter { it != 0 }
    private val heldButtons get() = held.fold(0) { bits, key -> bits or key.button }

    suspend fun run(lines: List<DuckyLine>) {
        var previous: DuckyOp? = null
        lines.forEachIndexed { i, line ->
            val op = line.op
            if (op == DuckyOp.Note || op == DuckyOp.Skipped || op == DuckyOp.Unknown) return@forEachIndexed
            onLine(i)
            if (op is DuckyOp.Repeat) {
                val again = previous ?: return@forEachIndexed
                for (n in 0 until op.times) {
                    // 重复的可能是一条不等待的命令，让取消有机会生效
                    yield()
                    step(again)
                }
            } else {
                step(op)
                previous = op
            }
        }
        if (held.isNotEmpty()) {
            held.clear()
            keys()
            mouse()
        }
    }

    private suspend fun step(op: DuckyOp) {
        if (defaultDelay > 0) delay(defaultDelay)
        when (op) {
            is DuckyOp.Delay -> delay(op.millis)
            is DuckyOp.DefaultDelay -> defaultDelay = op.millis
            is DuckyOp.StringDelay -> if (op.once) nextStringDelay = op.millis else stringDelay = op.millis
            is DuckyOp.Type -> type(op)
            is DuckyOp.Press -> press(op.stroke)
            is DuckyOp.Hold -> hold(op.key)
            is DuckyOp.Release -> release(op.key)
            is DuckyOp.AltCodes -> op.codes.forEach { altCode(it) }
            is DuckyOp.SysRq -> sysRq(op.stroke)
            is DuckyOp.Media -> consumer(op.usage) { delay(gapMillis) }
            is DuckyOp.Globe -> consumer(ConsumerKeys.GLOBE) {
                delay(gapMillis)
                press(op.stroke)
            }
            is DuckyOp.Click -> {
                mouse(extra = op.button)
                delay(gapMillis)
                mouse()
                delay(gapMillis)
            }
            is DuckyOp.Move -> travel(op.dx, op.dy) { dx, dy -> mouse(dx = dx, dy = dy) }
            is DuckyOp.Scroll -> travel(op.delta, 0) { d, _ -> mouse(wheel = d) }
            DuckyOp.WaitForButton -> waitForButton()
            is DuckyOp.Repeat, DuckyOp.Note, DuckyOp.Skipped, DuckyOp.Unknown -> Unit
        }
    }

    private suspend fun type(op: DuckyOp.Type) {
        val between = nextStringDelay ?: stringDelay
        nextStringDelay = null
        for (c in op.text) {
            press(asciiKeystroke(c) ?: continue)
            if (between > gapMillis) delay(between - gapMillis)
        }
        if (op.enter) press(Keystroke(0, HidKeys.ENTER))
    }

    private suspend fun press(stroke: Keystroke) {
        keys(stroke.modifiers, stroke.usage)
        delay(gapMillis)
        keys()
        delay(gapMillis)
    }

    private suspend fun hold(key: HeldKey) {
        // 键盘报告一共六个位置，留一个给后面要按的键
        val full = key.stroke.usage != 0 && heldUsages.size >= MAX_HELD_KEYS
        if (!full) held += key
        if (key.button != 0) mouse() else keys()
        delay(gapMillis)
    }

    private suspend fun release(key: HeldKey) {
        held -= key
        if (key.button != 0) mouse() else keys()
        delay(gapMillis)
    }

    private suspend fun altCode(digits: String) {
        keys(MODIFIER_LEFT_ALT)
        delay(gapMillis)
        for (d in digits) {
            keys(MODIFIER_LEFT_ALT, keypadUsage(d))
            delay(gapMillis)
            keys(MODIFIER_LEFT_ALT)
            delay(gapMillis)
        }
        keys()
        delay(gapMillis)
    }

    private suspend fun sysRq(stroke: Keystroke) {
        keys(MODIFIER_LEFT_ALT, HidKeys.PRINT_SCREEN)
        delay(gapMillis)
        keys(MODIFIER_LEFT_ALT or stroke.modifiers, HidKeys.PRINT_SCREEN, stroke.usage)
        delay(gapMillis)
        keys()
        delay(gapMillis)
    }

    private suspend fun consumer(usage: Int, whileDown: suspend () -> Unit) {
        send(REPORT_CONSUMER, consumerReport(usage))
        whileDown()
        send(REPORT_CONSUMER, consumerReport(0))
        delay(gapMillis)
    }

    /** 一条鼠标报告最多走 127，远的拆成几条，两个方向一起到。 */
    private suspend fun travel(x: Int, y: Int, report: (Int, Int) -> Unit) {
        val steps = (maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) + MOUSE_AXIS_LIMIT - 1) / MOUSE_AXIS_LIMIT
        var doneX = 0
        var doneY = 0
        for (n in 1..steps) {
            val toX = x * n / steps
            val toY = y * n / steps
            report(toX - doneX, toY - doneY)
            doneX = toX
            doneY = toY
            delay(gapMillis)
        }
    }

    private fun keys(modifiers: Int = 0, vararg usages: Int) = send(
        REPORT_KEYBOARD,
        keyboardReport(heldModifiers or modifiers, (heldUsages + usages.filter { it != 0 }).distinct()),
    )

    private fun mouse(extra: Int = 0, dx: Int = 0, dy: Int = 0, wheel: Int = 0) =
        send(REPORT_MOUSE, mouseReport(heldButtons or extra, dx, dy, wheel))
}

/** 最多同时按住几个普通键。 */
private const val MAX_HELD_KEYS = 5

/** 小键盘数字键的用途编号：1–9 是 0x59–0x61，0 是 0x62。 */
private fun keypadUsage(digit: Char): Int = if (digit == '0') 0x62 else 0x59 + (digit - '1')
