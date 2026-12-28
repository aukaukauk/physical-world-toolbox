package dev.toolbox.feature.irshutter

import dev.toolbox.core.ir.IrPattern
import dev.toolbox.feature.irremote.SendBlock
import dev.toolbox.feature.irremote.planSend
import dev.toolbox.feature.irremote.snapCarrier
import dev.toolbox.feature.irremote.tickUntil

// ── 间隔拍摄的档位 ──

/** 间隔的档位（秒）。 */
val INTERVAL_LADDER_SECONDS: List<Int> = listOf(1, 2, 3, 4, 5, 6, 8, 10, 15, 20, 30, 45, 60, 90, 120, 180, 300, 600)

/** 张数的档位；null 是不限（拍到 [MAX_SHOTS] 自动停）。 */
val SHOTS_LADDER: List<Int?> = listOf(5, 10, 20, 30, 50, 100, 150, 200, 300, 500, 999, null)

val DEFAULT_INTERVAL_INDEX: Int = INTERVAL_LADDER_SECONDS.indexOf(5)
val DEFAULT_SHOTS_INDEX: Int = SHOTS_LADDER.indexOf(30)

/** 「不限」时最多拍这么多张就停，免得忘了关。 */
const val MAX_SHOTS = 9_999

// ── 能不能发 ──

/**
 * 载波差得比 2% 远时，还肯挪到最近频点去发的上限。相机的接收头多是 38 kHz 左右的通带，
 * 偏 10% 上下多半还能收到，只是要离得更近；20% 这个界线是工程判断，没有实测，所以降级时页面一定要说明。
 */
const val DEGRADED_CARRIER_TOLERANCE = 0.20

/**
 * 准备发的快门码。[snappedFromHz] 不为 null 时载波挪过（原来的载波）；[degraded] 表示挪得超过了
 * 红外遥控页静默挪动的 2%，接收灵敏度会下降。微秒时长不变，只换载波。
 */
data class ShutterPlan(val pattern: IrPattern, val snappedFromHz: Int? = null, val degraded: Boolean = false)

/**
 * 判断快门码能不能在本机发。先照红外遥控页的规则（差 2% 以内挪到公布的频点）；
 * 只因载波不在频段里发不了时，再在 [DEGRADED_CARRIER_TOLERANCE] 以内找最近的频点降级发。
 */
fun planShutter(pattern: IrPattern, hasEmitter: Boolean, ranges: List<IntRange>): Pair<ShutterPlan?, SendBlock?> {
    val (plan, block) = planSend(pattern, hasEmitter, ranges)
    if (plan != null) return ShutterPlan(plan.pattern, plan.snappedFromHz) to null
    if (block !is SendBlock.CarrierOutOfRange) return null to block
    val nearest = snapCarrier(pattern.carrierHz, ranges, DEGRADED_CARRIER_TOLERANCE) ?: return null to block
    return ShutterPlan(pattern.copy(carrierHz = nearest), snappedFromHz = pattern.carrierHz, degraded = true) to null
}

// ── 间隔拍摄的时序 ──

/**
 * 离下一张还有 [remainingMillis] 时，这一段间隔走完了几成：0 是刚拍完，1 是该拍下一张。
 * 拍慢了、剩下的比整段间隔还长时按 0 算。
 */
fun intervalProgress(remainingMillis: Float, intervalMillis: Long): Float =
    if (intervalMillis <= 0) 1f else (1f - remainingMillis / intervalMillis).coerceIn(0f, 1f)

/**
 * 快门外圈每隔多少毫秒重画一次；0 是每一帧都画。间隔几秒时圈走得快，要逐帧画才匀；间隔几分钟时一帧挪不到四分之一个像素，
 * 等它挪够 [stepPx] 再画，看不出差别，屏幕开着拍一两个小时也不用一直画。
 *
 * @param lengthPx 走满一圈多长，像素。
 */
fun ringStepMillis(intervalMillis: Long, lengthPx: Float, stepPx: Float = 0.25f): Long {
    if (lengthPx <= 0f) return 0
    val step = (intervalMillis * stepPx / lengthPx).toLong()
    // 比 60 Hz 的一帧还短，等不等都是下一帧画
    return if (step > 16) step else 0
}

/**
 * 间隔拍摄：先拍第一张，之后每张排在上一张的预定时刻 + [intervalMillis]，正常时不累积误差。
 * 落后了（发射卡住、间隔比发射还短）就立即拍一张，并从这一刻重新排，不连拍补数。
 * [shots] 为 null 时拍到 [MAX_SHOTS] 张。每次等待里 [onTick] 先报一次剩余毫秒，之后每整秒报一次，最后报 0。
 * 时间由调用方给，测试里用虚拟时间。
 *
 * @return 拍了几张。[shoot] 抛的异常原样抛出。
 */
suspend fun runIntervals(
    intervalMillis: Long,
    shots: Int?,
    nowMillis: () -> Long,
    shoot: suspend () -> Unit,
    onShot: (taken: Int) -> Unit,
    onTick: (remainingMillis: Long) -> Unit,
): Int {
    val limit = shots ?: MAX_SHOTS
    var due = nowMillis()
    var taken = 0
    while (true) {
        shoot()
        taken++
        onShot(taken)
        if (taken >= limit) return taken
        due = maxOf(due + intervalMillis, nowMillis())
        tickUntil(due, nowMillis, onTick)
    }
}
