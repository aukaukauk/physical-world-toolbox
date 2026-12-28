package dev.toolbox.core.measure

/**
 * 各种读数的 One Euro 参数（见 [OneEuroParams]）。都按连续时间算，和采样率无关。
 *
 * 取值的思路：静止时的截止频率 0.6–1.2 Hz（时间常数 0.13–0.27 s），数字和图形不抖；动起来时截止频率随速度升到
 * 5–10 Hz（时间常数 16–30 ms），跟手。beta 按「静止噪声带来的速度（约 2π × 噪声）乘 beta 远小于最低截止频率」、
 * 「正常速度转动时截止频率升到 5 Hz 以上」两头定。图表和原始数据列表不平滑。
 */
object Smoothing {

    /**
     * 水平仪的重力向量（m/s²，三个分量各自滤），气泡和角度都从它算。手机静止时加速度计噪声约 0.01–0.02 m/s²
     * （约 0.1°），速度噪声约 0.1 m/s²/s，乘 beta 只抬 0.1 Hz；以 30°/s 倾斜时分量变化约 5 m/s²/s，截止频率升到约 5 Hz。
     */
    val GRAVITY = OneEuroParams(minCutoffHz = 1.0f, beta = 0.8f, settleTolerance = 1e-3f)

    /**
     * 指南针的航向（度，按 360° 周期滤，过北不绕圈）。静止时航向噪声约 0.3°，速度噪声约 2°/s，乘 beta 只抬 0.1 Hz；
     * 以 90°/s 转身时截止频率升到约 5 Hz，表盘跟着转、不甩尾。
     */
    val HEADING = OneEuroParams(
        minCutoffHz = 0.8f,
        beta = 0.05f,
        scale = FilterScale.Circular(360f),
        settleTolerance = 0.01f,
    )

    /**
     * 磁场强度（µT）。磁力计噪声约 0.3–0.5 µT；靠近铁器时每秒变几十 µT，截止频率随之升到 2–3 Hz。
     */
    val MAGNETIC_FIELD = OneEuroParams(minCutoffHz = 0.6f, beta = 0.05f, settleTolerance = 5e-3f)

    /**
     * 照度（lx），在 ln(1 + lx) 上滤：从暗处到阳光下跨五个数量级，噪声大致和读数成比例。灯光下 ±2% 的起伏
     * 几乎不抬截止频率，数字稳；从室内走到窗边（照度变几十倍）时截止频率一下升到 10 Hz 左右，零点几秒就到。
     * 光线传感器「变了才报」，读数停下来时输出照样按时间走到最后一条（见 [OneEuroState]）。
     */
    val LUX = OneEuroParams(minCutoffHz = 1.0f, beta = 0.3f, scale = FilterScale.Log, settleTolerance = 5e-4f)

    /** 加速度类（m/s²：加速度计、线性加速度、重力）在数据源页的主读数。晃动时跟得上。 */
    val ACCELERATION = OneEuroParams(minCutoffHz = 1.2f, beta = 0.5f, settleTolerance = 1e-3f)

    /** 角速度（rad/s）。陀螺仪噪声很小（约 0.002 rad/s），转动时变化快，beta 取大一些。 */
    val ANGULAR_SPEED = OneEuroParams(minCutoffHz = 1.2f, beta = 1.0f, settleTolerance = 1e-4f)

    /** 气压（hPa）。噪声约 0.01–0.03 hPa，显示两位小数，静止时滤得狠一些；举高 1 m/s 约 0.1 hPa/s。 */
    val PRESSURE = OneEuroParams(minCutoffHz = 0.5f, beta = 1.0f, settleTolerance = 5e-4f)

    /**
     * 激光测距的距离（mm）。对着不动的东西噪声约 1–6 mm，手持时每秒晃几十毫米，截止频率只抬零点几赫兹；
     * 以 0.5 m/s 走动时升到约 5 Hz，换一个目标（一下差一两米）时几乎立即到位。
     */
    val DISTANCE = OneEuroParams(minCutoffHz = 1.2f, beta = 0.008f, settleTolerance = 0.1f)

    /** 旋转向量（无量纲，−1…1）。噪声约 0.001；以 90°/s 转动时分量每秒变 0.7 左右。 */
    val ROTATION = OneEuroParams(minCutoffHz = 1.2f, beta = 3.0f, settleTolerance = 1e-5f)

    /**
     * 不认识量纲的连续读数（厂商私有传感器等）：beta = 0，就是一个时间常数 80 ms 的低通，和数值大小无关，
     * 只去掉最细的抖动。
     */
    val GENERIC = OneEuroParams(minCutoffHz = 2.0f, beta = 0f, settleTolerance = 1e-4f)
}
