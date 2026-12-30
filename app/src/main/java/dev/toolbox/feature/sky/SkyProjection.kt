package dev.toolbox.feature.sky

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.feature.gps.GlobePlace
import dev.toolbox.feature.gps.GlobeView
import kotlin.math.hypot

/**
 * 天空与地球之间过渡时，方向和球壳坐标由观测快照决定，屏幕位置才随帧变化。
 * 每帧每颗星只投影一次，连线、光晕和图标读同一结果。只在绘制线程上使用。
 */
internal class SkyProjection {
    private var source: List<Satellite>? = null
    private var origin: GlobePlace? = null
    private val vector = FloatArray(3)
    private var flat = FloatArray(0)
    private var shell = FloatArray(0)
    private var screen = FloatArray(0)

    fun at(i: Int): Offset = Offset(screen[i * 3], screen[i * 3 + 1])
    fun seen(i: Int): Float = screen[i * 3 + 2]

    fun project(
        satellites: List<Satellite>,
        place: GlobePlace?,
        view: GlobeView,
        center: Offset,
        radius: Float,
        progress: Float,
    ) {
        // sorted 是从不可变快照筛选、排序所得的新列表；新观测一定会使旧坐标失效。
        if (source !== satellites) {
            source = satellites
            origin = null
            if (shell.size < satellites.size * 3) {
                flat = FloatArray(satellites.size * 2)
                shell = FloatArray(satellites.size * 3)
                screen = FloatArray(satellites.size * 3)
            }
            for (i in satellites.indices) {
                val sat = satellites[i]
                val (x, y) = SkyMath.polar(sat.azimuthDegrees, sat.elevationDegrees)
                flat[2 * i] = x
                flat[2 * i + 1] = y
            }
        }
        if (progress != 0f && place != null && origin != place) {
            for (i in satellites.indices) {
                val sat = satellites[i]
                SkyMath.onShell(place.latitude, place.longitude, sat.azimuthDegrees, sat.elevationDegrees, SHELL, vector)
                vector.copyInto(shell, i * 3)
            }
            origin = place
        }
        for (i in satellites.indices) {
            val j = i * 3
            val x = center.x + flat[i * 2] * radius
            val y = center.y + flat[i * 2 + 1] * radius
            if (progress == 0f || place == null) {
                screen[j] = x
                screen[j + 1] = y
                screen[j + 2] = 1f
            } else {
                val vx = shell[j]
                val vy = shell[j + 1]
                val vz = shell[j + 2]
                val gx = view.x(vx, vy)
                val gy = view.y(vx, vy, vz)
                val hidden = if (view.depth(vx, vy, vz) < 0f) ((1.04f - hypot(gx, gy)) / 0.06f).coerceIn(0f, 1f) else 0f
                val at = lerp(Offset(x, y), Offset(center.x + gx * radius, center.y + gy * radius), progress)
                screen[j] = at.x
                screen[j + 1] = at.y
                screen[j + 2] = 1f - hidden * progress
            }
        }
    }

    private companion object {
        /** 卫星那层球壳的半径，地球半径是 1。真实的约 4.2，压缩过才放得下。 */
        const val SHELL = 1.6f
    }
}
