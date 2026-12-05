plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // 基线配置（baseline profile）：读入 src/main/generated/baselineProfiles/ 下我们自己生成的规则和启动配置，
    // 并为 :baselineprofile 模块建出 nonMinified* / benchmark* 两组变体。它的设备任务（generateBaselineProfile 等）不要跑，
    // 生成和测帧用 tools/perf/ 的脚本，见 docs/performance.md
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    // 包名是临时的，产品名定了再改
    namespace = "dev.toolbox"
    // 只影响编译时能用哪些 API；当前的 AndroidX 要求至少 37.1
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.toolbox"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1"
        // 应用内掉帧记录（core/perf/JankTracking），只在 profile 包里打开；别的包里是常量 false，R8 把整段去掉
        buildConfigField("boolean", "JANK_STATS", "false")
    }

    buildTypes {
        release {
            // R8：压缩、优化、去掉用不到的代码和资源。Compose 在 debug 包里慢得多，看流畅度要用 release 或下面的 profile 包
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // 看性能用的包：和 release 一样经过 R8、不可调试，但用 debug 签名，可以 `adb install -r` 直接盖在 debug 包上
        create("profile") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            buildConfigField("boolean", "JANK_STATS", "true")
        }
        // 下面两个是 androidx.baselineprofile 插件要的构建类型，照着 release 建，只改签名：release 没有签名配置，
        // 用 debug 签名才能直接 adb install。可调试、profileable、nonMinifiedRelease 的 R8 开关由插件覆盖。
        // benchmarkRelease：和 release 一样经过 R8、带基线配置，测帧用；
        // nonMinifiedRelease：不经 R8，生成基线配置用（规则对着未混淆的名字，打包时 AGP 按 R8 的映射改写）
        create("benchmarkRelease") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
        create("nonMinifiedRelease") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

baselineProfile {
    // 生成的规则放进 src/main/generated/baselineProfiles/（所有非 debug 包都用同一份），提交进仓库；
    // 构建时不自动生成（那要连设备）
    mergeIntoMain = true
    saveInSrc = true
    automaticGenerationDuringBuild = false
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    // 安装后把 Compose 等库自带的基线配置（baseline profile）交给系统预编译，首次打开和首次动画不再走解释执行
    implementation(libs.androidx.profileinstaller)
    // 生成基线配置的测试模块（只在生成时用，不进包）
    baselineProfile(project(":baselineprofile"))
    // JankStats：profile 包里按页面记录掉帧（core/perf）
    implementation(libs.androidx.metrics.performance)

    // 相机：取色、色温、频闪检测、曝光计算。具体封装由做相机工具的人写
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // UWB 测距（经 Google Play 服务）和 AR 测量（ARCore）。两个工具在没有对应硬件 / 服务的手机上显示「本机不支持」
    implementation(libs.androidx.core.uwb)
    implementation(libs.google.arcore)

    // 条码生成、屏幕传文件：二维码和一维码的编码、解码。只用 core，不引入 android 扩展包
    implementation(libs.zxing.core)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
