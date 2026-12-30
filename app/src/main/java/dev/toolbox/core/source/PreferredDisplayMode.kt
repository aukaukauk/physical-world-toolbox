package dev.toolbox.core.source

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

/** 动画要用的刷新率：[rates] 里不超过 [capHz] 的最高一档。只有一档、没得选时返回 null。 */
fun boostRefreshRate(rates: List<Float>, capHz: Int = PREFERRED_DISPLAY_HZ): Float? {
    val best = rates.filter { it <= capHz + HZ_TOLERANCE }.maxOrNull() ?: return null
    return best.takeIf { rates.any { it < best - HZ_TOLERANCE } }
}
