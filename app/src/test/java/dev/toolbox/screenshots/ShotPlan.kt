package dev.toolbox.screenshots

/*
 * 界面截图（docs/screenshots.md）里不碰 Android 和截图库的部分：每个预览画几张、画布多大、文件叫什么、过滤。
 * 截图测试本身在 src/screenshots/，只有加了 -Pscreenshots 才编译；这些放在普通单元测试里，平时也测得到。
 */

/** 截图的配置，也是输出目录下第一层的目录名。 */
enum class ShotConfig(val dirName: String) {
    /** 常见手机：411 dp 宽，字体 1.0。 */
    PHONE("phone"),

    /** 窄屏大字：360 dp 宽，字体 1.3。 */
    NARROW("narrow"),

    /** 预览自己定了字体缩放或设备：照预览写的画一张。 */
    DECLARED("declared"),
}

/** @Preview 里和画布有关的几项。宽、高不大于 0、设备为空表示没写。 */
data class PreviewCanvas(
    val widthDp: Int,
    val heightDp: Int,
    val fontScale: Float,
    val device: String,
)

/**
 * 一张截图的画布。宽为 0 表示跟窗口；高为 0 表示跟内容：没写设备时窗口加高到 [ShotPlan.TALL_WINDOW_DP]，
 * 写了设备时窗口是设备的屏幕，内容比屏幕高就放不下。
 */
data class ShotSpec(
    val config: ShotConfig,
    val widthDp: Int,
    val heightDp: Int,
    val fontScale: Float,
    val device: String = "",
) {
    /**
     * 要不要把窗口加高。默认窗口只有一屏高（[ShotPlan.SCREEN_HEIGHT_DP]），没写高度的预览内容比它高时，
     * 最后一项只拿到剩下的高度，被压扁、字切在半截，图却正好一屏高，看不出来。所以只加高窗口、不给内容定高，
     * 图按内容的自然高度出。
     */
    val tallWindow: Boolean get() = heightDp <= 0 && device.isBlank()

    /**
     * 窗口加高过的图仍和窗口一样高：内容在这么高的窗口里也放不下，或者用 fillMaxHeight 之类撑满了窗口，
     * 最下面可能被压扁。
     */
    fun fillsTallWindow(imageHeightPx: Int): Boolean =
        tallWindow && imageHeightPx >= ShotPlan.TALL_WINDOW_DP * ShotPlan.PX_PER_DP
}

object ShotPlan {
    const val PHONE_WIDTH_DP = 411
    const val NARROW_WIDTH_DP = 360
    const val NARROW_FONT_SCALE = 1.3f

    /** 一屏的高度：截图的默认窗口高度，也是「一屏的页面」和「长画布」的分界。 */
    const val SCREEN_HEIGHT_DP = 914

    /** 没写高度的预览用的窗口高度，远高于现有任何一张预览的内容。 */
    const val TALL_WINDOW_DP = 4000

    /** 截图用 xhdpi，每 dp 2 像素。 */
    const val PX_PER_DP = 2

    /**
     * 一个预览要画的几张。
     *
     * 预览写了字体缩放或设备，说明是专门看某种屏幕的，照它画一张。别的预览不管自己写的宽度（多数是 390），
     * 换成两种画布各画一张。预览写的高度是作者按内容挑的画布高度：不超过一屏（[SCREEN_HEIGHT_DP]）的是一屏的页面，
     * 两种画布都照用，窄屏大字这一屏里挤不挤、贴底的东西压没压到内容才看得出来；高过一屏的是为了把长内容画全，
     * 窄屏大字按字体放大的比例加高（进到 10 dp），免得字放大、换行变多以后底部被截掉。没写高度的跟内容走（[ShotSpec.tallWindow]）。
     */
    fun specs(canvas: PreviewCanvas): List<ShotSpec> {
        val width = canvas.widthDp.coerceAtLeast(0)
        val height = canvas.heightDp.coerceAtLeast(0)
        if (canvas.device.isNotBlank() || canvas.fontScale != 1f) {
            return listOf(ShotSpec(ShotConfig.DECLARED, width, height, canvas.fontScale, canvas.device))
        }
        return listOf(
            ShotSpec(ShotConfig.PHONE, PHONE_WIDTH_DP, height, 1f),
            ShotSpec(ShotConfig.NARROW, NARROW_WIDTH_DP, narrowHeight(height), NARROW_FONT_SCALE),
        )
    }

    // 乘 1.3 用整数算（× 13 ÷ 100 再乘 10），避开浮点误差把 1000 dp 算成 1310
    private fun narrowHeight(heightDp: Int): Int =
        if (heightDp <= SCREEN_HEIGHT_DP) heightDp else (heightDp * 13 + 99) / 100 * 10
}

/**
 * 一个预览在报告和文件名里的名字：包名去掉 `dev.toolbox`，文件类名去掉末尾的 `Kt`，再接函数名。
 * 同一个函数上叠了几个 @Preview、又落到同一种配置时，靠 [of] 的序号区分，名字末尾是 `.1`、`.2`。
 */
data class ShotId(val packagePath: List<String>, val name: String) {

    /** 用点连起来的全名，过滤和报告用，比如 `feature.noiserng.NoiseRngScreen.NoiseRngCountingPreview`。 */
    val dotted: String get() = (packagePath + name).joinToString(".")

    /** 配置目录下的相对路径，比如 `feature/noiserng/NoiseRngScreen.NoiseRngCountingPreview.png`。 */
    val relativePath: String get() = (packagePath + "$name.png").joinToString("/")

    companion object {
        const val ROOT_PACKAGE = "dev.toolbox"

        /** [declaringClass] 是 `dev.toolbox.feature.noiserng.NoiseRngScreenKt` 这样的类名，内部类用 `.` 或 `$` 分隔都行。 */
        fun of(declaringClass: String, methodName: String, index: Int? = null): ShotId {
            val parts = declaringClass.replace('$', '.').split('.').filter { it.isNotEmpty() }
            val firstClass = parts.indexOfFirst { it.first().isUpperCase() }.let { if (it < 0) parts.size - 1 else it }
            val root = ROOT_PACKAGE.split('.')
            val packages = parts.subList(0, firstClass).let { if (it.take(root.size) == root) it.drop(root.size) else it }
            val classes = parts.subList(firstClass, parts.size).toMutableList()
            if (classes.isNotEmpty()) {
                val file = classes[0]
                if (file.length > 2 && file.endsWith("Kt")) classes[0] = file.dropLast(2)
            }
            val name = (classes + methodName).joinToString(".") + (index?.let { ".$it" } ?: "")
            return ShotId(packages, name)
        }
    }
}

/** `-Pscreenshots` 的值：逗号分开的几个词，不分大小写，名字里含其中一个就画；空或 `true` 表示全画。 */
class ShotFilter private constructor(private val terms: List<String>) {

    fun matches(dotted: String): Boolean = terms.isEmpty() || terms.any { dotted.contains(it, ignoreCase = true) }

    companion object {
        fun parse(value: String?): ShotFilter {
            val terms = value.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
            return ShotFilter(if (terms.singleOrNull().equals("true", ignoreCase = true)) emptyList() else terms)
        }
    }
}
