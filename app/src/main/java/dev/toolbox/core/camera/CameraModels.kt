package dev.toolbox.core.camera

/*
 * 相机层的纯数据：配置、状态、设备能力、每帧的拍摄参数。全部不依赖 Android 类型，
 * 预览和单元测试里可以直接构造。
 */

/** 用哪个摄像头。CameraX 的默认后置 / 前置（多摄手机上通常是逻辑多摄，按缩放倍率切换物理镜头）。 */
enum class CameraLens { BACK, FRONT }

/**
 * 要哪些输出。
 *
 * @property preview 要不要取景画面（放进 [CameraPreview]）。
 * @property analysis 要不要逐帧分析；null 表示不要。分析用 YUV_420_888、4:3、只保留最新一帧。
 * @property pace 帧率怎么定，默认是 [CameraPace.SMOOTH]：取景画面固定每秒 60 帧。
 */
data class CameraConfig(
    val lens: CameraLens = CameraLens.BACK,
    val preview: Boolean = true,
    val analysis: AnalysisSize? = AnalysisSize.VGA,
    val pace: CameraPace = CameraPace.SMOOTH,
) {
    init {
        require(preview || analysis != null) { "至少要预览或分析中的一个" }
    }
}

/** 帧率怎么定。都以每秒 [CAMERA_FPS] 帧为目标，差别在暗处和做不到 60 帧的手机上。 */
enum class CameraPace {
    /** 有取景画面的：固定 60 帧，暗处也不降，画面始终流畅。做不到的手机交给相机自己定，不白白压短它在暗处的曝光。 */
    SMOOTH,

    /** 不显示画面、只看读数的：亮处 60 帧，暗处让相机降帧延长曝光，弱光下照样测得到。做不到的手机交给相机自己定。 */
    ADAPTIVE,

    /** 帧率不能变的（读码、取噪声）：固定 60 帧，做不到时用最高的一档，也固定住。 */
    STEADY,
}

/** 每秒想要多少帧。 */
const val CAMERA_FPS = 60

/**
 * 从设备支持的帧率范围里挑一档：上限不超过 [CAMERA_FPS] 的里面取上限最高的，再按 [pace] 取下限最高的（帧率稳）
 * 或最低的（暗处可以降）。没有合适的返回 null，由相机自己定（一般是 30，暗处会自己降下来）。
 */
fun pickFrameRate(supported: Collection<IntRange>, pace: CameraPace): IntRange? {
    val top = supported.map { it.last }.filter { it <= CAMERA_FPS }.maxOrNull() ?: return null
    if (top < CAMERA_FPS && pace != CameraPace.STEADY) return null
    val ranges = supported.filter { it.last == top }
    return if (pace == CameraPace.ADAPTIVE) ranges.minBy { it.first } else ranges.maxBy { it.first }
}

/** 分析帧的目标尺寸（传感器方向，宽 ≥ 高）。实际尺寸由相机决定，取最接近的。 */
data class AnalysisSize(val width: Int, val height: Int) {
    companion object {
        /** 640 × 480：取色够用，逐帧处理不费电。 */
        val VGA = AnalysisSize(640, 480)

        /** 320 × 240：只需要整体平均值时（色温）。 */
        val QVGA = AnalysisSize(320, 240)
    }
}

/** 相机打不开的原因。页面按它显示说明和「重试」。 */
enum class CameraFailure {
    /** 本机没有这个方向的摄像头，或摄像头被拔掉（外接）。 */
    NO_CAMERA,

    /** 被别的应用占用（通话、录像、其他相机应用），或同时打开的摄像头数到了上限。 */
    IN_USE,

    /** 被系统禁用：设备管理策略、系统的相机访问开关。 */
    DISABLED,

    /** 其他错误：相机服务出错、输出配置不支持。 */
    ERROR,
}

/** 相机会话的状态。 */
sealed interface CameraStatus {
    /** 没有打开：页面不可见、没有权限，或已经释放。 */
    data object Idle : CameraStatus

    /** 正在打开。 */
    data object Opening : CameraStatus

    /** 已打开，[info] 是这个摄像头的能力。 */
    data class Open(val info: CameraDeviceInfo) : CameraStatus

    /** 打不开或中途出错；[CameraSession.retry] 重来。 */
    data class Failed(val reason: CameraFailure) : CameraStatus
}

/** 缩放：当前倍率和允许范围（CameraX 的 ZoomState）。 */
data class ZoomInfo(val ratio: Float, val min: Float, val max: Float)

/** 输出线性亮度（关掉色调曲线）的方式。 */
enum class LinearToneMap {
    /** 设备不支持，只能用标准 sRGB 曲线反算，近似。 */
    UNSUPPORTED,

    /** `TONEMAP_MODE_CONTRAST_CURVE` + 直线曲线。 */
    CONTRAST_CURVE,

    /** `TONEMAP_MODE_GAMMA_VALUE` + gamma 1.0。 */
    GAMMA_VALUE,
}

