package dev.toolbox.feature.inputtest

import android.view.KeyEvent
import kotlin.math.max

/** 按键胶囊的三种样子。 */
enum class ChipState { IDLE, SEEN, PRESSED }

/** 一个按键胶囊：名字为空时页面写「扫描码 n」。 */
data class KeyChip(val name: String, val scanCode: Int, val state: ChipState)

/** 按键统计的快照。手柄的「已按过 n / m」只数声明过的键（[declaredSeen] / [declaredTotal]）。 */
data class KeysView(
    val chips: List<KeyChip> = emptyList(),
    val declaredSeen: Int = 0,
    val declaredTotal: Int = 0,
    val pressedCount: Int = 0,
    val maxSimultaneous: Int = 0,
    val seenCount: Int = 0,
    val log: List<KeyLogEntry> = emptyList(),
    /** 最近按过的键，新的在前。 */
    val recent: List<KeyChip> = emptyList(),
    /** 正按着的、按过的键码，画图用。键码未知的键不在里面。 */
    val pressedCodes: Set<Int> = emptySet(),
    val seenCodes: Set<Int> = emptySet(),
)

/** 一个摇杆的快照。 */
data class StickView(
    val x: Float,
    val y: Float,
    val hasData: Boolean,
    val trail: StickTrail,
    /** 系统给这两个轴声明的死区（取两者大的），0 表示没声明。 */
    val flat: Float,
    val roundness: Roundness,
)

/** 一个摇杆的摇杆漂移结果。[noData]：测之前从没收到过这个摇杆的数据，结果是 0。 */
data class StickRest(val result: RestResult, val noData: Boolean, val flat: Float)

/** 一次「测量摇杆漂移」的结果。 */
data class RestOutcome(val left: StickRest?, val right: StickRest?) {
    val sticks: List<StickRest> get() = listOfNotNull(left, right)
}

/** 摇杆漂移下面那句话说什么。 */
enum class RestVerdict { MOVED, INSIDE_DEADZONE, OUTSIDE_DEADZONE, NO_DEADZONE }

/**
 * 只陈述，不下「坏了」的结论：测的时候被推动了 → 重测；系统声明了死区时说偏移在不在里面；没声明时给一句参照。
 * 返回结论和要显示的死区（取各摇杆声明值里大的）。
 */
fun restVerdict(outcome: RestOutcome): Pair<RestVerdict, Float> {
    val sticks = outcome.sticks
    if (sticks.any { it.result.moved }) return RestVerdict.MOVED to 0f
    val declared = sticks.filter { it.flat > 0f }
    if (declared.isEmpty()) return RestVerdict.NO_DEADZONE to 0f
    val flat = declared.maxOf { it.flat }
    val inside = declared.all { it.result.offset <= it.flat }
    return (if (inside) RestVerdict.INSIDE_DEADZONE else RestVerdict.OUTSIDE_DEADZONE) to flat
}

/** 一台手柄的快照。 */
data class PadView(
    val layout: GamepadLayout,
    val left: StickView?,
    val right: StickView?,
    val leftTrigger: TriggerView?,
    val rightTrigger: TriggerView?,
    /** 按着的方向键（键码），按键和方向键轴两种来源合在一起。 */
    val dpad: Set<Int>,
    /** 有方向键轴，或者设备声明了方向键。都没有时方向键那一行不写「未按下」。 */
    val hasDpad: Boolean,
    val rateHz: Float?,
    val axes: List<Pair<AxisInfo, Float>>,
    val rest: RestOutcome?,
)

/** 手柄连上了但还没收到过事件时的提示。键盘不给：两句话说的是摇杆和手柄模式。 */
enum class IdleHint { NONE, WAITING, SLOW }

data class InputTestUiState(
    val devices: List<InputDeviceInfo> = emptyList(),
    val selectedId: Int? = null,
    /** 选中的是手柄时才有。 */
    val pad: PadView? = null,
    val keys: KeysView = KeysView(),
    val idle: IdleHint = IdleHint.NONE,
    val restMeasuring: Boolean = false,
) {
    val selected: InputDeviceInfo? get() = devices.firstOrNull { it.id == selectedId }
}

