package dev.toolbox.ui.haptics

/**
 * 触感的种类，按**含义**分，不按系统常量分。宁少勿多：新地方先看能不能归进已有的一种。
 * 对应的系统触感见 [platformType]（`ui/haptics/Haptics.kt`）。
 *
 * @property minIntervalNanos 同一种触感两次之间至少隔多久，更密的被压掉（[HapticResult.THROTTLED]）。
 *   只有一下一下连着来的 [STEP]、[KNOCK] 需要；「到位」的间隔另由 [ArrivalDetector] 管。
 */
enum class HapticKind(val minIntervalNanos: Long = 0L) {
    /** 选中项变了：分段切换、选项组、色块、底部页签。点已选中的不出。 */
    SELECTION,

    /** 开关打开了：闪光开始、开始发声。 */
    TOGGLE_ON,

    /** 开关关上了。 */
    TOGGLE_OFF,

    /** 确认：录制开始、录制保存、记录保存到文件、删除了记录。 */
    CONFIRM,

    /** 拒绝：做不了、到了上限、数据源断了、出错。 */
    REJECT,

    /** 到位：读数走到了一个有意义的位置（水平仪调平、指南针指北）。 */
    ARRIVE,

    /** 步进：步进器每走一格。长按连发时最密 50 ms 一下。 */
    STEP(minIntervalNanos = 50_000_000L),

    /** 磕碰：摇骰子时骰子撞到盒壁，轻的一下。跟着手的动作来，一下一下分得开。 */
    KNOCK(minIntervalNanos = 60_000_000L),

    /** 磕碰，重的一下。 */
    KNOCK_HARD(minIntervalNanos = 60_000_000L),
}

/** 一次触感请求的结果，写进调试日志。 */
enum class HapticResult {
    PERFORMED,

    /** 有页面声明了「现在不要触感」（[ToolboxHaptics.isQuiet]），例如敏感工具正在录制。 */
    QUIET,

    /** 离上一次同种触感太近（[HapticKind.minIntervalNanos]）。 */
    THROTTLED,
}

/**
 * 触感的统一入口，由 [dev.toolbox.ui.theme.ToolboxTheme] 通过 [LocalToolboxHaptics] 提供。
 * 组件和页面只调 [perform]，不直接碰 `HapticFeedback` / `View.performHapticFeedback`。
 *
 * - **安静**：[quiet] 登记一个「现在不要触感」的理由（页面里用 [QuietHaptics]），登记着的时候所有触感都被压掉。
 *   敏感工具（数据来自加速度计、陀螺仪、磁力计、麦克风）录制期间由录制按钮登记（见 [RecordingHaptics]）。
 * - **间隔**：同一种触感太密时压掉（[HapticKind.minIntervalNanos]）。
 * - **日志**：[log] 不为 null 时（debug 包）每次请求打一行：哪一种、哪里来的、结果。
 *
 * 纯 Kotlin，不碰 Android 类：真正发出触感的是 [sink]，预览和单元测试里是空的。只在主线程上调。
 *
 * @param sink 真正发出触感。系统关了触感、设备没有马达时系统自己什么都不做，这里不用管。
 * @param log 调试日志；release 包为 null。
 * @param clock 单调时钟（纳秒）。
 */
class ToolboxHaptics(
    private val sink: (HapticKind) -> Unit,
    private val log: ((String) -> Unit)? = null,
    private val clock: () -> Long = System::nanoTime,
) {
    private val quietReasons = LinkedHashMap<Any, String>()
    private val lastPerformed = LongArray(HapticKind.entries.size)
    private val performedOnce = BooleanArray(HapticKind.entries.size)

    /** 现在是不是有页面要求安静。 */
    val isQuiet: Boolean get() = quietReasons.isNotEmpty()

    /** 发出一种触感。[origin] 是调用的地方（组件名或「工具.事件」），只用于日志。 */
    fun perform(kind: HapticKind, origin: String): HapticResult {
        val now = clock()
        val i = kind.ordinal
        val result = when {
            isQuiet -> HapticResult.QUIET
            performedOnce[i] && now - lastPerformed[i] < kind.minIntervalNanos -> HapticResult.THROTTLED
            else -> HapticResult.PERFORMED
        }
        if (result == HapticResult.PERFORMED) {
            performedOnce[i] = true
            lastPerformed[i] = now
            sink(kind)
        }
        log?.invoke(describe(kind, origin, result))
        return result
    }

    /** 登记一个安静的理由，直到 [release] 同一个 [token]。 */
    fun quiet(token: Any, reason: String) {
        quietReasons[token] = reason
        log?.invoke("quiet on reason=$reason")
    }

    fun release(token: Any) {
        val reason = quietReasons.remove(token) ?: return
        log?.invoke("quiet off reason=$reason")
    }

    private fun describe(kind: HapticKind, origin: String, result: HapticResult): String = buildString {
        append("kind=").append(kind.name).append(" origin=").append(origin).append(" result=").append(result.name)
        if (result == HapticResult.QUIET) append(" by=").append(quietReasons.values.joinToString(","))
    }

    companion object {
        /** 什么都不做：[LocalToolboxHaptics] 的默认值、预览里用。 */
        fun silent(): ToolboxHaptics = ToolboxHaptics(sink = {})
    }
}
