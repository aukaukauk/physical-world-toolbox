package dev.toolbox.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.components.AxisValues
import dev.toolbox.ui.components.BottomNavBar
import dev.toolbox.ui.components.BottomNavItem
import dev.toolbox.ui.components.CameraViewfinder
import dev.toolbox.ui.components.CategoryBanner
import dev.toolbox.ui.components.CategoryIcons
import dev.toolbox.ui.components.CategoryTile
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.DataReadingPanel
import dev.toolbox.ui.components.DataSourceRow
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordRow
import dev.toolbox.ui.components.RecordsHeader
import dev.toolbox.ui.components.ReferenceScale
import dev.toolbox.ui.components.ScaleMark
import dev.toolbox.ui.components.SearchButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SectionLabel
import dev.toolbox.ui.components.SectionTitle
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.components.SourcePill
import dev.toolbox.ui.components.Sparkline
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.SwatchPicker
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TileGrid
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolPill
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolTile
import dev.toolbox.ui.components.ToolTileStatus
import dev.toolbox.ui.components.ToolTopBar
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.ViewfinderOverlay
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * 组件展示页的 v2 部分：v2 设计稿新增和改过的组件。文字直接写在这里，不进 strings.xml
 * （组件自带的读屏文案和通用小标题除外，那些从 strings_ui.xml 取，顺便在这里验一遍）。
 */

/** 模拟一个三轴加速度计：静止时 Z ≈ 9.8，每 14 秒有一次敲击。和原型的公式一样。 */
private fun demoAccel(t: Double): FloatArray {
    val m = ((t % 14) + 14) % 14
    val b = 3 * exp(-(m - 9).pow(2) / 0.5) * sin(t * 18)
    val x = 0.21 + 0.05 * sin(t * 1.1) + 0.02 * sin(t * 5.3) + b
    val y = 0.08 + 0.05 * sin(t * 0.8 + 1) + 0.02 * sin(t * 4.7)
    val z = 9.80 + 0.04 * sin(t * 0.9 + 2) + 0.02 * sin(t * 6.1) - b * 0.6
    return floatArrayOf(x.toFloat(), y.toFloat(), z.toFloat(), sqrt(x * x + y * y + z * z).toFloat())
}

private fun signed(v: Float, digits: Int = 2): String = (if (v >= 0) "+" else "−") + "%.${digits}f".format(abs(v))

/** 持续往缓冲里写模拟读数，50 Hz。 */
@Composable
private fun rememberDemoAccelBuffer(): TimeSeriesBuffer {
    val buffer = remember { TimeSeriesBuffer(capacity = 600, lineCount = 4) }
    LaunchedEffect(buffer) {
        val start = System.currentTimeMillis()
        while (true) {
            val now = System.currentTimeMillis()
            buffer.add(now, demoAccel((now - start) / 1000.0))
            delay(20)
        }
    }
    return buffer
}

