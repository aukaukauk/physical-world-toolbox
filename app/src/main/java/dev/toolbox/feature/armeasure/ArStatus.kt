package dev.toolbox.feature.armeasure

/**
 * 页面状态里和 ARCore 有关的纯数据（不引用 ARCore 的类，预览和单元测试里能直接构造）。
 */

/** 本机能不能用 ARCore（`ArCoreApk.checkAvailability` 加上安装流程）。 */
sealed interface ArAvailability {
    /** 正在问系统（第一次可能要几百毫秒）。 */
    data object Checking : ArAvailability

    /** 本机不在 ARCore 支持列表里。 */
    data object Unsupported : ArAvailability

    /** 支持，但没装「Google Play Services for AR」，或版本太旧（[update]）。等用户点按钮再去装。 */
    data class NeedsInstall(val update: Boolean) : ArAvailability

    /** 已经跳去安装，等用户回来。 */
    data object Installing : ArAvailability

    /** 用户在安装提示里选了不装。 */
    data object Declined : ArAvailability

    /** 查不出来（没联网、Play 商店不可用等）。 */
    data object Unknown : ArAvailability

    /** 可以用。 */
    data object Ready : ArAvailability
}

/** AR 会话的状态。 */
sealed interface ArSessionStatus {
    data object Idle : ArSessionStatus
    data object Starting : ArSessionStatus
    data object Running : ArSessionStatus
    data class Failed(val reason: ArSessionFailure) : ArSessionStatus
}

enum class ArSessionFailure {
    /** 摄像头被占用（别的应用，或刚离开的相机工具还没放开），重试了几次还是打不开。 */
    CAMERA_IN_USE,

    /** ARCore 说这台机器或这个系统版本不兼容。 */
    NOT_COMPATIBLE,

    /** 其他错误。 */
    ERROR,
}

/** 相机的跟踪状态（对应 ARCore 的 TrackingState）。 */
enum class ArTracking { TRACKING, PAUSED, STOPPED }

/** 跟踪暂停的原因（对应 ARCore 的 TrackingFailureReason）。 */
enum class ArFailure { NONE, BAD_STATE, INSUFFICIENT_LIGHT, EXCESSIVE_MOTION, INSUFFICIENT_FEATURES, CAMERA_UNAVAILABLE }

/** 准星命中的是什么。 */
enum class HitSurface {
    /** 水平面（地面、桌面，也包括朝下的天花板）。 */
    HORIZONTAL,

    /** 竖直面（墙）。 */
    VERTICAL,

    /** 深度图上的点（没有识别成平面，靠深度估计）。 */
    DEPTH,
}

/** 准星此刻对准的点。 */
data class CrosshairHit(val position: Vec3, val surface: HitSurface, val distance: Float)

/**
 * GL 线程每帧发给界面的一份快照。
 *
 * @property viewProj projection × view（列主序），把世界坐标投到 [width] × [height] 的画面上。
 * @property points 已放下的点（锚点此刻的世界坐标），按放置顺序。
 */
class ArFrameSnapshot(
    val timestampNanos: Long,
    val tracking: ArTracking,
    val failure: ArFailure,
    val planesDetected: Boolean,
    val viewProj: FloatArray,
    val width: Int,
    val height: Int,
    val points: List<Vec3>,
    val hit: CrosshairHit?,
)

/** 取景框下方的引导文字。 */
enum class ArGuide {
    /** 刚开始，还没有画面或还在初始化。 */
    STARTING,

    /** 还没识别出平面：慢慢移动手机，对着有纹理的平面。 */
    SEARCHING_PLANES,

    /** 有平面了，但准星没对准平面（或深度点）。 */
    NO_HIT,

    /** 对准起点。 */
    AIM_FIRST,

    /** 对准下一个点。 */
    AIM_NEXT,

    /** 点数到上限了。 */
    MAX_POINTS,

    LOW_LIGHT,
    TOO_FAST,
    FEW_FEATURES,
    CAMERA_UNAVAILABLE,

    /** 跟踪丢了，原因不明。 */
    LOST,
}

object ArGuides {
    /** 最多放几个点（锚点多了 ARCore 每帧都要更新，也没必要）。 */
    const val MAX_POINTS = 20

    /** 选引导文字。[snapshot] 为 null 表示还没有第一帧。 */
    fun select(snapshot: ArFrameSnapshot?, pointCount: Int = snapshot?.points?.size ?: 0): ArGuide {
        if (snapshot == null) return ArGuide.STARTING
        return when (snapshot.tracking) {
            ArTracking.STOPPED -> ArGuide.LOST
            ArTracking.PAUSED -> when (snapshot.failure) {
                ArFailure.INSUFFICIENT_LIGHT -> ArGuide.LOW_LIGHT
                ArFailure.EXCESSIVE_MOTION -> ArGuide.TOO_FAST
                ArFailure.INSUFFICIENT_FEATURES -> ArGuide.FEW_FEATURES
                ArFailure.CAMERA_UNAVAILABLE -> ArGuide.CAMERA_UNAVAILABLE
                ArFailure.BAD_STATE -> ArGuide.LOST
                // 刚启动时就是「暂停、没有原因」，这时让人慢慢移动手机
                ArFailure.NONE -> if (snapshot.planesDetected || pointCount > 0) ArGuide.LOST else ArGuide.SEARCHING_PLANES
            }
            ArTracking.TRACKING -> when {
                pointCount >= MAX_POINTS -> ArGuide.MAX_POINTS
                snapshot.hit == null && !snapshot.planesDetected -> ArGuide.SEARCHING_PLANES
                snapshot.hit == null -> ArGuide.NO_HIT
                pointCount == 0 -> ArGuide.AIM_FIRST
                else -> ArGuide.AIM_NEXT
            }
        }
    }

    /** 「添加点」能不能点：正在跟踪、准星有命中、没到上限。 */
    fun canAddPoint(snapshot: ArFrameSnapshot?): Boolean =
        snapshot != null &&
            snapshot.tracking == ArTracking.TRACKING &&
            snapshot.hit != null &&
            snapshot.points.size < MAX_POINTS
}
