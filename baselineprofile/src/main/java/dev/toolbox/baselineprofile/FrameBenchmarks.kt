package dev.toolbox.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * 测帧：每条用户路径一个 [FrameTimingMetric] 基准，冷启动另加 [StartupTimingMetric]。
 *
 * 要对着 `benchmarkRelease` 包跑（经过 R8、带基线配置、profileable）。每条路径跑两种编译模式：
 * - `BaselineProfile`：只按包里的基线配置预编译（用户从商店装上、系统还没来得及按使用情况编译时的样子）；
 * - `None`：完全不预编译（全靠解释和 JIT，最差情况）。
 * 两者的差就是基线配置的效果。
 *
 * 每次迭代前杀掉进程重新冷启动到首页（不计时），计时的只有路径本身，所以每次都是「这一页第一次打开」。
 * 迭代次数默认 5，可用仪器化参数 `-e toolbox.iterations 10` 改。
 * 运行和读结果见 `tools/perf/run-benchmark.ps1` 和 docs/performance.md。
 */
@RunWith(Parameterized::class)
class FrameBenchmarks(private val compilationMode: CompilationMode) {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun startup() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(StartupTimingMetric(), FrameTimingMetric()),
        compilationMode = compilationMode,
        startupMode = StartupMode.COLD,
        iterations = iterations(),
        setupBlock = {
            grantPermissionsIfAsked()
            pressHome()
        },
    ) {
        startActivityAndWait()
        waitForHome()
    }

    @Test
    fun scrollHome() = measurePath { scrollHome() }

    @Test
    fun switchTabs() = measurePath { switchTabs() }

    @Test
    fun openCategory() = measurePath { openCategories() }

    @Test
    fun openTools() = measurePath { openTools() }

    @Test
    fun search() = measurePath { search() }

    @Test
    fun openDataSource() = measurePath { openDataSource() }

    @Test
    fun openRecord() = measurePath { openRecord() }

    private fun measurePath(path: MacrobenchmarkScope.() -> Unit) = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = compilationMode,
        iterations = iterations(),
        setupBlock = {
            killProcess()
            grantPermissionsIfAsked()
            pressHome()
            startActivityAndWait()
            waitForHome()
        },
        measureBlock = path,
    )

    private fun iterations(): Int =
        InstrumentationRegistry.getArguments().getString("toolbox.iterations")?.toIntOrNull() ?: DEFAULT_ITERATIONS

    companion object {
        private const val DEFAULT_ITERATIONS = 5

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun modes(): List<CompilationMode> = listOf(
            CompilationMode.Partial(BaselineProfileMode.Require),
            CompilationMode.None(),
        )
    }
}
