package dev.toolbox.core.source

/** 希望屏幕跑的刷新率：120 Hz。185 Hz 之类更高的档位不要（多耗电，界面也用不上）。 */
const val PREFERRED_DISPLAY_HZ: Int = 120

/** 屏幕的一个显示模式，只留选模式要用的几项（`android.view.Display.Mode` 在单元测试里造不出来）。 */
data class DisplayModeInfo(val id: Int, val width: Int, val height: Int, val refreshHz: Float)

/** 刷新率比较的容差：系统报的 120 Hz 可能是 119.98 或 120.00001。 */
private const val HZ_TOLERANCE = 0.5f

/**
 * 选要向系统申请的显示模式；不用申请时返回 null。
 *
 * - 当前模式已经不低于 [capHz]：不申请，交给系统（例如澎湃 OS 前台本来就跑 120 Hz）。
 * - 否则在和当前模式同分辨率的模式里，挑不超过 [capHz] 的最高刷新率；比当前高才申请。
 *   只看同分辨率，免得为了刷新率把分辨率也换掉（换分辨率会重建界面，也不是用户选的）。
 */
fun choosePreferredDisplayMode(
    supported: List<DisplayModeInfo>,
    current: DisplayModeInfo,
    capHz: Int = PREFERRED_DISPLAY_HZ,
): DisplayModeInfo? {
    if (current.refreshHz >= capHz - HZ_TOLERANCE) return null
    val best = supported
        .filter { it.width == current.width && it.height == current.height && it.refreshHz <= capHz + HZ_TOLERANCE }
        .maxByOrNull { it.refreshHz }
        ?: return null
    return best.takeIf { it.refreshHz > current.refreshHz + HZ_TOLERANCE }
}
