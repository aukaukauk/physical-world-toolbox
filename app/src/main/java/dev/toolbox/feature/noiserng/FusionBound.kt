package dev.toolbox.feature.noiserng

/** 对手猜中结果的概率上界是哪一条，截获推演用。 */
enum class FusionBound {
    /** 系统随机数没被截获：`1/N + 2⁻²⁵⁶`，不用看传感器（`steer_bound_of_system_random`，c = 1）。 */
    SYSTEM,

    /** 系统随机数没了，还剩可信的传感器数据：`1/N + 2⁻⁶⁴ + 2⁻²⁵⁶`（`public_seed_guess`）。 */
    SENSORS,

    /** 两道保险都没了。 */
    NONE,
    ;

    companion object {
        /** @param trusted 这次结果里通过检测的源；[captured] 是假定被截获的源，[systemCaptured] 是系统随机数也被截获。 */
        fun of(trusted: Set<NoiseSource>, captured: Set<NoiseSource>, systemCaptured: Boolean): FusionBound = when {
            !systemCaptured -> SYSTEM
            trusted.any { it !in captured } -> SENSORS
            else -> NONE
        }
    }
}
