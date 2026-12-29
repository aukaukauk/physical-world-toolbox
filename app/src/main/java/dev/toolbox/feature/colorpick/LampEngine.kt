package dev.toolbox.feature.colorpick

import kotlin.math.abs

/** 测量走到哪一步。 */
internal enum class LampStep {
    /** 屏幕刚调亮，等亮度爬升完。 */
    WARMUP,

    /** 空着黑一下，量出屏幕这次有多亮。 */
    GAUGE,

    /** 量亮度时屏幕上盖着东西：等它拿开，再量一次。 */
    CLEAR,

    /** 校准「空着」：黑、红、绿、蓝、白各亮一下。 */
    CALIBRATE_BARE,

    /** 等白纸贴上来。 */
    WAIT_PAPER,

    /** 校准「白纸」。 */
    CALIBRATE_PAPER,

    /** 等东西贴上来。 */
    READY,

    /** 暗一下再亮回来，量东西的颜色。 */
    FLASH,

    /** 颜色出来了，正铺满屏幕；等东西拿开。 */
    SHOW,

    /** 东西拿开了，颜色先不收：摄像头周围亮一下白光，看亮度和量的时候还一不一样。 */
    CHECK,

    /** 看结果，灯不用亮，传感器也关着。 */
    REST,
}

/**
 * 贴屏取色的流程，纯计算：喂给它读数和时间，它决定屏幕该亮什么（[lamp]）、走到哪一步（[step]）。
 *
 * 屏幕平时亮白光，东西贴上来读数会变；变了又稳住，就把传感器上面那一圈暗一下（量房间的光），再亮回来量一次白光，相减算颜色。
 * 不能用暗之前的白光：距离传感器隔着几厘米就报有东西，那时可能还没贴上，白光里混着房间的光，相减以后剩一层军绿。
 * 系统会在中途自己调屏幕亮度（东西盖住传感器久了也会）。亮度错一点，颜色就偏很多：屏幕暗了一成，棕黄色会算成军绿。
 * 东西贴着时看不出亮度变没变，所以只在空着时量：测下一个之前重新量，等东西的时候发现变了也重新量；
 * 东西拿开后再核对一次，变了的话刚才的颜色不算（[shifted]）。
 *
 * 传感器的读数每 0.3 秒左右才送来一批，所以都按读数自己的时间归到哪一种灯光，不按送到的时间。
 *
 * 时间都是毫秒，和读数的 [LightSample.atMillis] 同一个钟。不是线程安全的，只在一个线程上用。
 */
internal class LampEngine(calibration: LampCalibration?) {
    var calibration: LampCalibration? = calibration
        private set
    var step = LampStep.REST
        private set
    var lamp = Lamp.WHITE
        private set

    /** 只暗一小圈时传感器没反应：它不在摄像头附近，改成整屏一起变。 */
    var wide = false
        private set

    /** 刚才贴得不够紧，或者没看出有东西。 */
    var loose = false
        private set

    /** 刚才测的时候屏幕亮度变了，那个颜色作废，要再测一次。 */
    var shifted = false
        private set

    /** 屏幕太暗，测不了。 */
    var dim = false
        private set

    /** 屏幕上的东西还没拿开（刚校准完白纸）。 */
    var occupied = false
        private set

    /** 最近一次的反射率（红、绿、蓝）和它是第几次；没测过是 null、0。 */
    var result: FloatArray? = null
        private set
    var shots = 0
        private set

    private val window = ArrayDeque<LightSample>()
    private var lampSince = 0L
    private var stepSince = 0L
    private var lastFlash = Long.MIN_VALUE / 2

    /** 现在的屏幕是校准时的几倍亮，四路各一个。换了页面、退过后台、每测完一个都要重新量。 */
    private var brightness: FloatArray? = null

    /** 屏幕一直亮着，量亮度之前不用等它爬升。 */
    private var quick = false

    /** 重新校准之前的那份，中途不做了还用它。 */
    private var previous: LampCalibration? = null

