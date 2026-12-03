package dev.toolbox.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.components.BackButton
import dev.toolbox.ui.components.CategoryTile
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.CircleIconButton
import dev.toolbox.ui.components.CompassNeedleGlyph
import dev.toolbox.ui.components.DriftingDotGlyph
import dev.toolbox.ui.components.EqualizerBarsGlyph
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoButton
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.LiveDot
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.PulseDotGlyph
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SearchButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SectionLabel
import dev.toolbox.ui.components.SectionTitle
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SignalBarsGlyph
import dev.toolbox.ui.components.SpinningSquareGlyph
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwayingAngleGlyph
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.CategoryColor
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberSystemReducedMotion
import kotlinx.coroutines.delay
import kotlin.math.sin

/**
 * 设计系统的组件展示页（只在 debug 包里）。把所有颜色、字体、形状、动效和组件摆在一页上，
 * 用来在真机 / 模拟器上和网页原型逐项对照。文字直接写在这里，不进 strings.xml。
 */
class GalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { GalleryApp() }
    }
}

@Composable
private fun GalleryApp() {
    val system = rememberSystemReducedMotion()
    // 0 = 跟随系统，1 = 强制关闭动画
    var motionMode by remember { mutableIntStateOf(0) }
    // 0 = 组件页，1 = v0.0.1 示例工具页，2 = v2 示例工具页，3 = v2 示例首页
    var screen by remember { mutableIntStateOf(0) }
    ToolboxTheme(reducedMotion = system || motionMode == 1) {
        if (screen != 0) BackHandler { screen = 0 }
        when (screen) {
            1 -> DemoToolScreen(onBack = { screen = 0 })
            2 -> DemoExposureScreen(onBack = { screen = 0 })
            3 -> DemoHomeScreen()
            else -> GalleryScreen(
                systemReduced = system,
                motionMode = motionMode,
                onMotionMode = { motionMode = it },
                onOpenDemo = { screen = 1 },
                onOpenDemo2 = { screen = 2 },
                onOpenHome = { screen = 3 },
            )
        }
    }
}

