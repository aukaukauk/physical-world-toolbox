package dev.toolbox.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 生成应用自己的基线配置（baseline profile）和启动配置（startup profile）。
 *
 * 要对着 `nonMinifiedRelease` 包跑（不经 R8，规则里是源码里的类名和方法名；打 release / profile 包时 AGP 按 R8 的映射改写）。
 * 不要用 Gradle 的 generateBaselineProfile（会对所有连着的设备动手），用 `tools/perf/generate-baseline-profile.ps1 -Serial …`。
 *
 * - [startup]：冷启动到首页停稳，进启动配置（R8 按它排 dex，启动要用的类放在最前面），也进基线配置。
 * - [journeys]：其余用户路径，只进基线配置。
 * - [everyPage]：每个工具、每个数据源、设置和「新录制」都打开一遍，只进基线配置。没有规则的页面，装好后头几次打开要边解释边编译。
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startup() = rule.collect(packageName = TARGET_PACKAGE, includeInStartupProfile = true) {
        prepare()
        pressHome()
        startActivityAndWait()
        waitForHome()
    }

    @Test
    fun journeys() = rule.collect(packageName = TARGET_PACKAGE, includeInStartupProfile = false) {
        prepare()
        pressHome()
        startActivityAndWait()
        waitForHome()
        scrollHome()
        switchTabs()
        openCategories()
        openTools()
        search()
        openDataSource()
        openRecord()
    }

    /** 只走一遍：几十页走一遍就要几分钟，多走几遍也不会多出什么。 */
    @Test
    fun everyPage() = rule.collect(
        packageName = TARGET_PACKAGE,
        maxIterations = 1,
        stableIterations = 1,
        includeInStartupProfile = false,
    ) {
        prepare()
        pressHome()
        startActivityAndWait()
        waitForHome()
        openEveryPage()
        openSettings()
        openNewRecording()
    }
}