    /** 空着时：白屏的读数、黑屏的读数（房间的光）。 */
    private var bare: FloatArray? = null
    private var room: FloatArray? = null

    /** 上一次量亮度时，只有屏幕的光是多少。 */
    private var lampOnly: FloatArray? = null

    /** 黑一下以后发现不对的那个读数：读数没变就不再试，免得一直闪。 */
    private var rejected: FloatArray? = null
    private var white = FloatArray(CHANNELS)
    private var near = false

    /** 这一次测的时候距离传感器看到过东西。 */
    private var wasNear = false

    /** 这一次测之前的结果；这一次作废时退回去。 */
    private var kept: FloatArray? = null

    /** 有距离传感器，这次打开以后也报过了：这时 [near] 是 false 才真的说明没有东西。 */
    private var seesNear = false

    /** 距离传感器重新打开了、还没报过（[reopened]），最晚等到 [nearDue]。 */
    private var awaitsNear = false
    private var nearDue = 0L
    private var nearSince = 0L
    private val clear get() = seesNear && !near
    private var manual = false
    private var byHand = false
    private var bareRound: LampRound? = null
    private val primaries = mutableListOf<FloatArray>()
    private var held: FloatArray? = null

    /** 测的时候暗下去那一下的读数。 */
    private var under: FloatArray? = null

    /** 页面到前台：从头开始。正在看结果时不打断，只是下次测之前要重新量亮度。 */
    fun resume(now: Long) {
        brightness = null
        when {
            step == LampStep.SHOW || step == LampStep.CHECK -> enter(LampStep.REST, Lamp.WHITE, now)
            step != LampStep.REST || result == null -> warmUp(now)
        }
    }

    /** 从相机切过来，开始测：中间屏幕亮度变过，重新量。 */
    fun start(now: Long) {
        brightness = null
        warmUp(now)
    }

    /** 再测一个。上一个贴着的时候亮度可能变过，先重新量。 */
    fun again(now: Long) = warmUp(now, quick = brightness != null)

    /** 不测了，回去看上一个结果。没有结果时不管。重新校准到一半的，接着用旧的。 */
    fun rest(now: Long) {
        if (calibration == null) calibration = previous
        if (result != null) enter(LampStep.REST, Lamp.WHITE, now)
    }

    /** 重新校准。 */
    fun recalibrate(now: Long) {
        previous = calibration ?: previous
        brightness = null
        calibration = null
        warmUp(now)
    }

    /** 不等自动识别，现在就测（或者再量一次亮度）。 */
    fun measureNow(now: Long) {
        manual = true
        val level = steady(MIN_STEADY, MIN_STEADY_SPAN, LOOSE_TOLERANCE) ?: return
        manual = false
        when (step) {
            LampStep.READY -> flash(LampStep.FLASH, level, now, byHand = true)
            LampStep.CLEAR -> flash(LampStep.GAUGE, level, now, byHand = true)
            LampStep.WAIT_PAPER -> calibrate(LampStep.CALIBRATE_PAPER, level, now)
            else -> Unit
        }
    }

    /**
     * 传感器刚打开：看结果时、页面不在前台时都关着。关着的时候东西可能拿开了，也可能又放上来了，之前报的远近不算数。
     * 距离传感器一打开就会报一次现在的，没报之前不能当成没有东西。
     */
    fun reopened(now: Long) {
        // 从来没报过的当作没有这个传感器，不等；上次还没等到就又关掉的重新等
        if (seesNear || awaitsNear) {
            awaitsNear = true
            nearDue = now + NEAR_WAIT
        }
        seesNear = false
        near = false
    }

    /** 距离传感器：有没有东西挨着屏幕上沿。没有这个传感器就不调。 */
    fun onNear(value: Boolean, now: Long) {
        seesNear = true
        awaitsNear = false
        if (near == value) return
        near = value
        nearSince = now
        if (value) wasNear = true
        onTime(now)
    }