@Composable
private fun GalleryScreen(
    systemReduced: Boolean,
    motionMode: Int,
    onMotionMode: (Int) -> Unit,
    onOpenDemo: () -> Unit,
    onOpenDemo2: () -> Unit = {},
    onOpenHome: () -> Unit = {},
) {
    val colors = ToolboxTheme.colors
    val type = ToolboxTheme.typography
    val cats = ToolboxTheme.categories
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(ToolboxDimens.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(ToolboxDimens.HomeSectionGap),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("组件", style = type.displayTitle, color = colors.ink, modifier = Modifier.weight(1f))
            SearchButton(onClick = {}, contentDescription = "搜索（展示用）")
        }

        Section("动效") {
            Text(
                if (systemReduced) "系统已关闭动画：全部动画停用" else "系统动画开启",
                style = type.note,
                color = colors.inkSecondary,
            )
            SegmentedToggle(
                labels = listOf("跟随系统", "强制关闭动画"),
                selectedIndex = motionMode,
                onSelect = onMotionMode,
            )
            MotionDemo()
        }

        Section("颜色") {
            ColorSwatch("background", colors.background, colors.ink)
            ColorSwatch("card", colors.card, colors.ink)
            ColorSwatch("ink", colors.ink, colors.onInk)
            ColorSwatch("inkSecondary（白上）", colors.card, colors.inkSecondary, showText = colors.inkSecondary)
            ColorSwatch("onInkSecondary（深上）", colors.ink, colors.onInkSecondary, showText = colors.onInkSecondary)
            ColorSwatch("track", colors.track, colors.ink)
            ColorSwatch("alert", colors.alert, colors.onAlert)
            ColorSwatch("viewfinder / onViewfinder", colors.viewfinder, colors.onViewfinder)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(colors.seriesX, colors.seriesY, colors.seriesZ, colors.referenceBand, colors.trackOnInk).forEach {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(28.dp)
                            .clip(ToolboxTheme.shapes.pill)
                            .background(it),
                    )
                }
            }
            Text("图形色：seriesX · seriesY · seriesZ · referenceBand · trackOnInk", style = type.label, color = colors.inkSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(colors.meterOff, colors.guide, colors.scaleTrack, colors.barInactive).forEach {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(28.dp)
                            .clip(ToolboxTheme.shapes.pill)
                            .background(cats.sound.container)
                            .padding(6.dp)
                            .clip(ToolboxTheme.shapes.pill)
                            .background(it),
                    )
                }
            }
            Text("图形色：meterOff · guide · scaleTrack · barInactive", style = type.label, color = colors.inkSecondary)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(ToolboxTheme.shapes.card)
                    .background(colors.dimBackground)
                    .padding(16.dp),
            ) {
                Column {
                    HeroReading("318", "lux", style = type.readingStat.copy(fontSize = type.readingCard.fontSize), color = colors.dimReading)
                    Text("压暗模式 · dimReading / dimHint", style = type.label, color = colors.dimHint)
                }
            }
        }

        Section("分类色") {
            listOf(
                "light · 光与色" to cats.light,
                "sound · 声音" to cats.sound,
                "motion · 运动与振动" to cats.motion,
                "size · 尺寸与角度" to cats.size,
                "position · 位置与导航" to cats.position,
                "wireless · 无线信号" to cats.wireless,
                "device · 设备本体" to cats.device,
            ).forEach { (name, c) -> CategorySwatch(name, c) }
        }

        Section("字体") {
            TypeSample("displayTitle 34/800", type.displayTitle, "工具箱")
            TypeSample("pageTitle 20/800", type.pageTitle, "卫星天空图")
            TypeSample("tileTitle 19/800", type.tileTitle, "尺寸与角度")
            TypeSample("sheetTitle 18/800", type.sheetTitle, "说明卡")
            TypeSample("primaryButton 17/800", type.primaryButton, "锁定读数")
            TypeSample("cardTitle 16/800", type.cardTitle, "频谱")
            TypeSample("secondaryButton 15/800", type.secondaryButton, "原始数据")
            TypeSample("segment 15/700", type.segment, "数据源")
            TypeSample("body 14/400", type.body, "麦克风收到的声音强度，以及各频段的分布。")
            TypeSample("bodyStrong 14/700", type.bodyStrong, "≈ 室内灯光")
            TypeSample("note 13/400", type.note, "数据源 加速度计 · 重力分量。")
            TypeSample("sectionLabel 13/700", type.sectionLabel, "常用 · 实时读数")
            TypeSample("label 12/600", type.label, "水平精度 m")
            TypeSample("chip 12/700", type.chip, "未校准 · 相对值")
            TypeSample("tag 11/700", type.tag, "需要麦克风权限")
            TypeSample("labelSmall 11/600", type.labelSmall, "实际采样率")
            TypeSample("navLabel 14/800", type.navLabel, "数据源")
            TypeSample("pillButton 13/800", type.pillButton, "全部导出 CSV")
            TypeSample("unitLarge 24/800", type.unitLarge, "dB lux")
            TypeSample("unitMedium 18/800", type.unitMedium, "m/s²")
            NumericSample("readingHero 104", type.readingHero, "1088")
            NumericSample("readingPanel 96", type.readingPanel, "5200")
            NumericSample("readingPanelCompact 80", type.readingPanelCompact, "100.2")
            NumericSample("readingDial 76", type.readingDial, "247°")
            NumericSample("readingStepperLarge 72", type.readingStepperLarge, "12.0")
            NumericSample("readingLarge 64", type.readingLarge, "47.3")
            NumericSample("readingHex 56", type.readingHex, "#5E8DB5")
            NumericSample("readingStepper 44", type.readingStepper, "5.6")
            NumericSample("readingCardLarge 30", type.readingCardLarge, "+1.2°")
            NumericSample("readingCard 28", type.readingCard, "−5.8°")
            NumericSample("readingStat 24", type.readingStat, "41.2")
            NumericSample("readingRow 18", type.readingRow, "1013.2")
            NumericSample("readingInline 16", type.readingInline, "6:02:00")
            NumericSample("numericLabel 14", type.numericLabel, "EV 7.0")
            NumericSample("numericCaption 12", type.numericCaption, "峰值 1.2 kHz")
            NumericSample("numericAxis 11", type.numericAxis, "20 Hz  200  2 k  20 kHz")
            Text("等宽数字：下面两行宽度应该相同", style = type.label, color = colors.inkSecondary)
            NumericText("111.1", style = type.readingCard)
            NumericText("888.8", style = type.readingCard)
        }

        Section("形状") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShapeSample("stage 44", ToolboxTheme.shapes.stage)
                ShapeSample("panel 36", ToolboxTheme.shapes.panel)
                ShapeSample("sheet 32", ToolboxTheme.shapes.sheet)
                ShapeSample("tile 28", ToolboxTheme.shapes.tile)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShapeSample("card 22", ToolboxTheme.shapes.card)
                ShapeSample("row 18", ToolboxTheme.shapes.row)
                ShapeSample("pillActive 20", ToolboxTheme.shapes.pillActive)
                ShapeSample("pill", ToolboxTheme.shapes.pill)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShapeSample("dataPanel 32", ToolboxTheme.shapes.dataPanel)
                ShapeSample("viewfinder 26", ToolboxTheme.shapes.viewfinder)
                ShapeSample("swatch 14", ToolboxTheme.shapes.swatch)
                Spacer(Modifier.weight(1f))
            }
        }

        Section("圆形图标按钮") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BackButton(onClick = {}, contentDescription = "返回")
                InfoButton(onClick = {}, contentDescription = "查看说明卡")
                SearchButton(onClick = {}, contentDescription = "搜索")
                CircleIconButton(
                    ToolboxIcons.Close, {}, "关闭",
                    containerColor = cats.sound.container, size = 44.dp,
                )
                CircleIconButton(ToolboxIcons.Info, {}, "不可用", enabled = false)
            }
        }

        Section("分段切换") {
            var a by remember { mutableIntStateOf(0) }
            var b by remember { mutableIntStateOf(0) }
            SegmentedToggle(listOf("工具", "数据源"), a, { a = it })
            SegmentedToggle(listOf("磁北", "真北"), b, { b = it })
            SegmentedToggle(listOf("磁北", "真北"), 0, {}, disabledIndices = setOf(1))
        }

        Section("状态标签") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusChip("未校准 · 相对值")
                StatusChip("需要麦克风权限", tone = ChipTone.Track)
            }
            StatusChip("附近有磁干扰，方向不可信", tone = ChipTone.Alert)
        }

        Section("读数卡") {
            val t = rememberTicker()
            ReadingCardRow {
                ReadingCard("倾角", "%.1f°".format(1.2 + sin(t * 0.7)), dark = true, size = ReadingCardSize.Large)
                ReadingCard("左右 X", "%+.1f°".format(0.8 * sin(t * 0.9)), size = ReadingCardSize.Large)
                ReadingCard("前后 Y", "−12.9°", size = ReadingCardSize.Large)
            }
            ReadingCardRow {
                ReadingCard("磁场 μT", "%.1f".format(47.3 + 0.6 * sin(t)), dark = true)
                ReadingCard("磁偏角", "−5.8°")
                ReadingCard("校准状态", "良好", numeric = false)
            }
            ReadingCardRow {
                ReadingCard("最小", "41.2", size = ReadingCardSize.Small)
                ReadingCard("平均", "46.0", size = ReadingCardSize.Small)
                ReadingCard("最大", "73.9", size = ReadingCardSize.Small)
            }
            ReadingCardRow {
                ReadingCard("测光表", "%.0f".format(318 + 9 * sin(t * 0.4)), caption = "lux", onClick = {})
                ReadingCard("水平仪", "0.6°", caption = "倾角", onClick = {})
                ReadingCard("指南针", "247°", caption = "西南", onClick = {})
            }
        }

        Section("主读数区") {
            val t = rememberTicker()
            val level = 46.2 + 8 * sin(t * 0.5) + 2 * sin(t * 2.3)
            InstrumentPanel(cats.sound.container) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    StatusChip("未校准 · 相对值")
                    Text("≈ 安静的办公室", style = type.sectionLabel, color = cats.sound.onContainerSecondary)
                }
                HeroReading("%.1f".format(level), "dB")
            }
            InstrumentPanel(cats.light.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip("可能受屏幕亮度影响")
                HeroReading("12.3k", "lux")
                Text("≈ 直射日光", style = type.bodyStrong, color = cats.light.onContainerSecondary)
            }
            var flat by remember { mutableStateOf(false) }
            val stageColor = if (flat) colors.ink else cats.size.container
            val mark = if (flat) cats.size.container else colors.ink
            InstrumentStage(stageColor, Modifier.pressable { flat = !flat }) {
                StatusChip(if (flat) "已水平" else "未水平", mark, stageColor, Modifier.align(Alignment.TopStart).padding(18.dp))
                val ring by animateDpAsState(if (flat) 84.dp * 1.18f else 84.dp, ToolboxTheme.motion.stateEmphasis(), label = "ring")
                Box(Modifier.size(ring).clip(CircleShape).background(mark.copy(alpha = 0.22f)))
                Text("点一下切换反色", style = type.label, color = mark, modifier = Modifier.align(Alignment.BottomCenter).padding(18.dp))
            }
        }

        Section("操作按钮") {
            var rec by remember { mutableStateOf(false) }
            var hold by remember { mutableStateOf(false) }
            ToolActionRow(
                primary = { PrimaryActionButton(if (rec) "停止 00:12" else "录制", { rec = !rec }, active = rec, recordDot = true) },
                secondary = { SecondaryActionButton("原始数据", {}) },
            )
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        if (hold) "已锁定 · 点击继续" else "锁定方向", { hold = !hold }, active = hold,
                        activeContainerColor = cats.position.container, activeContentColor = colors.ink,
                    )
                },
                secondary = { SecondaryActionButton("卫星天空图", {}) },
            )
            ToolActionRow(
                primary = { PrimaryActionButton("记录 RINEX", {}) },
                secondary = { SecondaryActionButton("原始观测量", {}, enabled = false) },
            )
        }

        Section("分类色块和小图形（旧首页用）") {
            SectionLabel("常用 · 实时读数", live = true)
            ReadingCardRow {
                CategoryTile("光与色", "9 个工具 · 测 / 发", cats.light, {}) { PulseDotGlyph() }
                CategoryTile("声音", "10 个工具 · 测 / 发", cats.sound, {}) { EqualizerBarsGlyph() }
            }
            ReadingCardRow {
                CategoryTile("运动与振动", "4 个工具", cats.motion, {}) { DriftingDotGlyph() }
                CategoryTile("尺寸与角度", "8 个工具", cats.size, {}) { SwayingAngleGlyph() }
            }
            ReadingCardRow {
                CategoryTile("位置与导航", "7 个工具", cats.position, {}) { CompassNeedleGlyph() }
                CategoryTile("无线信号", "6 个工具 · 测 / 发", cats.wireless, {}) { SignalBarsGlyph() }
            }
            CategoryTile("设备本体", "3 个工具 · 电池、USB、全部传感器", cats.device, {}, Modifier.fillMaxWidth(), wide = true) {
                SpinningSquareGlyph()
            }
            InstrumentPanel(cats.sound.container, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 22.dp, vertical = 20.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f)) {
                        Text("声音", style = type.displayTitle, color = colors.ink)
                        Text("10 个工具 · 7 个测量，3 个发出", style = type.sectionLabel.copy(fontWeight = type.label.fontWeight), color = cats.sound.onContainerSecondary)
                    }
                    EqualizerBarsGlyph(barCount = 5, barWidth = 8.dp, barGap = 5.dp, height = 52.dp)
                }
            }
        }

        Section("小节标签") {
            SectionLabel("常用 · 实时读数", live = true)
            SectionLabel("这台手机上的数据源，原始读数，不做解读")
            SectionTitle("测量", tag = "需要麦克风权限")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiveDot()
                Text("LiveDot 单独使用", style = type.label, color = colors.inkSecondary)
            }
        }

        Section("工具页骨架 + 说明卡") {
            PrimaryActionButton("打开示例工具页（v0.0.1 声级计）", onOpenDemo, Modifier.fillMaxWidth())
            SecondaryActionButton("打开示例工具页（v2 曝光计算）", { onOpenDemo2() }, Modifier.fillMaxWidth())
            SecondaryActionButton("打开示例首页（v2 底部导航）", { onOpenHome() }, Modifier.fillMaxWidth())
        }

        V2Sections()
        Spacer(Modifier.height(24.dp))
    }
}

