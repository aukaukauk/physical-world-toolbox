package dev.toolbox.screenshots

/**
 * 截图时画不出来、按约定记成「跳过」的原因：预览要的是只有真机或真正启动的应用才有的东西。
 * 分不进这几类的异常是预览自己的问题，照常算失败。
 */
enum class SkipReason(val label: String) {
    /** 截图用的是空的 Application，没有应用的依赖容器，`appViewModel { … }` 之类拿不到。 */
    VIEW_MODEL("要 ViewModel 或应用的依赖容器"),
    CAMERA("要相机"),
    SENSOR("要传感器"),
    SYSTEM_SERVICE("要系统服务"),
    ;

    companion object {
        // 只认框架和 core 里取这些东西的入口；页面自己的 ViewModel 类里的纯函数出错仍算失败
        private val viewModelPrefixes = listOf("androidx.lifecycle.ViewModelProvider", "androidx.lifecycle.viewmodel.", "dev.toolbox.core.ViewModelSupportKt", "dev.toolbox.core.AppContainer")
        private val cameraPrefixes = listOf("androidx.camera.", "android.hardware.camera2.", "com.google.ar.", "dev.toolbox.core.camera.")
        private val sensorPrefixes = listOf("android.hardware.SensorManager", "android.hardware.SystemSensorManager", "dev.toolbox.core.source.SensorSource")
        private val servicePrefixes = listOf("android.app.SystemServiceRegistry")

        /** 顺着 cause 链看异常消息和调用栈，按上面的顺序认；都不是返回 null。 */
        fun of(error: Throwable): SkipReason? {
            val chain = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(10).toList()
            val messages = chain.map { it.message.orEmpty() }
            val frames = chain.flatMap { it.stackTrace.asList() }
            fun anyFrame(prefixes: List<String>) = frames.any { frame -> prefixes.any { frame.className.startsWith(it) } }
            return when {
                // 空的 Application 转不成应用自己的：ClassCastException 的消息里有类名
                messages.any { "dev.toolbox.ToolboxApp" in it } || anyFrame(viewModelPrefixes) -> VIEW_MODEL
                anyFrame(cameraPrefixes) -> CAMERA
                anyFrame(sensorPrefixes) -> SENSOR
                anyFrame(servicePrefixes) || frames.any { it.methodName == "getSystemService" } -> SYSTEM_SERVICE
                else -> null
            }
        }
    }
}
