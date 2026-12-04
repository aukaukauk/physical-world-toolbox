plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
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
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    // 安装后把 Compose 等库自带的基线配置（baseline profile）交给系统预编译，首次打开和首次动画不再走解释执行
    implementation(libs.androidx.profileinstaller)

    // 相机：取色、色温、频闪检测、曝光计算。具体封装由做相机工具的人写
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // UWB 测距（经 Google Play 服务）和 AR 测量（ARCore）。两个工具在没有对应硬件 / 服务的手机上显示「本机不支持」
    implementation(libs.androidx.core.uwb)
    implementation(libs.google.arcore)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