/** 示例工具页：声级计的版式，读数在跳，可以打开说明卡。 */
@Composable
private fun DemoToolScreen(onBack: () -> Unit) {
    var info by remember { mutableStateOf(false) }
    var rec by remember { mutableStateOf(false) }
    val sound = ToolboxTheme.categories.sound
    val type = ToolboxTheme.typography
    val t = rememberTicker()
    val level = 46.2 + 8 * sin(t * 0.5) + 2 * sin(t * 2.3)
    ToolScaffold(
        title = "声级计",
        onBack = onBack,
        backContentDescription = "返回",
        onInfo = { info = true },
        infoContentDescription = "查看说明卡",
        bottomBar = {
            ToolActionRow(
                primary = { PrimaryActionButton(if (rec) "停止 00:12" else "录制", { rec = !rec }, active = rec, recordDot = true) },
                secondary = { SecondaryActionButton("原始数据", {}) },
            )
        },
        overlay = {
            InfoSheet(
                visible = info,
                onDismiss = { info = false },
                accentColor = sound.container,
                title = "说明卡",
                closeContentDescription = "关闭说明卡",
                rows = listOf(
                    InfoSheetRow("能测什么", "麦克风收到的声音强度，以及各频段的分布。"),
                    InfoSheetRow("范围", "约 30–90 dB，频率 20 Hz–24 kHz（48 kHz 采样）。"),
                    InfoSheetRow("误差", "未校准时只是相对值，不同手机之间不能比较。"),
                    InfoSheetRow("何时失灵", "声音太大时麦克风会削波；手指挡住麦克风孔；系统降噪开启时。"),
                ),
            )
        },
    ) {
        InstrumentPanel(sound.container) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                StatusChip("未校准 · 相对值")
                Text("≈ 安静的办公室", style = type.sectionLabel, color = sound.onContainerSecondary)
            }
            HeroReading("%.1f".format(level), "dB")
            LevelMeter(((level - 30) / 55 * 24).toInt())
        }
        ReadingCardRow {
            ReadingCard("最小", "38.4", size = ReadingCardSize.Small)
            ReadingCard("平均", "46.0", size = ReadingCardSize.Small)
            ReadingCard("最大", "56.1", size = ReadingCardSize.Small)
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(ToolboxTheme.shapes.card)
                .background(ToolboxTheme.colors.card)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text("数据源 麦克风 · 48 kHz 单声道。", style = type.note, color = ToolboxTheme.colors.inkSecondary)
        }
    }
}