    /** 没有读数也要推进的：颜色铺满后、核对亮度时最多等多久。 */
    fun onTime(now: Long) {
        val spent = now - stepSince
        when {
            step == LampStep.SHOW && spent > SHOW_MAX -> enter(LampStep.REST, Lamp.WHITE, now)
            step == LampStep.SHOW && spent > SHOW_MIN && wasNear && !near -> check(now)
            step == LampStep.CHECK && spent > CHECK_MAX -> enter(LampStep.REST, Lamp.WHITE, now)
        }
    }

    fun onSample(sample: LightSample, now: Long) {
        // 换灯以后屏幕和传感器稳下来要一点时间；更早的读数还是上一种灯光的
        if (sample.atMillis < lampSince + SETTLE) return
        window += sample
        while (window.size > WINDOW) window.removeFirst()
        when (step) {
            LampStep.WARMUP -> onWarmUp(now)
            LampStep.GAUGE -> {
                // 打开以后第一个要知道有没有东西盖着的就是这一步：距离传感器还没报就先黑着等，等够了当作没有它
                if (now >= nearDue) awaitsNear = false
                if (!awaitsNear) blackLevel()?.let { onGauged(it, now) }
            }
            LampStep.FLASH -> onFlashing(now)
            LampStep.CALIBRATE_BARE, LampStep.CALIBRATE_PAPER -> onCalibrating(now)
            LampStep.CLEAR, LampStep.WAIT_PAPER, LampStep.READY -> onWatching(now)
            LampStep.SHOW -> onShowing(now)
            LampStep.CHECK -> onChecking(now)
            LampStep.REST -> Unit
        }
    }

    // ---- 每一步 ----

    private fun onWarmUp(now: Long) {
        val flat = (if (quick) steady(HOLD_COUNT, HOLD_SPAN, STEADY_TOLERANCE) else steady(WARM_COUNT, WARM_SPAN, WARM_TOLERANCE))
            ?: if (now - lampSince > WARM_MAX) steady(MIN_STEADY, MIN_STEADY_SPAN, LOOSE_TOLERANCE) else null
        flat ?: return
        if (calibration == null) calibrate(LampStep.CALIBRATE_BARE, flat, now) else flash(LampStep.GAUGE, flat, now)
    }

    private fun onGauged(black: FloatArray, now: Long) {
        if (missed(black)) return flash(LampStep.GAUGE, white, now)
        val lit = minus(white, black)
        dim = !near && calibration?.tooDim(lit) == true
        // 点了「拿开了」也算知道没有东西
        val ratio = if (dim) null else calibration?.brightness(lit, clear = clear || byHand)
        if (ratio == null) {
            rejected = white
            enter(LampStep.CLEAR, Lamp.WHITE, now)
        } else {
            gauged(ratio, black)
            watch(now)
        }
    }

    /** 空着时量过一次：[white] 是白光下的读数。 */
    private fun gauged(ratio: FloatArray, black: FloatArray) {
        brightness = ratio
        bare = white
        room = black
        lampOnly = minus(white, black)
    }

    private fun onCalibrating(now: Long) {
        if (window.size < CALIBRATE_COUNT) return
        val level = channelMedian(window.map { it.values })
        if (step == LampStep.CALIBRATE_BARE && primaries.isEmpty() && missed(level)) return calibrate(step, white, now)
        primaries += level
        val next = CALIBRATION_LAMPS.getOrNull(primaries.size)
        if (next != null) {
            light(next, now)
            return
        }
        val black = primaries[0]
        // 白光也用最后量的：开始时白纸可能还没贴稳
        white = primaries[4]
        val round = LampRound(minus(white, black), minus(primaries[1], black), minus(primaries[2], black), minus(primaries[3], black))
        if (step == LampStep.CALIBRATE_BARE) {
            bareRound = round
            gauged(SAME, black)
            enter(LampStep.WAIT_PAPER, Lamp.WHITE, now)
            return
        }
        val made = bareRound?.let { LampCalibration.of(it, round) }
        if (made == null) {
            rejected = white
            loose = true
            enter(LampStep.WAIT_PAPER, Lamp.WHITE, now)
        } else {
            calibration = made
            brightness = SAME
            watch(now)
            occupied = true
        }
    }

