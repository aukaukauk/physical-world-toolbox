// 测帧基准（Macrobenchmark）和基线配置生成器。目标是 :app。
//
// 只用 Gradle 构建 APK（assembleBenchmarkProfile / assembleNonMinifiedProfile），装包和运行用 tools/perf/ 里带序列号的脚本。
// 不要跑 connected*、generateBaselineProfile、collect*BaselineProfile：它们会对所有连着的设备动手。见 docs/performance.md
plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "dev.toolbox.baselineprofile"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 29
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    targetProjectPath = ":app"
    // 测试 APK 自己当被测进程跑，目标应用由 Macrobenchmark 另外启动、杀掉
    experimentalProperties["android.experimental.self-instrumenting"] = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

baselineProfile {
    // 插件的设备任务我们不用（见上）。这里只影响那些任务，不影响 assemble
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.rules)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}
