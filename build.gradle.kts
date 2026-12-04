// AGP 9 自带 Kotlin 支持，不再应用 org.jetbrains.kotlin.android。
// Compose 编译器插件的版本同时决定实际使用的 Kotlin Gradle Plugin 版本。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
}