    private fun onWatching(now: Long) {
        val level = steady(HOLD_COUNT, HOLD_SPAN, STEADY_TOLERANCE) ?: return
        val rested = now - lastFlash > FLASH_GAP
        if (step == LampStep.CLEAR) {
            val moved = rejected?.let { differs(level, it) } ?: true
            if (manual || (moved && !near && rested)) {
                manual = false
                flash(LampStep.GAUGE, level, now)
            }
            return
        }
        val base = bare ?: return
        if (occupied) {
            // 盖着东西时的白屏读数就是 white：变了就是拿开了
            if (differs(level, white) && !near) warmUp(now, quick = true)
            return
        }
        val changed = differs(level, base)
        if (!near && !manual && rested && relit(level, changed)) {
            if (step == LampStep.WAIT_PAPER) calibrate(LampStep.CALIBRATE_BARE, level, now) else flash(LampStep.GAUGE, level, now)
            return
        }
        if (!changed && !near) {
            // 房间的光慢慢变，跟着走
            bare = FloatArray(CHANNELS) { base[it] + (level[it] - base[it]) * FOLLOW }
            rejected = null
        }
        val fresh = rejected?.let { differs(level, it) } ?: true
        // 有东西靠近、读数却没变：多半还没贴上，再等等；一直不变的是很黑的东西
        val pressed = changed || (near && now - nearSince > NEAR_ALONE)
        if (manual || (pressed && fresh && rested)) {
            val hand = manual
            manual = false
            if (step == LampStep.WAIT_PAPER) calibrate(LampStep.CALIBRATE_PAPER, level, now) else flash(LampStep.FLASH, level, now, hand)
        }
    }

    /**
     * 空着时屏幕自己变亮或变暗了。只看总量不够：房间很亮时，屏幕暗一成总量变不了多少。
     * 总量变得多时可能是东西贴上来了，东西只会让光变多，所以只认变暗；变亮的暗一下就知道（[onFlashed]）。
     */
    private fun relit(level: FloatArray, changed: Boolean): Boolean {
        val lamp = lampOnly ?: return false
        val dark = room ?: return false
        val flat = if (changed) level else steady(WARM_COUNT, WARM_SPAN, WARM_TOLERANCE) ?: return false
        val times = lampChange(flat, lamp, dark) ?: return false
        return times < 1 - RELIT || (!changed && times > 1 + RELIT)
    }

    private fun onFlashing(now: Long) {
        if (lamp == Lamp.BLACK) {
            under = blackLevel() ?: return
            return light(Lamp.WHITE, now)
        }
        val black = under ?: return
        val level = steady(MIN_STEADY, MIN_STEADY_SPAN, STEADY_TOLERANCE)
        // 一直不稳，或者暗的时候还没贴上、这会儿才贴上：重来，不用说什么
        if (level == null) {
            if (now - stepSince > FLASH_MAX) watch(now)
            return
        }
        val moved = differs(level, white)
        white = level
        onFlashed(black, moved, now)
    }

    /** [black]、[white] 都量好了。[moved]：暗的前后白光不一样，东西中途动过。 */
    private fun onFlashed(black: FloatArray, moved: Boolean, now: Long) {
        val k = brightness ?: return warmUp(now)
        val cal = calibration ?: return warmUp(now)
        val lit = minus(white, black)
        val c = cal.reflectance(FloatArray(CHANNELS) { lit[it] / k[it] })
        val roomLevel = room?.sum() ?: 0f
        // 空着时灯光有多强。屏幕其余地方一直亮着，暗下去的读数里也有它的一点点，按灯光的比例留余地
        val lamplight = (bare?.sum() ?: 0f) - roomLevel
        val lightRoom = roomLevel > lamplight * DARK_ROOM
        val covered = !lightRoom || black.sum() < roomLevel * COVERED + lamplight * GLOW
        // 没盖住，灯光却整个变了同样的倍数：没有东西，是屏幕亮度变了。
        // 房间太黑、看不出盖没盖住时，靠距离传感器；没有它就只认变暗（东西只会让光变多）
        val ratio = cal.brightness(lit, clear)
        if (ratio != null && !byHand && !near && (!covered || (!lightRoom && (seesNear || ratio.sum() < k.sum() * (1 - RELIT))))) {
            gauged(ratio, black)
            return watch(now)
        }
        val nothing = c.all { abs(it) < NOTHING }
        when {
            // 只是房间的光变了，或者手晃过去：什么都不说，接着等
            nothing && !byHand && !near && !(lightRoom && covered) -> {
                bare = white
                room = black
                watch(now)
            }
            !covered && moved -> watch(now)
            !covered -> {
                watch(now)
                rejected = white
                loose = true
            }
            else -> {
                kept = result
                result = c
                shots++
                rejected = null
                loose = false
                shifted = false
                enter(LampStep.SHOW, Lamp.WHITE, now)
            }
        }
    }