/**
 * 一个摄像头的能力，打开后从 CameraCharacteristics 读出。
 *
 * @property exposureTimeRangeNanos 手动曝光时间范围；设备不报告时为 null。
 * @property sensitivityRange 手动 ISO 范围。
 * @property manualSensor 支持 MANUAL_SENSOR（可以关掉自动曝光、自己定曝光时间和 ISO）。
 * @property awbModes 支持的白平衡模式（`CONTROL_AWB_MODE_*`）。
 * @property activeArrayWidth / activeArrayHeight 有效像素区域（`SENSOR_INFO_ACTIVE_ARRAY_SIZE`），换算卷帘快门的行时间用。
 * @property colorCalibration 色彩标定矩阵（支持 RAW 的设备才有），色温计用。
 */
data class CameraDeviceInfo(
    val cameraId: String,
    val lens: CameraLens,
    val hasFlash: Boolean,
    val exposureTimeRangeNanos: LongRange? = null,
    val sensitivityRange: IntRange? = null,
    val maxAnalogSensitivity: Int? = null,
    val manualSensor: Boolean = false,
    val linearToneMap: LinearToneMap = LinearToneMap.UNSUPPORTED,
    val awbModes: Set<Int> = emptySet(),
    val activeArrayWidth: Int = 0,
    val activeArrayHeight: Int = 0,
    val colorCalibration: ColorCalibration? = null,
    val hardwareLevel: Int? = null,
)

/**
 * DNG 式的色彩标定（Camera2 的 `SENSOR_REFERENCE_ILLUMINANT1/2`、`SENSOR_COLOR_TRANSFORM1/2`、
 * `SENSOR_CALIBRATION_TRANSFORM1/2`）。矩阵按行展开，9 个数。
 *
 * - [colorMatrix1]：CIE XYZ → 参考传感器色彩空间（参考光源 1 下）。
 * - [calibration1]：参考传感器 → 这一台的传感器；没有时视为单位矩阵。
 * - 光源编号按 EXIF LightSource（17 = 标准 A，21 = D65……）。
 */
data class ColorCalibration(
    val illuminant1: Int,
    val colorMatrix1: List<Double>,
    val calibration1: List<Double>? = null,
    val illuminant2: Int? = null,
    val colorMatrix2: List<Double>? = null,
    val calibration2: List<Double>? = null,
)

/** 裁切区域（`SCALER_CROP_REGION`），有效像素区域坐标。 */
data class CropRect(val left: Int, val top: Int, val width: Int, val height: Int)

/**
 * 一帧的拍摄参数，从 `TotalCaptureResult` 抄出来。字段为 null 表示设备没有报告。
 *
 * @property sensorTimestampNanos `SENSOR_TIMESTAMP`，和分析帧的 `ImageInfo.timestamp` 是同一个值，用来配对。
 * @property rollingShutterSkewNanos 第一行开始曝光到最后一行开始曝光的时间（卷帘快门的读出时间）。
 * @property colorGains `COLOR_CORRECTION_GAINS`：R、G(偶)、G(奇)、B 四个增益。
 * @property colorTransform `COLOR_CORRECTION_TRANSFORM`：白平衡后的传感器 RGB → sRGB 的矩阵，按行 9 个数。
 * @property neutralColorPoint `SENSOR_NEUTRAL_COLOR_POINT`：自动白平衡估计的光源在传感器原生色彩空间里的颜色。
 */
data class FrameMetadata(
    val sensorTimestampNanos: Long,
    val exposureTimeNanos: Long? = null,
    val sensitivity: Int? = null,
    val frameDurationNanos: Long? = null,
    val rollingShutterSkewNanos: Long? = null,
    val aeMode: Int? = null,
    val aeState: Int? = null,
    val awbMode: Int? = null,
    val awbState: Int? = null,
    val colorGains: List<Float>? = null,
    val colorTransform: List<Double>? = null,
    val neutralColorPoint: List<Double>? = null,
    val cropRegion: CropRect? = null,
    val zoomRatio: Float? = null,
    val toneMapMode: Int? = null,
)

/** 曝光：自动，或手动给定曝光时间、ISO（和帧时长）。 */
sealed interface ExposureSetting {
    data object Auto : ExposureSetting

    /** @property frameDurationNanos 帧时长；null 表示让相机自己定。 */
    data class Manual(val exposureNanos: Long, val iso: Int, val frameDurationNanos: Long? = null) : ExposureSetting
}

/** 白平衡。 */
enum class AwbSetting {
    /** 自动白平衡。 */
    AUTO,

    /** 锁住当前的自动白平衡结果。 */
    LOCKED,

    /** 固定为「日光」预设（约 D65）。 */
    DAYLIGHT,
}

/**
 * 页面想要的相机参数。会话打开后应用，重新打开时再次应用；页面只管声明，不管时机。
 *
 * @property zoomRatio 缩放倍率；会被夹到设备允许的范围里。
 * @property torch 补光（CameraX 的 `enableTorch`），相机开着时点亮闪光灯。「频闪灯」不走这里，走 [TorchController]。
 * @property linearToneMap 关掉色调曲线，输出线性亮度；设备不支持时忽略。
 */
data class CameraSettings(
    val exposure: ExposureSetting = ExposureSetting.Auto,
    val awb: AwbSetting = AwbSetting.AUTO,
    val zoomRatio: Float = 1f,
    val torch: Boolean = false,
    val linearToneMap: Boolean = false,
)
