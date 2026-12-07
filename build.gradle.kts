// AGP 9 自带 Kotlin 支持，不再应用 org.jetbrains.kotlin.android。
// Compose 编译器插件的版本同时决定实际使用的 Kotlin Gradle Plugin 版本。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
}

// 阻止直接运行会对所有已连接设备动手的 Gradle 任务，防止误操作本机连着的个人手机。
// 装包和测帧一律使用带 `-s <serial>` 的 adb 或 `tools/perf/` 脚本；确需运行请显式传 `-PallowDeviceTasks=true`。
private val blockedDeviceTaskPattern =
    Regex("^(connected.*|install.*|uninstall.*|generate.*BaselineProfile|collect.*BaselineProfile)$")

val allowDeviceTasks = providers.gradleProperty("allowDeviceTasks")
    .map { it.equals("true", ignoreCase = true) }
    .orElse(false)

subprojects {
    val allow = allowDeviceTasks
    tasks.configureEach {
        if (blockedDeviceTaskPattern.matches(name)) {
            val taskPath = path
            doFirst {
                if (!allow.get()) {
                    throw GradleException(
                        "Device task '$taskPath' is blocked because it targets every connected device. " +
                            "Use `adb -s <serial>` or `tools/perf/` scripts instead, " +
                            "or pass -PallowDeviceTasks=true to override.",
                    )
                }
            }
        }
    }
}