/** 24 段电平条（示例用，真正的实现属于声级计屏）。 */
@Composable
private fun LevelMeter(lit: Int) {
    val colors = ToolboxTheme.colors
    Row(Modifier.fillMaxWidth().height(28.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(24) { i ->
            Box(
                Modifier
                    .weight(1f)
                    .height(28.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(5.dp))
                    .background(if (i < lit) colors.ink else colors.meterOff),
            )
        }
    }
}

/** 三种动效的对照：点按钮让圆点来回移动。 */
@Composable
private fun MotionDemo() {
    var right by remember { mutableStateOf(false) }
    val motion = ToolboxTheme.motion
    val control by animateDpAsState(if (right) 1.dp else 0.dp, motion.control(), label = "c")
    val follow by animateDpAsState(if (right) 1.dp else 0.dp, motion.readingFollow(), label = "f")
    val settle by animateDpAsState(if (right) 1.dp else 0.dp, motion.readingSettle(), label = "s")
    val type = ToolboxTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("control 280 ms 回弹" to control, "readingFollow 90 ms" to follow, "readingSettle 130 ms" to settle).forEach { (name, v) ->
            Text(name, style = type.label, color = ToolboxTheme.colors.inkSecondary)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(20.dp)
                    .clip(ToolboxTheme.shapes.pill)
                    .background(ToolboxTheme.colors.track),
            ) {
                Box(
                    Modifier
                        .offset(x = 200.dp * v.value)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(ToolboxTheme.colors.ink),
                )
            }
        }
        SecondaryActionButton("移动", { right = !right })
    }
}