/**
 * 手柄与键盘页的全部状态和状态转换（纯类，只在主线程用）。ViewModel 只做接线，这里的规则都有单元测试。
 *
 * - 设备：[setDevices] 整表替换。每台设备有自己的按键、摇杆统计，换着看不丢；拔掉的设备连统计一起丢掉。
 * - 选中哪台：默认第一台手柄，没有手柄就第一台键盘。用户没手动点过设备列表时，哪台设备「有意地」动了就跟到哪台
 *   （按下一个键、摇杆推出去一半以上、按方向键）；只靠摇杆漂移的小抖动不会把选择抢走。手动选过就不再自动换，
 *   直到选中的那台被拔掉，回到默认规则。
 * - 摇杆漂移：[startRest] 后由外面按帧调 [restTick]，每帧取一次两个摇杆的最近值，满 [REST_MILLIS] 出结果。
 *   换设备、设备被拔掉、页面看不见（[pause]）、再点一次（[cancelRest]）都会作废这次测量。
 */
class InputTestSession {
    private class DeviceState(info: InputDeviceInfo, val addedAtMillis: Long) {
        val keys = KeyTracker()
        val pad: GamepadTracker? = if (info.kind == DeviceKind.GAMEPAD) GamepadTracker(info.axes, keys) else null
        var events = 0L
        var rest: RestOutcome? = null

        // 换设备或重新枚举时，标准按键声明可能变化。两次枚举之间只需合并一次方向键。
        var info = info
            set(value) {
                field = value
                declared = declarations(value)
                snapshot = null
            }

        private fun declarations(device: InputDeviceInfo) =
            if (pad != null) declaredChips(device, pad.layout) else emptyList()

        private var declared = declarations(info)
        private var keyRevision = -1L
        private var snapshot: Buttons? = null
        private var sample = -1L
        private var axisValues = emptyList<Pair<AxisInfo, Float>>()

        fun buttons(): Buttons {
            snapshot?.let { if (keyRevision == keys.revision) return it }
            val view = keysView(keys, declared)
            val dpad = if (pad == null || view.pressedCodes.isEmpty()) emptySet() else {
                StandardButtons.DPAD.mapNotNullTo(LinkedHashSet()) { it.code.takeIf(view.pressedCodes::contains) }
            }
            val hasDpad = pad?.layout?.hat != null || declared.any { k -> StandardButtons.DPAD.any { it.code == k.code } }
            keyRevision = keys.revision
            return Buttons(view, dpad, hasDpad).also { snapshot = it }
        }

        // 无新采样时也要刷新频率和扳机状态，原始轴值这部分可以继续用。
        fun axes(tracker: GamepadTracker): List<Pair<AxisInfo, Float>> {
            if (sample != tracker.samples) {
                sample = tracker.samples
                axisValues = tracker.axes.map { it to tracker.value(it.axis) }
            }
            return axisValues
        }
    }

    private class Buttons(val view: KeysView, val dpad: Set<Int>, val hasDpad: Boolean)

    private class RestRun(val deviceId: Int, val startMillis: Long) {
        val left = ArrayList<StickPoint>()
        val right = ArrayList<StickPoint>()
        var leftHadData = false
        var rightHadData = false
    }

    private var devices: List<InputDeviceInfo> = emptyList()

    /** 系统的设备号 → 它属于哪台（那台显示用的设备号），见 [groupDevices]。 */
    private var owner: Map<Int, Int> = emptyMap()
    private val states = HashMap<Int, DeviceState>()
    private var selectedId: Int? = null
    private var manual = false
    private var restRun: RestRun? = null

    /** 重列过一次仍不在列表里的设备（媒体键、翻页笔这类），列表下次变化前不再为它们重列。 */
    private val unlisted = HashSet<Int>()

    val selected: Int? get() = selectedId
    val restMeasuring: Boolean get() = restRun != null

    /**
     * 选中的是手柄。只有手柄的界面状态不来事件也会变：上报频率停下后变成「—」、扳机停稳、一直没反应时的提示；
     * 键盘和没有设备时，两次事件之间 [snapshot] 一直一样。
     */
    val padSelected: Boolean get() = selectedState()?.pad != null

    fun setDevices(listed: List<InputDeviceInfo>, nowMillis: Long) {
        val groups = groupDevices(listed)
        val list = groups.map { it.info }
        owner = groups.flatMap { g -> g.ids.map { it to g.info.id } }.toMap()
        devices = list
        unlisted.clear()
        val ids = list.mapTo(HashSet()) { it.id }
        states.keys.retainAll(ids)
        for (info in list) {
            val existing = states[info.id]
            // 同一个 id 换了种类或轴（重新连接成别的模式）就当新设备
            if (existing == null || existing.info.kind != info.kind || existing.info.axes != info.axes) {
                if (restRun?.deviceId == info.id) restRun = null
                states[info.id] = DeviceState(info, nowMillis)
            } else {
                existing.info = info
            }
        }
        if (selectedId !in ids) {
            selectedId = defaultSelection()
            manual = false
        }
        restRun?.let { if (it.deviceId !in ids || states[it.deviceId]?.pad == null) restRun = null }
    }

