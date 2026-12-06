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

/** 一张截图的画布。宽、高为 0 表示不限定：宽度跟窗口，高度跟内容。 */
data class ShotSpec(
    val config: ShotConfig,
    val widthDp: Int,
    val heightDp: Int,
    val fontScale: Float,
    val device: String = "",
)

object ShotPlan {
    const val PHONE_WIDTH_DP = 411
    const val NARROW_WIDTH_DP = 360
    const val NARROW_FONT_SCALE = 1.3f

    /**
     * 一个预览要画的几张。
     *
     * 预览写了字体缩放或设备，说明是专门看某种屏幕的，照它画一张。别的预览不管自己写的宽度（多数是 390），
     * 换成两种画布各画一张。预览写的高度是作者按内容挑的画布高度：手机照用；窄屏大字按字体放大的比例加高
     * （进到 10 dp），免得字放大、换行变多以后底部被截掉。没写高度的跟内容走。
     */
    fun specs(canvas: PreviewCanvas): List<ShotSpec> {
        val width = canvas.widthDp.coerceAtLeast(0)
        val height = canvas.heightDp.coerceAtLeast(0)
        if (canvas.device.isNotBlank() || canvas.fontScale != 1f) {
            return listOf(ShotSpec(ShotConfig.DECLARED, width, height, canvas.fontScale, canvas.device))
        }
        return listOf(
            ShotSpec(ShotConfig.PHONE, PHONE_WIDTH_DP, height, 1f),
            ShotSpec(ShotConfig.NARROW, NARROW_WIDTH_DP, scaledHeight(height), NARROW_FONT_SCALE),
        )
    }

    // 乘 1.3 用整数算（× 13 ÷ 100 再乘 10），避开浮点误差把 1000 dp 算成 1310
    private fun scaledHeight(heightDp: Int): Int =
        if (heightDp == 0) 0 else (heightDp * 13 + 99) / 100 * 10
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