    private fun onShowing(now: Long) {
        if (now - stepSince < SHOW_MIN) {
            window.clear()
            return
        }
        val level = steady(MIN_STEADY, MIN_STEADY_SPAN, STEADY_TOLERANCE) ?: return
        val base = held
        if (base == null) held = level else if (differs(level, base)) check(now)
    }

    /** 东西拿开了。整屏当灯时核对要把颜色全盖掉，不值得，直接收。 */
    private fun check(now: Long) = enter(if (wide) LampStep.REST else LampStep.CHECK, Lamp.WHITE, now)

    /** 白光和量亮度时对得上就算过；对不上再暗一下问清楚，免得把房间的光变了当成屏幕变了。 */
    private fun onChecking(now: Long) {
        val lampLight = lampOnly
        val dark = room
        val k = brightness
        if (lampLight == null || dark == null || k == null) return enter(LampStep.REST, Lamp.WHITE, now)
        if (lamp == Lamp.WHITE) {
            val level = steady(MIN_STEADY, MIN_STEADY_SPAN, STEADY_TOLERANCE) ?: return
            val times = lampChange(level, lampLight, dark)
            if (times != null && abs(times - 1) < RELIT) return enter(LampStep.REST, Lamp.WHITE, now)
            white = level
            lastFlash = now
            return light(Lamp.BLACK, now)
        }
        val black = blackLevel() ?: return
        // 手还挡着，看不出来：不拦
        val ratio = calibration?.brightness(minus(white, black), clear) ?: return enter(LampStep.REST, Lamp.WHITE, now)
        val same = abs(ratio.sum() / k.sum() - 1) < RELIT
        gauged(ratio, black)
        if (same) return enter(LampStep.REST, Lamp.WHITE, now)
        result = kept
        watch(now)
        shifted = true
    }

    // ---- 小工具 ----

    private fun warmUp(now: Long, quick: Boolean = false) {
        this.quick = quick
        rejected = null
        loose = false
        occupied = false
        dim = false
        shifted = false
        manual = false
        enter(LampStep.WARMUP, Lamp.WHITE, now)
    }

    private fun watch(now: Long) {
        wasNear = near
        shifted = false
        occupied = false
        loose = false
        rejected = null
        enter(LampStep.READY, Lamp.WHITE, now)
    }

    /** 空着时暗下去，读数却没怎么变：这一圈不在传感器上面。改用整屏，返回 true 表示要重来。 */
    private fun missed(black: FloatArray): Boolean {
        if (wide || minus(white, black).sum() > white.sum() * SEEN) return false
        wide = true
        return true
    }

    private fun flash(next: LampStep, level: FloatArray, now: Long, byHand: Boolean = false) {
        white = level
        lastFlash = now
        this.byHand = byHand
        enter(next, Lamp.BLACK, now)
    }

    private fun calibrate(next: LampStep, level: FloatArray, now: Long) {
        white = level
        lastFlash = now
        loose = false
        primaries.clear()
        enter(next, CALIBRATION_LAMPS.first(), now)
    }