@Composable
internal fun V2Sections() {
    val colors = ToolboxTheme.colors
    val type = ToolboxTheme.typography
    val cats = ToolboxTheme.categories

    Text("v2 设计稿", style = type.displayTitle, color = colors.ink)

    Section("图标") {
        Text("分类图标 36 dp（首页色块），线宽 3.6", style = type.label, color = colors.inkSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CategoryIcons.all.forEachIndexed { i, icon -> IconSwatch(icon, cats.all[i].container, 36) }
        }
        Text("导航 / 操作 22 dp", style = type.label, color = colors.inkSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                ToolboxIcons.Back, ToolboxIcons.Info, ToolboxIcons.Search, ToolboxIcons.Close, ToolboxIcons.Plus,
                ToolboxIcons.Minus, ToolboxIcons.NavTools, ToolboxIcons.NavSources, ToolboxIcons.NavRecords, ToolboxIcons.Export,
            ).forEach { IconSwatch(it, colors.card, 22) }
        }
        Text("数据源 20 dp（稿里没有，按同一套线条补画）", style = type.label, color = colors.inkSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                SourceIcons.Accelerometer, SourceIcons.LinearAcceleration, SourceIcons.Gravity, SourceIcons.Gyroscope,
                SourceIcons.RotationVector, SourceIcons.MagneticField, SourceIcons.Light, SourceIcons.Pressure,
                SourceIcons.Proximity, SourceIcons.Microphone, SourceIcons.Gnss, SourceIcons.Cellular,
                SourceIcons.Wifi, SourceIcons.Bluetooth, SourceIcons.StepCounter, SourceIcons.Battery, SourceIcons.Sensor,
            ).forEach { IconSwatch(it, colors.card, 20) }
        }
    }

    Section("分类色块 v2 + 分类页头部") {
        ReadingCardRow {
            CategoryTile("光与色", "8 个工具", cats.light, CategoryIcons.Light, {})
            CategoryTile("声音", "10 个工具", cats.sound, CategoryIcons.Sound, {})
        }
        ReadingCardRow {
            CategoryTile("运动与姿态", "10 个工具", cats.motion, CategoryIcons.Motion, {})
            CategoryTile("位置与导航", "12 个工具", cats.position, CategoryIcons.Position, {})
        }
        ReadingCardRow {
            CategoryTile("无线信号", "24 个工具", cats.wireless, CategoryIcons.Wireless, {})
            CategoryTile("其他工具", "5 个工具", cats.other, CategoryIcons.Other, {})
        }
        CategoryTile("设备本体", "3 个工具", cats.device, CategoryIcons.Device, {}, Modifier.fillMaxWidth(), wide = true)
        CategoryBanner("光与色", "8 个工具 · 5 个测量，3 个发出", cats.light, CategoryIcons.Light)
    }

    Section("工具卡 v2 · 标签 · 药丸") {
        val t = rememberTicker()
        val lux = { "%.0f lx".format(318 + 9 * sin(t * 0.4)) }
        SectionTitle("测量", tag = "用摄像头的需要相机权限")
        // 单数张：最后一张横跨整行，换成横排版式
        TileGrid(itemCount = 7, widenLast = true) { i ->
            when (i) {
                0 -> ToolTile("测光表", "", {}, liveValue = lux, accentColor = cats.light.container, wide = isWide)
                1 -> ToolTile("取色", "相机取色，HEX / RGB / HSL", {}, wide = isWide)
                2 -> ToolTile("AR 测量", "距离、面积", {}, requirement = "需 ARCore", wide = isWide)
                3 -> ToolTile("Wi-Fi RTT 测距", "", {}, requirement = "需路由器支持 802.11mc", wide = isWide)
                4 -> ToolTile("频闪检测", "灯和屏幕的 PWM", {}, status = ToolTileStatus.Todo, statusLabel = "待做", wide = isWide)
                5 -> ToolTile("UWB 测距", "要对端设备", {}, status = ToolTileStatus.Unsupported, statusLabel = "本机不支持", wide = isWide)
                else -> ToolTile("节拍器", "声音或振动", {}, status = ToolTileStatus.Todo, statusLabel = "待做", wide = isWide)
            }
        }
        Text("横跨整行的另外几种：深色实时卡、可点的白卡、带硬件要求标签", style = type.label, color = colors.inkSecondary)
        ToolTile("测光表", "", {}, liveValue = lux, accentColor = cats.light.container, wide = true)
        ToolTile("频闪检测", "灯和屏幕的 PWM", {}, wide = true)
        ToolTile("AR 测量", "距离、面积", {}, requirement = "需 ARCore", status = ToolTileStatus.Unsupported, statusLabel = "本机不支持", wide = true)
        SectionTitle("背后的数据源", tag = "原始读数")
        PillRow {
            SourcePill("加速度计", {}, dotColor = cats.motion.container)
            SourcePill("线性加速度", {}, dotColor = cats.motion.container)
            SourcePill("陀螺仪", {}, dotColor = cats.motion.container)
            SourcePill("旋转向量", {}, dotColor = cats.motion.container)
            SourcePill("气压计", {}, dotColor = cats.motion.container, enabled = false, disabledReason = "本机没有")
            SourcePill("GNSS 观测量", {}, dotColor = cats.motion.container, enabled = false, disabledReason = "待做")
        }
        PillRow(label = "用到它的工具") {
            ToolPill("G 值仪表", cats.motion.container, {})
            ToolPill("水平仪", cats.motion.container, {})
            ToolPill("振动频谱", cats.motion.container, {}, statusLabel = "待做")
            ToolPill("AR 测量", cats.other.container, {}, statusLabel = "本机不支持")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tag("不需要权限")
            Tag("机型少", compact = true)
        }
    }

    Section("数据源列表行 · 迷你曲线") {
        val buffer = rememberDemoAccelBuffer()
        val sparkBuffer = remember { TimeSeriesBuffer(capacity = 16, lineCount = 1) }
        val t = rememberTicker()
        // 迷你曲线按原型每 0.45 秒一个点
        LaunchedEffect(sparkBuffer) {
            var k = 0
            while (true) {
                sparkBuffer.add(k.toLong(), (318 + 9 * (sin(k * 0.4 + 4) * 0.6 + sin(k * 1.08 + 12) * 0.4)).toFloat())
                k++
                delay(450)
            }
        }
        SectionLabel("这台手机上的数据源，原始读数，不做解读")
        DataSourceRow(
            "加速度计", { if (buffer.isEmpty) "—" else "%.2f".format(buffer.valueAt(3, buffer.size - 1)) }, "m/s²",
            cats.motion.container, {}, sparkline = { Sparkline(buffer, line = 3, maxPoints = 60) },
        )
        DataSourceRow("光线", { "%.0f".format(318 + 9 * sin(t * 0.4)) }, "lx", cats.light.container, {}, sparkline = { Sparkline(sparkBuffer) })
        DataSourceRow("麦克风", { "−41.6" }, "dBFS", cats.sound.container, {}, icon = SourceIcons.Microphone, sparkline = { Sparkline(listOf(-44f, -40f, -43f, -38f, -41f, -42f, -39f, -41.6f)) })
        DataSourceRow("qti.sensor.amd_lite Wakeup Significant Motion Detector（厂商私有，名称很长）", { "1" }, "", cats.device.container, {}, icon = SourceIcons.Sensor)
        DataSourceRow("厂商私有", { "3" }, "个", cats.device.container, {}, icon = SourceIcons.Sensor, sparkline = { Sparkline(List(16) { 3f }) })
        // 名称放不下一行时不画曲线（窄屏大字时更明显）
        DataSourceRow("线性加速度", { "1005.0" }, "hPa", cats.motion.container, {}, icon = SourceIcons.LinearAcceleration, sparkline = { Sparkline(sparkBuffer) })
        DataSourceRow("GNSS 观测量", "待做", cats.position.container, icon = SourceIcons.Gnss)
    }

    Section("记录页") {
        RecordsHeader("12 条记录 · 占用 3.4 MB", action = "全部导出 CSV")
        RecordRow("声级计", "今天 14:20 · 平均 52.4 dB", "2:13", cats.sound.container, {})
        RecordRow("卫星原始观测量", "今天 09:05 · RINEX · 23 颗", "18:40", cats.position.container, {})
        RecordRow("气压趋势", "11 月 30 日 · 1009–1014 hPa", "6:02:00", cats.position.container, {})
        Text("空状态", style = type.label, color = colors.inkSecondary)
        RecordsHeader("0 条记录")
        EmptyState("还没有记录", "在工具页点「录制」，录下的数据会出现在这里，可以导出成 CSV。")
    }

    Section("数据源详情页部件") {
        val buffer = rememberDemoAccelBuffer()
        val lines = ChartLines.threeAxisWithMagnitude
        DataReadingPanel(
            "合成值 |a|",
            { if (buffer.isEmpty) "—" else "%.2f".format(buffer.valueAt(3, buffer.size - 1)) },
            "m/s²",
        ) {
            AxisValues(listOf("X", "Y", "Z"), lines, {
                if (buffer.isEmpty) listOf("—", "—", "—") else (0..2).map { signed(buffer.valueAt(it, buffer.size - 1)) }
            })
        }
        ChartCard("最近 10 秒", legend = { ChartLegend("粗线是合成值 · 纵轴 −4 到 12 m/s²", line = lines[3]) }) {
            TimeSeriesChart(buffer, lines, "加速度计最近十秒的曲线", range = ChartRange.Fixed(-4f, 12f), referenceLines = listOf(0f))
        }
        ChartCard("自适应纵轴 + 刻度 + 参考线 9.81", legend = { ChartLegend("只画合成值") }) {
            TimeSeriesChart(
                buffer, listOf(ChartLines.primary.copy()), "合成值曲线",
                range = ChartRange.Auto(minSpan = 0.5f), referenceLines = listOf(9.81f), yLabels = { "%.1f".format(it).replace('-', '−') },
            )
        }
        val empty = remember { TimeSeriesBuffer(10) }
        ChartCard("空数据", legend = { ChartLegend("纵轴 0 到 600 lx") }) {
            TimeSeriesChart(empty, listOf(ChartLines.primary), "光线传感器最近十秒的曲线", range = ChartRange.Fixed(0f, 600f))
        }
        NoteBar("手机静止时，合成值约等于重力加速度 9.81 m/s²。", label = stringResource(R.string.ui_note_reference)) {
            ReferenceScale(
                position = { if (buffer.isEmpty) null else buffer.valueAt(3, buffer.size - 1) / 20f },
                band = 0.465f..0.515f,
                marks = listOf(ScaleMark(0f, "0"), ScaleMark(0.49f, "9.81"), ScaleMark(1f, "20")),
            )
        }
        KeyValueGrid(
            listOf(
                KeyValue("型号", "LSM6DSO"), KeyValue("量程", "±78.5 m/s²"), KeyValue("分辨率", "0.0024 m/s²"),
                KeyValue("实际采样率", "200 Hz"), KeyValue("功耗", "0.17 mA"), KeyValue("类型", "硬件传感器"),
            ),
        )
        // 长的值（型号、厂商）独占一行；角度单位紧贴数字；数值一栏放得下最长的值
        KeyValueGrid(
            listOf(
                KeyValue("型号", "xiaomi.sensor.aod.ambient_light_and_proximity_fusion Non-wakeup", wide = true),
                KeyValue("厂商", "The Android Open Source Project", wide = true),
                KeyValue("量程", "360°"), KeyValue("分辨率", "0.1°"), KeyValue("类型", "厂商私有"),
            ),
        )
        DataReadingPanel("方位", { "247.5" }, "°") {
            AxisValues(listOf("X", "Y", "Z"), ChartLines.threeAxisWithMagnitude, { listOf("+247.5", "−12.25", "+0.5") })
        }
        ToolTopBar("xiaomi.sensor.aod.ambient_light_and_proximity_fusion Non-wakeup", {}, "返回", onInfo = {}, infoContentDescription = "说明")
        ReadingCardRow {
            ReadingCard("RGB", "94 107 140", size = ReadingCardSize.Compact)
            ReadingCard("HSL", "222 19 46", size = ReadingCardSize.Compact)
            ReadingCard("亮度", "42%", size = ReadingCardSize.Compact)
        }
    }

    Section("说明条") {
        NoteBar("按反射式测光常数 K = 12.5 换算，适合均匀的中灰场景。", label = stringResource(R.string.ui_note_reference))
        NoteBar("快速闪光可能诱发光敏性癫痫。有相关病史的人不要使用。", label = stringResource(R.string.ui_note_caution), tone = NoteTone.Caution)
        NoteBar("把手机贴在转轴上，调到画面看起来静止。", label = stringResource(R.string.ui_note_usage))
        NoteBar("EV = log₂(N² / t)，N 是光圈，t 是快门秒数。", label = stringResource(R.string.ui_note_formula))
        NoteBar("闪光灯一般只能到 15 Hz 左右。", label = stringResource(R.string.ui_note_limit))
    }

    Section("控件：选项组 · 步进器 · 色块") {
        var iso by remember { mutableIntStateOf(0) }
        var src by remember { mutableIntStateOf(0) }
        var fIndex by remember { mutableIntStateOf(2) }
        var hz by remember { mutableFloatStateOf(12f) }
        var swatch by remember { mutableIntStateOf(0) }
        var brightness by remember { mutableIntStateOf(100) }
        val stops = listOf(1.4f, 2f, 2.8f, 4f, 5.6f, 8f, 11f, 16f)
        ControlCard(title = "ISO") { OptionGroup(listOf("100", "200", "400", "800"), iso, { iso = it }) }
        ControlCard(title = "光源") { OptionGroup(listOf("闪光灯", "屏幕"), src, { src = it }) }
        ControlCard {
            StepperRow(
                "%.1f".format(stops[fIndex]), "光圈 f 值（长按连续）",
                onDecrement = { fIndex = (fIndex - 1).coerceAtLeast(0) },
                onIncrement = { fIndex = (fIndex + 1).coerceAtMost(stops.lastIndex) },
                canDecrement = fIndex > 0, canIncrement = fIndex < stops.lastIndex,
            )
        }
        InstrumentPanel(cats.light.container) {
            StatusChip(if (src == 0) "闪光灯" else "屏幕")
            StepperRow(
                "%.1f".format(hz), "Hz · %d 次/分".format((hz * 60).toInt()),
                onDecrement = { hz = (hz - 0.5f).coerceAtLeast(0.5f) },
                onIncrement = { hz = (hz + 0.5f).coerceAtMost(60f) },
                canDecrement = hz > 0.5f, canIncrement = hz < 60f,
                valueStyle = type.readingStepperLarge, captionColor = cats.light.onContainerSecondary,
            )
        }
        val palette = DemoPalette
        ControlCard(title = "预设") {
            SwatchPicker(palette.map { it.second }, swatch, { swatch = it }, palette.map { it.first })
        }
        ControlCard {
            StepperRow(
                "$brightness%", "亮度",
                onDecrement = { brightness = (brightness - 10).coerceAtLeast(10) },
                onIncrement = { brightness = (brightness + 10).coerceAtMost(100) },
                canDecrement = brightness > 10, canIncrement = brightness < 100,
            )
        }
        ReadingCardRow {
            ReadingCard("RGB", "94 141 181", size = ReadingCardSize.Compact)
            ReadingCard("HSL", "208 38 54", size = ReadingCardSize.Compact)
            ReadingCard("亮度", "52%", size = ReadingCardSize.Compact)
        }
    }

    Section("相机取景框") {
        InstrumentPanel(cats.light.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CameraViewfinder(label = "相机画面", overlay = ViewfinderOverlay.SampleRing { Color(0xFF5E8DB5) })
        }
        InstrumentPanel(cats.light.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusChip("检测到 100 Hz 闪烁")
            CameraViewfinder(height = 200.dp, label = "相机画面", overlay = ViewfinderOverlay.Crosshair)
            HeroReading("100.2", "Hz", style = type.readingPanelCompact)
        }
    }

    Section("底部导航栏") {
        var tab by remember { mutableIntStateOf(0) }
        Box(
            Modifier
                .fillMaxWidth()
                .height(120.dp)
                .background(colors.track, ToolboxTheme.shapes.card),
        ) {
            BottomNavBar(navItems(), tab, { tab = it }, Modifier.align(Alignment.BottomCenter))
        }
    }
}

