package dev.toolbox.feature.altitude

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/** 圆点（现在）离右边多远。 */
internal val TerrainNowInset: Dp = 44.dp

/** 最下面一条实地有多高，时间写在上面。 */
internal val TerrainBaseHeight: Dp = 40.dp

/** 竖着至少看多大一段：静止时气压计的起伏不会被放大成高山。 */
private const val MIN_METERS = 12f
private const val MIN_HPA = 1.5f

/**
 * 高度的剖面：走过的高低画成一块地，圆点是现在。深色是记录下来的部分；还没有记录、记录断开的地方是浅色的平地或斜坡。
 * 圆点右边没有数据，按现在的高度铺平。
 *
 * 切换 [pressure]（看海拔还是看气压）、时间窗变长、高低范围变化时，形状平滑地变过去；平时跟着时间匀速往左走。
 */
@Composable
fun TerrainChart(snapshot: TrendSnapshot, window: TrendWindow, pressure: Boolean, description: String, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val profile = remember(snapshot) { TerrainProfile(snapshot) }
    val head = rememberHead(profile)
    val span = animateFloatAsState(window.millis.toFloat(), motion.layoutChange(1f), label = "terrain-window")
    val mix = animateFloatAsState(if (pressure) 1f else 0f, motion.layoutChange(), label = "terrain-mode")
    val mark = animateFloatAsState(if (profile.isEmpty) 0f else 1f, motion.control(), label = "terrain-mark")
    val meters = rememberRange(remember(profile, window) { profile.range(window.millis, pressure = false, MIN_METERS) })
    val hpa = rememberRange(remember(profile, window) { profile.range(window.millis, pressure = true, MIN_HPA) })
    val ground = remember { Path() }
    val land = remember { Path() }
    Canvas(modifier.semantics { contentDescription = description }) {
        val now = size.width - TerrainNowInset.toPx()
        val base = size.height - TerrainBaseHeight.toPx()
        // 圆点在最高处时也不出界
        val top = 14.dp.toPx()
        val bottom = base - 10.dp.toPx()
        val metersRange = meters()
        val hpaRange = hpa()
        fun y(m: Float, p: Float): Float {
            val f = metersRange.fraction(m) * (1 - mix.value) + hpaRange.fraction(p) * mix.value
            return bottom - (bottom - top) * f
        }

        val at = head.longValue
        val here = profile.valueAt(at, pressure = false)?.let { m -> y(m, profile.valueAt(at, pressure = true) ?: hpaRange.mid) }
            ?: ((top + bottom) / 2)
        ground.rewind()
        land.rewind()
        ground.moveTo(-1f, size.height)
        var started = false
        // 正在画的一段深色：从哪开始；上一个点
        var from = Float.NaN
        var lastX = 0f
        var lastY = 0f
        fun endLand(x: Float) {
            if (!from.isNaN()) {
                land.lineTo(x, base)
                land.close()
            }
            from = Float.NaN
        }
        fun point(x: Float, y: Float) {
            if (!started) {
                started = true
                ground.lineTo(-1f, y)
            }
            ground.lineTo(x, y)
            if (from.isNaN()) {
                from = x
                land.moveTo(x, base)
            }
            land.lineTo(x, y)
            lastX = x
            lastY = y
        }
        val perMilli = now / span.value
        for (i in 0 until profile.size) {
            val t = profile.millis(i)
            if (t >= at) break
            val m = profile.value(i, pressure = false)
            if (m.isNaN()) {
                endLand(lastX)
                continue
            }
            // 左边界外只留最近的一个点，线从屏幕外接进来
            if (i + 1 < profile.size && now - (at - profile.millis(i + 1)) * perMilli < 0f) continue
            val x = now - (at - t) * perMilli
            // 同一个像素里的点不重复画
            if (!from.isNaN() && x - lastX < 1f) continue
            point(x, y(m, profile.value(i, pressure = true)))
        }
        if (profile.isEmpty) {
            ground.lineTo(-1f, here)
        } else {
            point(now, here)
            // 圆点站在地上：脚下的地铺到右边，不在圆点那里切断
            land.lineTo(size.width + 1f, here)
            endLand(size.width + 1f)
        }
        ground.lineTo(size.width + 1f, here)
        ground.lineTo(size.width + 1f, size.height)
        ground.close()

        drawPath(ground, colors.inkFill.copy(alpha = 0.22f))
        drawPath(land, colors.inkFill)
        drawRect(colors.inkFill, Offset(0f, base - 0.5f), Size(size.width, size.height - base + 0.5f))
        val spot = Offset(now, here)
        drawCircle(colors.ink, 11.dp.toPx() * mark.value, spot)
        drawCircle(colors.card, 6.dp.toPx() * mark.value, spot)
    }
}

/**
 * 画到哪一刻。快照每秒来一份，直接用它的时间会一秒一跳；这里按真实的快慢走到最新的时间，最多晚一秒。
 */
@Composable
private fun rememberHead(profile: TerrainProfile): LongState {
    val head = remember { mutableLongStateOf(profile.lastMillis) }
    val reduced = ToolboxTheme.motion.reduced
    val last = profile.lastMillis
    LaunchedEffect(last, reduced) {
        val behind = last - head.longValue
        if (reduced || behind !in 0..MAX_BEHIND_MILLIS) {
            head.longValue = last
            return@LaunchedEffect
        }
        val start = head.longValue
        val first = withFrameNanos { it }
        while (head.longValue < last) {
            val now = withFrameNanos { it }
            head.longValue = minOf(last, start + (now - first) / 1_000_000)
        }
    }
    return head
}

/** 落后超过这么多（刚打开、从后台回来）就直接跳到最新。 */
private const val MAX_BEHIND_MILLIS = 3_000L

/** 高低范围的过渡；第一次有数据时直接就位。 */
@Composable
private fun rememberRange(target: TerrainRange?): () -> TerrainRange {
    val motion = ToolboxTheme.motion
    return key(target != null) {
        val shown = target ?: TerrainRange(0f, 1f)
        val mid = animateFloatAsState(shown.mid, motion.layoutChange(0.001f), label = "terrain-mid")
        val span = animateFloatAsState(shown.span, motion.layoutChange(0.001f), label = "terrain-span");
        { TerrainRange(mid.value, span.value) }
    }
}
