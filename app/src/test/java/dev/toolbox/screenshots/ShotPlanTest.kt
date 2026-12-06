package dev.toolbox.screenshots

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ShotPlanTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `a plain preview is drawn on the phone and on the narrow screen with large text`() {
        val specs = ShotPlan.specs(PreviewCanvas(widthDp = 390, heightDp = 844, fontScale = 1f, device = ""))
        assertEquals(
            listOf(
                ShotSpec(ShotConfig.PHONE, 411, 844, 1f),
                ShotSpec(ShotConfig.NARROW, 360, 1100, 1.3f),
            ),
            specs,
        )
    }

    @Test
    fun `the narrow canvas grows with the font and rounds up to ten dp`() {
        fun narrowHeight(height: Int) =
            ShotPlan.specs(PreviewCanvas(390, height, 1f, "")).single { it.config == ShotConfig.NARROW }.heightDp
        assertEquals(1300, narrowHeight(1000))
        assertEquals(1950, narrowHeight(1500))
        assertEquals(3380, narrowHeight(2600))
        assertEquals(10, narrowHeight(1))
    }

    @Test
    fun `a preview without a height follows its content on both canvases`() {
        val specs = ShotPlan.specs(PreviewCanvas(widthDp = 360, heightDp = -1, fontScale = 1f, device = ""))
        assertEquals(listOf(0, 0), specs.map { it.heightDp })
        assertEquals(listOf(411, 360), specs.map { it.widthDp })
    }

    @Test
    fun `a preview that sets its own font scale or device is drawn once as written`() {
        assertEquals(
            listOf(ShotSpec(ShotConfig.DECLARED, 360, 800, 1.5f)),
            ShotPlan.specs(PreviewCanvas(widthDp = 360, heightDp = 800, fontScale = 1.5f, device = "")),
        )
        assertEquals(
            listOf(ShotSpec(ShotConfig.DECLARED, 0, 0, 1f, "id:pixel_5")),
            ShotPlan.specs(PreviewCanvas(widthDp = -1, heightDp = -1, fontScale = 1f, device = "id:pixel_5")),
        )
    }

    @Test
    fun `ids drop the root package and the file class suffix`() {
        val id = ShotId.of("dev.toolbox.feature.noiserng.NoiseRngScreenKt", "NoiseRngCountingPreview")
        assertEquals("feature.noiserng.NoiseRngScreen.NoiseRngCountingPreview", id.dotted)
        assertEquals("feature/noiserng/NoiseRngScreen.NoiseRngCountingPreview.png", id.relativePath)
    }

    @Test
    fun `ids number the previews stacked on one function and keep nested classes`() {
        assertEquals(
            "ui.components.BottomNavBar.BottomNavBarPreview.2",
            ShotId.of("dev.toolbox.ui.components.BottomNavBarKt", "BottomNavBarPreview", index = 2).dotted,
        )
        assertEquals(
            "ui.Outer.Inner.SomePreview",
            ShotId.of("dev.toolbox.ui.Outer\$Inner", "SomePreview").dotted,
        )
        assertEquals("other.pkg.Kt.Preview", ShotId.of("other.pkg.Kt", "Preview").dotted)
    }

    @Test
    fun `the filter matches any of its words regardless of case`() {
        val all = ShotFilter.parse("")
        assertTrue(all.matches("anything"))
        assertTrue(ShotFilter.parse(null).matches("anything"))
        assertTrue(ShotFilter.parse("true").matches("anything"))

        val some = ShotFilter.parse(" NoiseRng , ui.components ")
        assertTrue(some.matches("feature.noiserng.NoiseRngScreen.NoiseRngCountingPreview"))
        assertTrue(some.matches("ui.components.BottomNavBar.BottomNavBarPreview"))
        assertFalse(some.matches("feature.level.LevelScreen.LevelPreview"))
    }

    @Test
    fun `missing app pieces count as skips and other errors as failures`() {
        val noApp = ClassCastException("class android.app.Application cannot be cast to class dev.toolbox.ToolboxApp")
        assertEquals(SkipReason.VIEW_MODEL, SkipReason.of(noApp))

        val viewModel = IllegalStateException("boom").withFrames("androidx.lifecycle.ViewModelProvider")
        assertEquals(SkipReason.VIEW_MODEL, SkipReason.of(RuntimeException("wrapped", viewModel)))

        assertEquals(SkipReason.CAMERA, SkipReason.of(IllegalStateException().withFrames("androidx.camera.core.CameraX")))
        assertEquals(SkipReason.SENSOR, SkipReason.of(NullPointerException().withFrames("android.hardware.SystemSensorManager")))
        assertEquals(SkipReason.SYSTEM_SERVICE, SkipReason.of(IllegalStateException().withFrames("android.app.SystemServiceRegistry")))

        // 页面自己的 ViewModel 类里的纯函数出错不算缺东西
        val ownBug = IllegalArgumentException("bad").withFrames("dev.toolbox.feature.level.LevelViewModel")
        assertNull(SkipReason.of(ownBug))
        assertNull(SkipReason.of(IndexOutOfBoundsException("3")))
    }

    @Test
    fun `the report clears old shots and keeps a running summary`() {
        val dir = File(temp.root, "shots")
        File(dir, "phone").mkdirs()
        File(dir, "phone/old.png").writeText("x")
        var now = 0L
        val report = ShotReport(dir) { now }

        assertFalse(File(dir, "phone/old.png").exists())
        report.record("phone:a.A.P", "预览 A", ShotReport.Outcome.SAVED, 120)
        assertEquals("截图 1 张：成功 1，跳过 0，失败 0。从第一张开始用时 0 分 0 秒。\n", File(dir, ShotReport.SUMMARY_FILE).readText())

        report.record("narrow:a.A.P", "预览\tA", ShotReport.Outcome.SKIPPED, 30, SkipReason.CAMERA.label, IllegalStateException("no\ncamera"))
        report.record("phone:c.C.P", "预览 C", ShotReport.Outcome.FROZEN, 10_020)
        now = 125_000_000_000
        report.record("phone:b.B.P", "预览 B", ShotReport.Outcome.FAILED, 40, error = IllegalStateException("bad"))

        val rows = File(dir, ShotReport.REPORT_FILE).readLines()
        assertEquals(5, rows.size)
        assertEquals(listOf("跳过", "narrow:a.A.P", "预览 A", "30", "要相机", "java.lang.IllegalStateException: no"), rows[2].split('\t'))
        assertEquals("成功（动画停住后截的）", rows[3].substringBefore('\t'))
        assertEquals(
            "截图 4 张：成功 2（其中 1 张一直有动画，是停住画面以后截的），跳过 1，失败 1。从第一张开始用时 2 分 5 秒。\n" +
                "跳过的原因：\n" +
                "  要相机：1\n" +
                "失败的预览和异常见 report.tsv。\n",
            File(dir, ShotReport.SUMMARY_FILE).readText(),
        )
    }

    @Test
    fun `an error is described by its innermost cause and the nearest app frame`() {
        val cause = IllegalStateException("inner\nsecond line").withFrames("java.util.List", "dev.toolbox.feature.level.LevelScreenKt")
        assertEquals(
            "java.lang.IllegalStateException: inner @ LevelScreenKt.kt:7",
            ShotReport.describe(RuntimeException("outer", cause)),
        )
    }

    private fun <T : Throwable> T.withFrames(vararg classNames: String): T = apply {
        stackTrace = classNames.map { StackTraceElement(it, "call", it.substringAfterLast('.') + ".kt", 7) }.toTypedArray()
    }
}
