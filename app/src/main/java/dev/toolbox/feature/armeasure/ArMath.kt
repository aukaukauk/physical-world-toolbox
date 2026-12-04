package dev.toolbox.feature.armeasure

import kotlin.math.sqrt

/** 世界坐标里的一个点或向量（米）。ARCore 的世界坐标：Y 轴朝上（和重力相反），右手系。 */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    infix fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length(): Float = sqrt(this dot this)
    fun distanceTo(o: Vec3): Float = (this - o).length()
    val isFinite: Boolean get() = x.isFinite() && y.isFinite() && z.isFinite()
}

/** 屏幕（画面）坐标，像素，原点在左上角，y 向下。 */
data class ScreenPoint(val x: Float, val y: Float)

/**
 * 投影用的小矩阵函数。矩阵是 OpenGL / ARCore 的列主序 4×4（`m[col * 4 + row]`），
 * 和 `Camera.getViewMatrix` / `getProjectionMatrix` 给的一样。纯 Kotlin，单元测试里能直接用。
 */
object ArMath {

    /**
     * 裁掉离相机比这更近的部分（裁剪坐标的 w 就是到相机的前向距离，米）。
     * 在相机背后（w ≤ 0）的点除以 w 会翻到画面另一边，必须先裁掉。
     */
    const val MIN_CLIP_W = 0.01f

    /** a × b（列主序）。 */
    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        require(a.size >= 16 && b.size >= 16)
        val out = FloatArray(16)
        for (col in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) sum += a[k * 4 + row] * b[col * 4 + k]
                out[col * 4 + row] = sum
            }
        }
        return out
    }

    /** m × (x, y, z, 1)，返回齐次裁剪坐标 (x, y, z, w)。 */
    fun transform(m: FloatArray, p: Vec3): FloatArray {
        val out = FloatArray(4)
        for (row in 0 until 4) {
            out[row] = m[row] * p.x + m[4 + row] * p.y + m[8 + row] * p.z + m[12 + row]
        }
        return out
    }

    /**
     * 世界坐标 → 屏幕像素。[viewProj] = projection × view。
     * 点在相机背后或贴着镜头（w < [MIN_CLIP_W]）时返回 null。画面外的点照常返回（坐标可能超出 0..width）。
     */
    fun project(viewProj: FloatArray, p: Vec3, width: Float, height: Float): ScreenPoint? {
        if (!p.isFinite) return null
        val c = transform(viewProj, p)
        if (!(c[3] >= MIN_CLIP_W)) return null
        return toScreen(c, width, height)
    }

    /**
     * 线段 a–b 投影到屏幕。一端在相机背后时，先在裁剪空间里把线段截到 w = [MIN_CLIP_W] 处再投影，
     * 这样画出来的线是朝着画面边缘延伸出去，不会翻到对面。两端都在背后时返回 null。
     */
    fun projectSegment(viewProj: FloatArray, a: Vec3, b: Vec3, width: Float, height: Float): Pair<ScreenPoint, ScreenPoint>? {
        if (!a.isFinite || !b.isFinite) return null
        var ca = transform(viewProj, a)
        var cb = transform(viewProj, b)
        val inA = ca[3] >= MIN_CLIP_W
        val inB = cb[3] >= MIN_CLIP_W
        if (!inA && !inB) return null
        if (!inA) ca = clipToNear(ca, cb)
        if (!inB) cb = clipToNear(cb, ca)
        return toScreen(ca, width, height) to toScreen(cb, width, height)
    }

    /**
     * 相机是不是在平面「正面」一侧：命中点 [hit]、平面法线 [normal]（命中位姿的 +Y 轴）。
     * ARCore 的示例也这样过滤：从平面背面打过去的命中（隔着地板看到的下一层）不要。
     */
    fun isCameraInFront(hit: Vec3, normal: Vec3, camera: Vec3): Boolean = ((camera - hit) dot normal) > 0f

    /** 把在背后的端点 [behind] 沿线段移到 w = MIN_CLIP_W 处。[front] 的 w ≥ MIN_CLIP_W。 */
    private fun clipToNear(behind: FloatArray, front: FloatArray): FloatArray {
        val t = (MIN_CLIP_W - behind[3]) / (front[3] - behind[3])
        return FloatArray(4) { i -> behind[i] + (front[i] - behind[i]) * t }
    }

    private fun toScreen(c: FloatArray, width: Float, height: Float): ScreenPoint {
        val ndcX = c[0] / c[3]
        val ndcY = c[1] / c[3]
        return ScreenPoint((ndcX + 1f) * 0.5f * width, (1f - ndcY) * 0.5f * height)
    }
}