private val DemoPalette = listOf(
    "白" to Color(0xFFFFFFFF), "红" to Color(0xFFFF3B30), "绿" to Color(0xFF34C759), "蓝" to Color(0xFF0A84FF),
    "黄" to Color(0xFFFFD60A), "橙" to Color(0xFFFF9F0A), "紫" to Color(0xFFBF5AF2), "青" to Color(0xFF64D2FF),
    "灰" to Color(0xFF8E8E93), "黑" to Color(0xFF1C1C1E), "粉" to Color(0xFFFFB3C1), "棕" to Color(0xFFA2845E),
)

@Composable
private fun navItems() = listOf(
    BottomNavItem("工具", ToolboxIcons.NavTools),
    BottomNavItem("数据源", ToolboxIcons.NavSources),
    BottomNavItem("记录", ToolboxIcons.NavRecords),
)

@Composable
private fun IconSwatch(icon: ImageVector, bg: Color, sizeDp: Int) {
    Box(
        Modifier
            .background(bg, ToolboxTheme.shapes.row)
            .padding(10.dp),
    ) {
        Icon(icon, null, tint = ToolboxTheme.colors.ink, modifier = Modifier.size(sizeDp.dp))
    }
}

/** v2 示例工具页：曝光计算的版式，块间距 12，说明卡用发出 / 测量通用的小标题。 */
@Composable
internal fun DemoExposureScreen(onBack: () -> Unit) {
    var info by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var iso by remember { mutableIntStateOf(0) }
    var fIndex by remember { mutableIntStateOf(3) }
    val stops = listOf(1.4f, 2f, 2.8f, 4f, 5.6f, 8f, 11f, 16f)
    val isos = listOf(100, 200, 400, 800)
    val light = ToolboxTheme.categories.light
    val type = ToolboxTheme.typography
    val t = rememberTicker()
    val lx = 318 + 9 * sin(t * 0.4)
    val f = stops[fIndex]
    val shutter = f * f * 12.5 / (lx * isos[iso] / 100.0) / 100
    val shutterText = if (shutter >= 1) "%.0f".format(shutter) else "1/%.0f".format(1 / shutter)
    ToolScaffold(
        title = "曝光计算",
        onBack = onBack,
        backContentDescription = "返回",
        onInfo = { info = true },
        infoContentDescription = "查看说明卡",
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        if (running) "已锁定 · 点击继续" else "锁定读数", { running = !running }, active = running,
                        activeContainerColor = light.container, activeContentColor = ToolboxTheme.colors.ink,
                    )
                },
                secondary = { SecondaryActionButton("原始数据", {}) },
            )
        },
        overlay = {
            InfoSheet(
                visible = info,
                onDismiss = { info = false },
                accentColor = light.container,
                title = "说明卡",
                closeContentDescription = "关闭说明卡",
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), "按当前照度算出合适的快门速度。"),
                    InfoSheetRow(stringResource(R.string.ui_info_range), "EV −2 到 18。"),
                    InfoSheetRow(stringResource(R.string.ui_info_error), "照度受屏幕亮度影响，结果约 ±1 档。"),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), "逆光，或场景明暗差别很大时。"),
                    // 发出类工具的另外两个小标题，这里一并展示
                    InfoSheetRow(stringResource(R.string.ui_info_does), "（发出类工具用这个代替「能测什么」）"),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), "（发出类工具用这个代替「误差」）"),
                ),
            )
        },
    ) {
        InstrumentPanel(light.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusChip("ISO ${isos[iso]} · f/${"%.1f".format(f)}")
            HeroReading(shutterText, "s", style = type.readingPanel)
            Text("EV %.1f · 照度 %.0f lx".format(log2(lx * isos[iso] / 100 / 2.5), lx), style = type.bodyStrong, color = light.onContainerSecondary)
        }
        ControlCard(title = "ISO") { OptionGroup(isos.map { it.toString() }, iso, { iso = it }) }
        ControlCard {
            StepperRow(
                "%.1f".format(f), "光圈 f 值",
                onDecrement = { fIndex = (fIndex - 1).coerceAtLeast(0) },
                onIncrement = { fIndex = (fIndex + 1).coerceAtMost(stops.lastIndex) },
                canDecrement = fIndex > 0, canIncrement = fIndex < stops.lastIndex,
            )
        }
        NoteBar("按反射式测光常数 K = 12.5 换算，适合均匀的中灰场景。", label = stringResource(R.string.ui_note_reference))
    }
}

