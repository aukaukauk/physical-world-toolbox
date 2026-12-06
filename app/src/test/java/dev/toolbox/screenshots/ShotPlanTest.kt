package dev.toolbox.screenshots

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class ShotPlanTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `a plain preview is drawn on the phone and on the narrow screen with large text`() {
        val specs = ShotPlan.specs(PreviewCanvas(widthDp = 390, heightDp = 844, fontScale = 1f, device = ""))
        assertEquals(
            listOf(
                ShotSpec(ShotConfig.PHONE, 411, 844, 1f),
                ShotSpec(ShotConfig.NARROW, 360, 844, 1.3f),
            ),
            specs,
        )
    }

    @Test
    fun `a one screen canvas keeps its height on the narrow screen`() {
        assertEquals(844, narrowHeight(844))
        assertEquals(900, narrowHeight(900))
        assertEquals(914, narrowHeight(914))
        assertEquals(1, narrowHeight(1))
    }

    @Test
    fun `a canvas taller than one screen grows with the font on the narrow screen and rounds up to ten dp`() {
        assertEquals(1190, narrowHeight(915))
        assertEquals(1300, narrowHeight(1000))
        assertEquals(1950, narrowHeight(1500))
        assertEquals(3380, narrowHeight(2600))
    }

    @Test
    fun `a preview without a height follows its content on both canvases`() {
        val specs = ShotPlan.specs(PreviewCanvas(widthDp = 360, heightDp = -1, fontScale = 1f, device = ""))
        assertEquals(listOf(0, 0), specs.map { it.heightDp })
        assertEquals(listOf(411, 360), specs.map { it.widthDp })
        assertTrue(specs.all { it.tallWindow })
    }

    @Test
    fun `only a shot that fills the tall window is flagged`() {
        val wrap = ShotSpec(ShotConfig.DECLARED, 360, 0, 1.5f)
        val windowPx = ShotPlan.TALL_WINDOW_DP * ShotPlan.PX_PER_DP
        // 一屏高（914 dp）的图不再说明什么：窗口已经加高，内容只是正好这么高
        assertFalse(wrap.fillsTallWindow(ShotPlan.SCREEN_HEIGHT_DP * ShotPlan.PX_PER_DP))
        assertFalse(wrap.fillsTallWindow(windowPx - 1))
        assertTrue(wrap.fillsTallWindow(windowPx))

        // 写了高度的内容就是那么高，写了设备的窗口是设备的屏幕：都不加高窗口，也不按图高判断
        val sized = ShotSpec(ShotConfig.PHONE, 411, 844, 1f)
        val device = ShotSpec(ShotConfig.DECLARED, 0, 0, 1f, "id:pixel_5")
        assertFalse(sized.tallWindow)
        assertFalse(device.tallWindow)
        assertFalse(sized.fillsTallWindow(windowPx))
        assertFalse(device.fillsTallWindow(windowPx))
    }

    @Test
    fun `the png height comes from the file header`() {
        val png = File(temp.root, "shot.png")
        ImageIO.write(BufferedImage(3, 1828, BufferedImage.TYPE_INT_ARGB), "png", png)
        assertEquals(1828, ShotReport.pngHeight(png))

        val text = File(temp.root, "shot.txt").apply { writeText("not a png, just some plain text") }
        assertThrows(IllegalArgumentException::class.java) { ShotReport.pngHeight(text) }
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
    fun `shots as tall as the window are counted apart from the successes`() {
        val dir = File(temp.root, "shots")
        val report = ShotReport(dir) { 0L }
        report.record("phone:a.A.P", "预览 A", ShotReport.Outcome.SAVED, 120)
        report.record("declared:b.B.P", "预览 B", ShotReport.Outcome.FILLS_WINDOW, 60)

        val rows = File(dir, ShotReport.REPORT_FILE).readLines()
        assertEquals("图和窗口一样高（可能被压扁）", rows[2].substringBefore('\t'))
        assertEquals(
            "截图 2 张：成功 1，图和窗口一样高 1，跳过 0，失败 0。从第一张开始用时 0 分 0 秒。\n" +
                "图和窗口一样高的：没写高度的预览在 4000 dp 高的窗口里也放不下或撑满了窗口，最下面可能被压扁，" +
                "给预览写上 heightDp 再看，见 report.tsv。\n",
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

    private fun narrowHeight(height: Int) =
        ShotPlan.specs(PreviewCanvas(390, height, 1f, "")).single { it.config == ShotConfig.NARROW }.heightDp

    private fun <T : Throwable> T.withFrames(vararg classNames: String): T = apply {
        stackTrace = classNames.map { StackTraceElement(it, "call", it.substringAfterLast('.') + ".kt", 7) }.toTypedArray()
    }
}
