package dev.toolbox.rules

import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.nav.Routes
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * 架构与生命周期约束测试：锁定导航登记、数据流节拍、硬件生命周期配对、录制列键名与清单契约。
 */
class ArchitectureRulesTest {

    private val featureSrc = File("src/main/java/dev/toolbox/feature")
    private val navHostFile = File("src/main/java/dev/toolbox/core/nav/ToolboxNavHost.kt")
    private val routesFile = File("src/main/java/dev/toolbox/core/nav/Routes.kt")
    private val manifestFile = File("src/main/AndroidManifest.xml")

    @Test
    fun `nav host wraps routes with local transition composable and registers every tool`() {
        val navHost = stripComments(navHostFile.readText())
        assertFalse(
            "ToolboxNavHost 不应导入 androidx.navigation.compose.composable，必须使用本包的转场包装",
            navHost.contains("androidx.navigation.compose.composable"),
        )
        // 从 Routes.kt 反查每个常量值对应的常量名，确保每个已实现工具都在导航图里注册了 composable(Routes.XXX)
        val constRegex = Regex("""const\s+val\s+([A-Z0-9_]+)\s*=\s*"([^"]+)"""")
        val valueToConst = constRegex.findAll(stripComments(routesFile.readText()))
            .associate { it.groupValues[2] to it.groupValues[1] }

        val missing = mutableListOf<String>()
        for (tool in ToolCatalog.all) {
            val route = Routes.toolRoute(tool.id)
            val constName = valueToConst[route]
            if (constName == null) {
                missing += "${tool.id}: Routes 中未找到对应路由常量 ($route)"
                continue
            }
            val registered = Regex("""composable\s*\(\s*Routes\.$constName\b""").containsMatchIn(navHost)
            if (tool.implemented && !registered) {
                missing += "${tool.id} (Routes.$constName) 已标记 implemented = true 但未注册到 ToolboxNavHost"
            }
        }
        assertTrue("导航图缺少已实现工具的注册：\n${missing.joinToString("\n")}", missing.isEmpty())
    }

    @Test
    fun `feature flows avoid fixed sample intervals, unapproved eager sharing and direct SensorManager`() {
        val sampleRx = Regex("""\.sample\s*\(""")
        val eagerRx = Regex("""SharingStarted\.Eagerly""")
        val sensorRx = Regex("""\bSensorManager\b""")
        val violations = mutableListOf<String>()

        for (file in ktFiles(featureSrc)) {
            val path = file.path.replace('\\', '/')
            stripComments(file.readText()).lines().forEachIndexed { idx, line ->
                if (sampleRx.containsMatchIn(line)) {
                    violations += "$path:${idx + 1} 禁止使用 Flow.sample(...)，请改用 perFrame()/smoothPerFrame()"
                }
                if (eagerRx.containsMatchIn(line)) {
                    violations += "$path:${idx + 1} 禁止使用 SharingStarted.Eagerly，请改用 stateInScreen(...)"
                }
                if (sensorRx.containsMatchIn(line)) {
                    violations += "$path:${idx + 1} 禁止直接调用 SensorManager，请改用 DataSources / HardwareInventory"
                }
            }
        }
        assertTrue("数据流与硬件访问约束失败：\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    // Android 10 的 LocationListener 里开关位置信息的两个方法没有默认实现，只写 onLocationChanged 的话，用户一关位置信息就闪退
    @Test
    fun `location listeners use the compat interface`() {
        val offenders = ktFiles(File("src/main/java")).filter { Regex("""\bandroid\.location\.LocationListener\b""").containsMatchIn(stripComments(it.readText())) }
        assertTrue("请改用 LocationListenerCompat：\n${offenders.joinToString("\n") { it.path }}", offenders.isEmpty())
    }

    @Test
    fun `recorder and audio output owners pair teardown and lifecycle hooks`() {
        val violations = mutableListOf<String>()
        for (file in ktFiles(featureSrc)) {
            val path = file.path.replace('\\', '/')
            val code = stripComments(file.readText())
            val dir = file.parentFile ?: continue
            val siblingCode = ktFiles(dir).joinToString("\n") { stripComments(it.readText()) }

            if (Regex("""\b(Recorder|elapsedRealtimeRecorder)\s*\(""").containsMatchIn(code)) {
                if (!code.contains(".close()")) {
                    violations += "$path: 创建了 Recorder 但未调用 close()"
                }
                // 离开、锁屏接着录：ViewModel 是 RecordingPage、用 recordingViewModel 取；录不了后台的（相机）离开就停
                val hook = if (code.contains("RecordingPage")) "recordingViewModel" else "StopRecordingWhenHidden"
                if (!siblingCode.contains(hook)) {
                    violations += "$path: 创建了 Recorder 但同包界面未调用 $hook"
                }
            }
            if (Regex("""\bAudioOutput\s*\(""").containsMatchIn(code)) {
                if (!code.contains(".release()")) {
                    violations += "$path: 创建了 AudioOutput 但未调用 release()"
                }
                if (!siblingCode.contains("AudioPageEffects")) {
                    violations += "$path: 创建了 AudioOutput 但同包界面未调用 AudioPageEffects"
                }
            }
        }
        assertTrue("硬件/录制生命周期配对检查失败：\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun `recording column keys are valid lowercase identifiers and unique per file`() {
        val colRx = Regex("""RecordColumn\s*\(\s*(?:key\s*=\s*)?"([^"$]+)"""")
        val validKey = Regex("""^[a-z0-9_]+$""")
        val violations = mutableListOf<String>()
        for (file in ktFiles(featureSrc)) {
            val keys = colRx.findAll(stripComments(file.readText())).map { it.groupValues[1] }.toList()
            if (keys.isEmpty()) continue
            val seen = mutableSetOf<String>()
            for (key in keys) {
                if (!validKey.matches(key)) {
                    violations += "${file.path}: 非法录制列 key \"$key\"（只允许小写字母、数字和下划线）"
                }
                if (!seen.add(key)) {
                    violations += "${file.path}: 重复录制列 key \"$key\""
                }
            }
        }
        assertTrue("录制列定义检查失败：\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun `manifest enforces offline, non-predictive back, portrait lock, optional features and the two known services`() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
        val androidNs = "http://schemas.android.com/apk/res/android"
        fun Element.androidAttr(name: String): String = getAttribute("android:$name").ifEmpty { getAttributeNS(androidNs, name) }

        val forbiddenPermissions = setOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.READ_PHONE_STATE",
        )
        val permissions = doc.getElementsByTagName("uses-permission")
        for (i in 0 until permissions.length) {
            val name = (permissions.item(i) as Element).androidAttr("name")
            assertFalse("清单禁止声明权限 $name", name in forbiddenPermissions)
        }

        val features = doc.getElementsByTagName("uses-feature")
        assertTrue("清单应声明可选硬件特性", features.length > 0)
        for (i in 0 until features.length) {
            val elem = features.item(i) as Element
            assertEquals(
                "硬件特性 ${elem.androidAttr("name")} 必须标记 android:required=\"false\"",
                "false",
                elem.androidAttr("required"),
            )
        }

        val application = doc.getElementsByTagName("application").item(0) as Element
        assertEquals(
            "应用必须保持关闭预测性返回",
            "false",
            application.androidAttr("enableOnBackInvokedCallback"),
        )

        val activities = doc.getElementsByTagName("activity")
        var mainActivityFound = false
        for (i in 0 until activities.length) {
            val act = activities.item(i) as Element
            if (act.androidAttr("name").endsWith("MainActivity")) {
                mainActivityFound = true
                assertEquals("MainActivity 必须锁定竖屏", "portrait", act.androidAttr("screenOrientation"))
            }
        }
        assertTrue("清单中未找到 MainActivity", mainActivityFound)

        val services = doc.getElementsByTagName("service")
        val byName = (0 until services.length).map { services.item(it) as Element }.associateBy { it.androidAttr("name").substringAfterLast('.') }
        assertEquals("应用只允许卡模拟和后台录制两个 Service", setOf("TagEmulationService", "RecordingService"), byName.keys)
        assertEquals("android.permission.BIND_NFC_SERVICE", byName.getValue("TagEmulationService").androidAttr("permission"))
        val recording = byName.getValue("RecordingService")
        assertEquals("后台录制的服务不对外开放", "false", recording.androidAttr("exported"))
        assertEquals("specialUse|microphone|location", recording.androidAttr("foregroundServiceType"))
    }

    private fun ktFiles(dir: File): List<File> =
        dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()
}