    fun isListed(deviceId: Int): Boolean = deviceId in owner

    /** 这台设备的按键要不要触发重列：重列过一次还不在列表里的，到下次 [setDevices] 之前都不再重列。 */
    fun shouldRelist(deviceId: Int): Boolean = deviceId !in owner && deviceId !in unlisted

    /** 重列以后这台设备仍不在列表里：记下来，免得它的每个按键都重列一遍。 */
    fun markUnlisted(deviceId: Int) {
        if (deviceId !in owner) unlisted += deviceId
    }

    /** 手柄各轴的轴号（按采样数组的顺序）；不是列表里的手柄返回 null。 */
    fun axesOf(deviceId: Int): IntArray? = states[deviceId]?.pad?.axisIds

    /** 用户在设备列表里点了一台。 */
    fun select(deviceId: Int) {
        if (deviceId !in states) return
        manual = true
        switchTo(deviceId)
    }

    fun onKey(deviceId: Int, down: Boolean, code: Int, scanCode: Int, name: String) {
        val id = owner[deviceId] ?: return
        val s = states[id] ?: return
        s.events++
        if (down) {
            s.keys.down(code, scanCode, name)
            if (!manual) switchTo(id)
        } else {
            s.keys.up(code, scanCode)
        }
    }

    fun onMotionSample(deviceId: Int, timeMillis: Long, values: FloatArray) {
        val s = states[deviceId] ?: return
        val pad = s.pad ?: return
        s.events++
        pad.onSample(timeMillis, values)
        if (!manual && pad.isActive()) switchTo(deviceId)
    }

    /** 「清除轨迹」：选中手柄的两个摇杆。 */
    fun clearTrails() {
        selectedState()?.pad?.clearTrails()
    }

    /** 「清除按键记录」：选中设备的按键记录。 */
    fun clearKeys() {
        selectedState()?.keys?.clearHistory()
    }

    /** 开始测摇杆漂移。选中的不是有摇杆的手柄时什么也不做，返回 false。 */
    fun startRest(nowMillis: Long): Boolean {
        val id = selectedId ?: return false
        val pad = states[id]?.pad ?: return false
        if (!pad.layout.hasSticks) return false
        restRun = RestRun(id, nowMillis).apply {
            leftHadData = pad.left?.hasData == true
            rightHadData = pad.right?.hasData == true
        }
        return true
    }

    fun cancelRest() {
        restRun = null
    }

    /**
     * 每帧调一次：取两个摇杆的最近值。时间到了就算出结果、存到这台手柄上。
     * 返回还在不在测（测完、被作废都返回 false）。
     */
    fun restTick(nowMillis: Long): Boolean {
        val run = restRun ?: return false
        val s = states[run.deviceId]
        val pad = s?.pad
        if (pad == null) {
            restRun = null
            return false
        }
        pad.left?.let { run.left += it.point() }
        pad.right?.let { run.right += it.point() }
        if (nowMillis - run.startMillis < REST_MILLIS) return true
        fun stick(tracker: StickTracker?, axes: StickAxes?, samples: List<StickPoint>, hadData: Boolean): StickRest? {
            if (tracker == null || axes == null) return null
            val result = StickMath.rest(samples) ?: return null
            return StickRest(result, noData = !hadData && !tracker.hasData, flat = flatOf(pad, axes))
        }
        s.rest = RestOutcome(
            left = stick(pad.left, pad.layout.left, run.left, run.leftHadData),
            right = stick(pad.right, pad.layout.right, run.right, run.rightHadData),
        )
        restRun = null
        return false
    }

    /** 页面看不见了：松开事件可能丢，「按着」全部清空；正在测的摇杆漂移作废。 */
    fun pause() {
        for (s in states.values) {
            s.keys.clearPressed()
            s.pad?.resetHat()
        }
        restRun = null
    }

    fun snapshot(nowMillis: Long): InputTestUiState {
        val s = selectedState() ?: return InputTestUiState(devices = devices, selectedId = selectedId)
        val pad = s.pad
        val idle = when {
            pad == null || s.events > 0 -> IdleHint.NONE
            nowMillis - s.addedAtMillis >= SLOW_HINT_MILLIS -> IdleHint.SLOW
            else -> IdleHint.WAITING
        }
        val buttons = s.buttons()
        return InputTestUiState(
            devices = devices,
            selectedId = selectedId,
            pad = pad?.let { padView(it, s, buttons, nowMillis) },
            keys = buttons.view,
            idle = idle,
            restMeasuring = restRun?.let { it.deviceId == selectedId } == true,
        )
    }