private fun log2(x: Double) = kotlin.math.ln(x) / kotlin.math.ln(2.0)

/** v2 示例首页：三个页签 + 底部导航栏，看导航栏浮在可滚动内容上方、手势条避让。 */
@Composable
internal fun DemoHomeScreen() {
    var tab by remember { mutableIntStateOf(0) }
    var seg by remember { mutableIntStateOf(0) }
    val colors = ToolboxTheme.colors
    val cats = ToolboxTheme.categories
    val type = ToolboxTheme.typography
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 8.dp)
                .padding(bottom = ToolboxDimens.BottomNavClearance),
            verticalArrangement = Arrangement.spacedBy(ToolboxDimens.HomeSectionGap),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (tab == 2) "记录" else "工具箱", style = type.displayTitle, color = colors.ink, modifier = Modifier.weight(1f))
                SearchButton({}, "搜索工具")
            }
            if (tab != 2) SegmentedToggle(listOf("工具", "数据源"), if (tab == 1) 1 else seg, { seg = it; tab = it })
            when (tab) {
                0 -> {
                    SectionLabel("常用 · 实时读数", live = true)
                    ReadingCardRow {
                        ReadingCard("测光表", "318", caption = "lx", onClick = {})
                        ReadingCard("声级计", "46.2", caption = "dB · 未校准", onClick = {})
                        ReadingCard("水平仪", "0.6°", caption = "倾角", onClick = {})
                    }
                    val tiles = listOf(
                        Triple("光与色", cats.light, CategoryIcons.Light), Triple("声音", cats.sound, CategoryIcons.Sound),
                        Triple("运动与姿态", cats.motion, CategoryIcons.Motion), Triple("位置与导航", cats.position, CategoryIcons.Position),
                        Triple("无线信号", cats.wireless, CategoryIcons.Wireless), Triple("其他工具", cats.other, CategoryIcons.Other),
                    )
                    tiles.chunked(2).forEach { row ->
                        ReadingCardRow { row.forEach { (n, c, i) -> CategoryTile(n, "9 个工具", c, i, {}) } }
                    }
                    CategoryTile("设备本体", "3 个工具", cats.device, CategoryIcons.Device, {}, Modifier.fillMaxWidth(), wide = true)
                }
                1 -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionLabel("这台手机上的数据源，原始读数，不做解读")
                    listOf(
                        Triple("加速度计", cats.motion, "m/s²"), Triple("陀螺仪", cats.motion, "rad/s"), Triple("磁力计", cats.position, "μT"),
                        Triple("光线", cats.light, "lx"), Triple("气压计", cats.position, "hPa"), Triple("麦克风", cats.sound, "dBFS"),
                        Triple("GNSS 观测量", cats.position, "条"), Triple("蜂窝", cats.wireless, "dBm"), Triple("Wi-Fi", cats.wireless, "dBm"),
                        Triple("厂商私有", cats.device, "个"),
                    ).forEachIndexed { k, (n, c, u) ->
                        DataSourceRow(n, { "%.1f".format(10 + k * 3.3) }, u, c.container, {}, sparkline = {
                            Sparkline(List(16) { (sin(it * (0.4 + k * 0.1)) * 0.6 + sin(it * 1.1 + k)).toFloat() })
                        })
                    }
                }
                else -> {
                    RecordsHeader("0 条记录")
                    EmptyState("还没有记录", "在工具页点「录制」，录下的数据会出现在这里，可以导出成 CSV。")
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        BottomNavBar(navItems(), tab, { tab = it; if (it < 2) seg = it }, Modifier.align(Alignment.BottomCenter))
    }
}