@Composable
internal fun rememberTicker(): Double {
    val t by produceState(0.0) {
        while (true) {
            delay(120)
            value += 0.12
        }
    }
    return t
}

@Composable
internal fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(title)
        content()
    }
}

@Composable
private fun ColorSwatch(name: String, bg: Color, fg: Color, showText: Color = fg) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.row)
            .background(bg)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(name, style = ToolboxTheme.typography.segment, color = fg)
        Text("底 ${hex(bg)} · 字 ${hex(showText)}", style = ToolboxTheme.typography.numericCaption, color = fg)
    }
}

@Composable
private fun CategorySwatch(name: String, c: CategoryColor) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(c.container)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(name, style = ToolboxTheme.typography.cardTitle, color = c.content)
        Text(
            "次要文字 ${hex(c.onContainerSecondary)} · 底 ${hex(c.container)}",
            style = ToolboxTheme.typography.label,
            color = c.onContainerSecondary,
        )
        Row(
            Modifier
                .padding(top = 6.dp)
                .clip(ToolboxTheme.shapes.pill)
                .background(ToolboxTheme.colors.ink)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text("深底强调：能测什么", style = ToolboxTheme.typography.chip, color = c.container)
        }
    }
}

@Composable
private fun TypeSample(name: String, style: TextStyle, sample: String) {
    Column {
        Text(name, style = ToolboxTheme.typography.numericAxis, color = ToolboxTheme.colors.inkSecondary)
        Text(sample, style = style, color = ToolboxTheme.colors.ink)
    }
}

@Composable
private fun NumericSample(name: String, style: TextStyle, sample: String) {
    Column {
        Text(name, style = ToolboxTheme.typography.numericAxis, color = ToolboxTheme.colors.inkSecondary)
        NumericText(sample, style = style, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.ShapeSample(name: String, shape: Shape) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(64.dp)
                .clip(shape)
                .background(ToolboxTheme.colors.ink),
        )
        Text(name, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
    }
}

private fun hex(c: Color): String = "#%06X".format(c.toArgb() and 0xFFFFFF)

@Preview(widthDp = 390, heightDp = 2000)
@Composable
private fun GalleryPreview() {
    ToolboxTheme(reducedMotion = true) {
        GalleryScreen(systemReduced = false, motionMode = 0, onMotionMode = {}, onOpenDemo = {})
    }
}