    private fun selectedState(): DeviceState? = selectedId?.let { states[it] }

    private fun switchTo(deviceId: Int) {
        if (selectedId == deviceId) return
        selectedId = deviceId
        restRun = null
    }

    private fun defaultSelection(): Int? =
        (devices.firstOrNull { it.kind == DeviceKind.GAMEPAD } ?: devices.firstOrNull())?.id

    private fun padView(pad: GamepadTracker, state: DeviceState, buttons: Buttons, nowMillis: Long): PadView {
        fun stick(tracker: StickTracker?, axes: StickAxes?): StickView? {
            if (tracker == null || axes == null) return null
            return StickView(tracker.x, tracker.y, tracker.hasData, tracker.trail(), flatOf(pad, axes), tracker.roundness())
        }
        return PadView(
            layout = pad.layout,
            left = stick(pad.left, pad.layout.left),
            right = stick(pad.right, pad.layout.right),
            leftTrigger = pad.trigger(left = true, nowMillis),
            rightTrigger = pad.trigger(left = false, nowMillis),
            dpad = buttons.dpad,
            hasDpad = buttons.hasDpad,
            rateHz = pad.rateHz(nowMillis),
            axes = state.axes(pad),
            rest = state.rest,
        )
    }

    private fun flatOf(pad: GamepadTracker, axes: StickAxes): Float {
        val x = pad.axes.firstOrNull { it.axis == axes.x }?.flat ?: 0f
        val y = pad.axes.firstOrNull { it.axis == axes.y }?.flat ?: 0f
        return max(x, y)
    }

    companion object {
        /** 摇杆漂移取多长时间的平均。 */
        const val REST_MILLIS = 2_000L

        /** 连上以后这么久还没有任何事件，提示换模式或重连。 */
        const val SLOW_HINT_MILLIS = 10_000L

        /** 按键胶囊最多几个。 */
        const val MAX_CHIPS = KeyTracker.MAX_SEEN

        /** 手柄先列的键：设备声明有的标准键；声明里没有方向键、但有方向键轴时补上四个方向。 */
        fun declaredChips(info: InputDeviceInfo, layout: GamepadLayout): List<KeyRef> {
            val declared = info.declaredKeys
            if (layout.hat == null) return declared
            val codes = declared.mapTo(HashSet()) { it.code }
            return declared + StandardButtons.DPAD.filter { it.code !in codes }
        }

        private fun codes(keys: Collection<KeyRecord>): Set<Int> =
            keys.mapNotNullTo(HashSet()) { k -> k.code.takeIf { it != KeyEvent.KEYCODE_UNKNOWN } }

        /** 胶囊：先是 [declared]（没按过也列），再接上声明之外按到过的键，最多 [MAX_CHIPS] 个。 */
        fun keysView(keys: KeyTracker, declared: List<KeyRef>): KeysView {
            val declaredCodes = declared.mapTo(HashSet()) { it.code }
            val seenCodes = codes(keys.seen)
            val pressedCodes = codes(keys.pressed)
            val chips = ArrayList<KeyChip>(minOf(MAX_CHIPS, max(declared.size, keys.seen.size)))
            var declaredSeen = 0
            for (k in declared) {
                val seen = if (k.code == KeyEvent.KEYCODE_UNKNOWN) keys.wasSeen(k.code) else k.code in seenCodes
                if (seen) declaredSeen++
                val state = when {
                    k.code in pressedCodes || (k.code == KeyEvent.KEYCODE_UNKNOWN && keys.isPressed(k.code)) -> ChipState.PRESSED
                    seen -> ChipState.SEEN
                    else -> ChipState.IDLE
                }
                chips += KeyChip(k.name, 0, state)
            }
            val pressed = keys.pressed.toSet()
            for (k in keys.seen) {
                if (chips.size >= MAX_CHIPS) break
                if (k.code in declaredCodes) continue
                chips += KeyChip(k.name, k.scanCode, if (k in pressed) ChipState.PRESSED else ChipState.SEEN)
            }
            return KeysView(
                chips = chips,
                declaredSeen = declaredSeen,
                declaredTotal = declared.size,
                pressedCount = keys.pressed.size,
                maxSimultaneous = keys.maxSimultaneous,
                seenCount = keys.seen.size,
                log = keys.log,
                recent = keys.recent.map { KeyChip(it.name, it.scanCode, if (it in pressed) ChipState.PRESSED else ChipState.SEEN) },
                pressedCodes = pressedCodes,
                seenCodes = seenCodes,
            )
        }
    }
}
