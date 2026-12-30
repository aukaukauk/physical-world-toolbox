package dev.toolbox.feature.actimer

/**
 * 最近几秒的声音，画成一排竖条：一条是 [SoundTrackRecorder.BAR_SECONDS] 里最响的那 1 ms，最后一条还在录。不可变。
 *
 * @property levels 每条比当时的环境声高多少（dB）；没有读数（还没听够环境声、数字静音）为 NaN。
 * @property timed 这一条在不在计时里（从第一声到第二声）。
 * @property filled 最后一条录了几成，0..1。画的时候按它一点点往左移。
 */
class SoundTrack(val levels: FloatArray, val timed: BooleanArray, val filled: Float) {
    companion object {
        val EMPTY = SoundTrack(
            FloatArray(SoundTrackRecorder.BARS) { Float.NaN },
            BooleanArray(SoundTrackRecorder.BARS),
            1f,
        )
    }
}

/**
 * 一帧帧地攒出 [SoundTrack]。停下再开始时接着往后画，不清空：画面上不跳。
 * 有状态，只在处理麦克风的那个线程上用。
 */
class SoundTrackRecorder {
    private val levels = FloatArray(BARS) { Float.NaN }
    private val timed = BooleanArray(BARS)
    private var filled = BAR_SECONDS

    /** 加一帧：长 [seconds]，最响处比环境声高 [levelDb]，[timing] 是这一帧里有没有在计时。一帧整个算进它开始时的那一条。 */
    fun add(seconds: Double, levelDb: Float?, timing: Boolean): SoundTrack {
        val last = BARS - 1
        // 留一点余量：一条正好是整数帧时，加起来的舍入误差不该让它多装一帧
        if (filled > BAR_SECONDS - seconds / 2) {
            levels.copyInto(levels, 0, 1)
            timed.copyInto(timed, 0, 1)
            levels[last] = Float.NaN
            timed[last] = false
            filled = 0.0
        }
        filled += seconds
        if (levelDb != null && !(levels[last] >= levelDb)) levels[last] = levelDb
        if (timing) timed[last] = true
        return SoundTrack(levels.copyOf(), timed.copyOf(), (filled / BAR_SECONDS).toFloat().coerceIn(0f, 1f))
    }

    companion object {
        const val BAR_SECONDS = 0.08

        /** 看得见 48 条，左边多留一条正在移出去的。 */
        const val BARS = 49
    }
}