    private fun enter(next: LampStep, light: Lamp, now: Long) {
        step = next
        stepSince = now
        held = null
        under = null
        manual = false
        light(light, now)
    }

    private fun light(next: Lamp, now: Long) {
        lamp = next
        lampSince = now
        window.clear()
    }

    private fun blackLevel(): FloatArray? = if (window.size < BLACK_COUNT) null else channelMedian(window.map { it.values })

    /** 最后几条读数稳住了就返回它们的中位数：至少 [count] 条、跨 [span] 毫秒，总量上下差不超过 [tolerance]。 */
    private fun steady(count: Int, span: Long, tolerance: Float): FloatArray? {
        if (window.size < count) return null
        val end = window.last().atMillis
        var from = window.size - count
        while (from > 0 && end - window[from].atMillis < span) from--
        if (end - window[from].atMillis < span) return null
        val tail = window.subList(from, window.size).map { it.values }
        val sums = tail.map { it.sum() }
        if (sums.max() - sums.min() > sums.max() * tolerance) return null
        return channelMedian(tail)
    }

    private fun differs(a: FloatArray, b: FloatArray) = a.indices.any { abs(a[it] - b[it]) > b[it] * CHANGED }

    private companion object {
        /** 和校准时一样亮。 */
        val SAME = FloatArray(CHANNELS) { 1f }

        val CALIBRATION_LAMPS = listOf(Lamp.BLACK, Lamp.RED, Lamp.GREEN, Lamp.BLUE, Lamp.WHITE)

        /** 换灯以后多久的读数才算数：约 0.1 秒渐变到传感器那里，再加屏幕和传感器稳下来的时间。 */
        const val SETTLE = 340L
        const val WINDOW = 16

        /** 东西贴上来以后稳住这么久才测。 */
        const val HOLD_COUNT = 4
        const val HOLD_SPAN = 200L

        /** 只有距离传感器说有东西、光线没变时，等这么久再测。 */
        const val NEAR_ALONE = 900L

        /** 距离传感器打开以后零点几秒就会报，最多等这么久；再不报就当作没有它。 */
        const val NEAR_WAIT = 2_000L

        /** 测一次最多花多久。 */
        const val FLASH_MAX = 3_000L

        const val MIN_STEADY = 3
        const val MIN_STEADY_SPAN = 100L
        const val STEADY_TOLERANCE = 0.02f
        const val LOOSE_TOLERANCE = 0.05f

        /** 亮度爬升：半秒多不变才算完，最多等 [WARM_MAX]。 */
        const val WARM_COUNT = 6
        const val WARM_SPAN = 500L
        const val WARM_TOLERANCE = 0.01f
        const val WARM_MAX = 3_500L

        const val BLACK_COUNT = 2
        const val CALIBRATE_COUNT = 3

        /** 读数差这么多才算变了。 */
        const val CHANGED = 0.06f
        const val FOLLOW = 0.1f

        /** 屏幕亮度差这么多就重新量。 */
        const val RELIT = 0.04f

        /** 两次黑屏之间至少隔多久。 */
        const val FLASH_GAP = 1_200L

        /** 三个反射率都比这小，算没有东西。 */
        const val NOTHING = 0.06f

        /** 房间的光不到灯光的这么多时，暗下去的读数分不出盖没盖住；反正减掉它也差不了多少。 */
        const val DARK_ROOM = 0.03f

        /** 屏幕其余地方漏过来的光，最多占灯光的这么多（实测不到一半）。 */
        const val GLOW = 0.01f

        /** 空着时暗下去，读数至少要少这么多，才算这一圈盖着传感器。 */
        const val SEEN = 0.02f

        /** 盖住时暗下去的读数应该降到房间的光的这么多以下（实测盖严时不到一成）。 */
        const val COVERED = 0.2f

        /** 颜色铺满屏幕至少留多久、最多等多久。 */
        const val SHOW_MIN = 1_000L
        const val SHOW_MAX = 3_000L

        /** 核对亮度最多花多久。 */
        const val CHECK_MAX = 2_500L
    }
}
