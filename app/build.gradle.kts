plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // 基线配置（baseline profile）：读入 src/main/generated/baselineProfiles/ 下我们自己生成的规则和启动配置，
    // 并为 :baselineprofile 模块建出 nonMinified* / benchmark* 两组变体。它的设备任务（generateBaselineProfile 等）不要跑，
    // 生成和测帧用 tools/perf/ 的脚本，见 docs/performance.md
    alias(libs.plugins.androidx.baselineprofile)
}

// 不用模拟器的界面截图（docs/screenshots.md）：加了 -Pscreenshots 才把截图测试和它要的测试依赖接进来，
// 这时 testDebugUnitTest 只画截图、不跑别的单元测试。不加时单元测试的源码、依赖和安装包都和没有这一段时一样。
// 值可以是用逗号分开的几个词（-Pscreenshots=noiserng,ui.components），只画名字里含其中一个词的预览
val screenshots = providers.gradleProperty("screenshots")
val screenshotsEnabled = screenshots.isPresent

android {
    namespace = "dev.toolbox"
    // 只影响编译时能用哪些 API；当前的 AndroidX 要求至少 37.1
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        // 平时开发、测试用的包名；发布的包另有包名，见下面的 androidComponents
        applicationId = "dev.toolbox"
        minSdk = 29
        targetSdk = 36
        versionCode = 84
        versionName = "1.0.0-rc1"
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

    androidResources {
        // 应用自己的文字只有中文（默认）和英文。不写的话，各个库自带的八十多种语言都会打进包里，占一兆多
        localeFilters += listOf("zh-rCN", "en")
        // Android 13 起可以在系统设置里单独给应用选语言，清单按有哪些 values 目录生成；默认那份是中文，写在 res/resources.properties
        generateLocaleConfig = true
    }

    packaging {
        // 代码压缩后再放进安装包：下载小三兆多，装好后系统要多存一份解压的代码，占用多不到四兆，启动时间实测没有差别
        dex.useLegacyPackaging = true
        // 各个库附带的许可证全文、Kotlin 的编译期描述，运行时都用不到。许可证在「关于」里另有一份
        resources.excludes += listOf("META-INF/**/LICENSE.txt", "META-INF/*.version", "**/*.kotlin_builtins", "DebugProbesKt.bin")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    if (screenshotsEnabled) {
        // 截图测试单放一个目录，只在截图时并进单元测试
        sourceSets.getByName("test").kotlin.directories += "src/screenshots/kotlin"
    }

    testOptions {
        // Robolectric 渲染界面时要读应用自己的资源（字符串、字体），只有截图用到
        unitTests.isIncludeAndroidResources = screenshotsEnabled
    }
}

if (screenshotsEnabled) {
    val shotsDir = layout.buildDirectory.dir("outputs/screenshots").get().asFile.absolutePath
    val shotsFilter = screenshots.get()
    tasks.withType<Test>().configureEach {
        filter.includeTestsMatching("dev.toolbox.screenshots.PreviewScreenshotTest")
        systemProperty("toolbox.screenshots.dir", shotsDir)
        systemProperty("toolbox.screenshots.filter", shotsFilter)
        // Roborazzi 自带的 PNG 编码器分几个线程压缩，比 JDK 的 ImageIO 快，解出来的像素一样
        systemProperty("roborazzi.record.image.png.writer", "roborazzi")
        // Robolectric 的整套框架类加上几千像素高的位图，默认的 512 MB 不够
        maxHeapSize = "3g"
        // 截图不是测试结果：每次都真的画，不算「已是最新」，也不从构建缓存里取
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }
}

baselineProfile {
    // 生成的规则放进 src/main/generated/baselineProfiles/（所有非 debug 包都用同一份），提交进仓库；
    // 构建时不自动生成（那要连设备）
    mergeIntoMain = true
    saveInSrc = true
    automaticGenerationDuringBuild = false
}

androidComponents {
    // 发布的包用正式包名和正式签名，和测试包是两个应用，能同时装着；测试包一直用调试签名，盖不到正式包上。
    // 发布以后不能再改：改了系统会当成另一个应用，已经装了的人收不到更新
    onVariants(selector().withBuildType("release")) { it.applicationId.set("com.aukaukauk.toolbox") }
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

    // 相机：取色、色温。具体封装由做相机工具的人写
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // 条码生成、二维码传输：二维码和一维码的编码、解码。只用 core，不引入 android 扩展包
    implementation(libs.zxing.core)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    if (screenshotsEnabled) {
        // 界面截图：Robolectric 在 JVM 上跑 Android 框架并用原生图形渲染，Roborazzi 截图存 PNG，
        // ComposablePreviewScanner 从编译好的类里找出全部 @Preview。都只是测试依赖，不进安装包
        testImplementation(platform(libs.androidx.compose.bom))
        testImplementation(libs.androidx.compose.ui.test.junit4)
        testImplementation(libs.robolectric)
        testImplementation(libs.roborazzi)
        testImplementation(libs.roborazzi.compose)
        testImplementation(libs.roborazzi.compose.preview.scanner.support)
        testImplementation(libs.composable.preview.scanner.android)
    }
}
