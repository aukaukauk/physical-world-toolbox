package dev.toolbox.baselineprofile

import android.os.SystemClock
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/**
 * 生成基线配置和测帧共用的「用户路径」。每条路径都从首页的「工具」页签开始，走完回到首页的「工具」页签。
 *
 * 应用是 Compose，没有资源 id：界面元素一律按文字和 contentDescription 找（和读屏念的一样）。
 * 改了这些文字（strings_*.xml）要同步改这里，否则路径会在找不到元素时报错。
 *
 * 权限：默认不授予（这些测试也会在用户的真机上跑，不能替用户授权）。没有权限时工具页显示权限提示，路径照样走完。
 * 传仪器化参数 `-e grantPermissions true` 时才在开始前授予（见 [prepare]），用在模拟器和测试机上：
 * 有了权限，工具页才会走到有读数、有画面的状态。
 */
internal const val TARGET_PACKAGE = "dev.toolbox"

private const val FIND_TIMEOUT_MS = 5_000L

/** 页面转场（容器变换、横滑）走完、内容停稳要的时间。按设计系统的弹簧，0.7 秒足够。 */
private const val SETTLE_MS = 700L

/** 页签切换、点开说明卡这类小动画等的时间。 */
private const val SHORT_SETTLE_MS = 450L

/** 挨个打开时每一页停多久：够读数和曲线走起来，每帧都跑的那些函数才会被记成热的。 */
private const val PAGE_STAY_MS = 2_500L

// 界面上的文字，和 res/values/strings_*.xml 一致
private const val SEARCH = "搜索工具" // home_search：「工具」页签上是搜索框里的字，另外两个页签上是图标的描述
private const val SETTINGS = "设置"
private const val SETTINGS_VISIBLE_TOOLS = "显示的工具"
private const val SETTINGS_ABOUT = "关于"
private const val ONBOARDING_FINISH = "开始使用" // 第一次启动停在硬件体检页
private const val DESC_BACK_HOME = "返回首页" // 分类页的返回
private const val DESC_BACK = "返回"
private const val DESC_SHOW_INFO = "查看说明卡"
private const val DESC_CLOSE_INFO = "关闭说明卡"
private const val TAB_TOOLS = "工具"
private const val TAB_SOURCES = "数据源"
private const val TAB_RECORDS = "记录"
private const val TILE_LEVEL = "水平仪"
private const val CATEGORY_SOUND = "声学"
private const val CATEGORY_MOTION = "惯性"
private const val TOOL_COUNT_SUFFIX = "个工具" // 首页每个分类色块上的「7 个工具」
private const val TOOL_SOUND_LEVEL = "声级计"
private const val TOOL_VIBRATION = "振动分析"
private const val VIBRATION_RATE_HIGH_PREFIX = "高采样"
private const val VIBRATION_RATE_DEFAULT_PREFIX = "默认"
private const val SOURCE_ACCELEROMETER = "加速度计"
private const val SEARCH_QUERY = "shengji" // 拼音，搜到声级计
private const val RECORDS_SUMMARY_PART = "条记录"
private const val NEW_RECORDING = "新录制"

/** 工具页要的运行时权限。 */
private val PERMISSIONS = listOf(
    "RECORD_AUDIO",
    "CAMERA",
    "ACCESS_FINE_LOCATION",
    "ACCESS_COARSE_LOCATION",
    "ACTIVITY_RECOGNITION",
    "BLUETOOTH_SCAN",
    "BLUETOOTH_CONNECT",
    "BLUETOOTH_ADVERTISE",
    "NEARBY_WIFI_DEVICES",
    "POST_NOTIFICATIONS",
)

/** 每条路径开始前调。仪器化参数 `grantPermissions` 为 `true` 时授予工具页要的权限；默认不授予。 */
internal fun MacrobenchmarkScope.prepare() {
    // 首页的读数一秒变十次，界面永远不「空闲」。UiAutomator 默认每一步都先等空闲，最多 10 秒；这里不等，各步自己等要的东西出来
    Configurator.getInstance().waitForIdleTimeout = 0
    val args = InstrumentationRegistry.getArguments()
    if (args.getString("grantPermissions")?.toBoolean() != true) return
    // 系统版本不认识的权限只会打印一行错误，不影响后面
    for (name in PERMISSIONS) device.executeShellCommand("pm grant $TARGET_PACKAGE android.permission.$name")
}

/** 冷启动后等首页出来。全新安装先停在硬件体检页，点「开始使用」过去。 */
internal fun MacrobenchmarkScope.waitForHome() {
    repeat(10) {
        if (device.wait(Until.hasObject(By.text(SEARCH)), 1_000L)) return
        device.findObject(By.text(ONBOARDING_FINISH))?.click()
    }
    error("首页一直没有出来")
}

/** 路径 2：首页上下滚动。工具页签在高屏上可能一屏放得下，所以在内容更长的数据源页签里滚，滚完回到工具页签。 */
internal fun MacrobenchmarkScope.scrollHome() {
    scrollScreen(Direction.DOWN)
    scrollScreen(Direction.UP)
    bottomTab(TAB_SOURCES).click()
    waitText(SOURCE_ACCELEROMETER)
    settle(SHORT_SETTLE_MS)
    repeat(2) { scrollScreen(Direction.DOWN) }
    repeat(2) { scrollScreen(Direction.UP) }
    backToToolsTab()
}

/** 路径 3：底部三个页签来回切。 */
internal fun MacrobenchmarkScope.switchTabs() {
    repeat(2) {
        bottomTab(TAB_SOURCES).click()
        settle(SHORT_SETTLE_MS)
        bottomTab(TAB_RECORDS).click()
        settle(SHORT_SETTLE_MS)
        bottomTab(TAB_TOOLS).click()
        settle(SHORT_SETTLE_MS)
    }
}

/** 路径 4：点分类色块进分类页（卡片展开成页面），再返回（收回卡片）。 */
internal fun MacrobenchmarkScope.openCategories() {
    for (category in listOf(CATEGORY_SOUND, CATEGORY_MOTION)) {
        openCategory(category)
        backTo { homeShown() }
        settle(SETTLE_MS)
    }
}

/** 路径 5：从首页打开几个工具再返回。水平仪（传感器）、声级计（麦克风）、振动分析（曲线）；工具页里开关说明卡、切一次分段选项。 */
internal fun MacrobenchmarkScope.openTools() {
    // 水平仪：首页的常用读数卡
    clickUntil(By.text(TILE_LEVEL), By.desc(DESC_SHOW_INFO))
    openAndCloseInfo()
    backTo { homeShown() }
    settle(SETTLE_MS)

    // 声级计：声学分类里
    openCategory(CATEGORY_SOUND)
    clickUntil(By.text(TOOL_SOUND_LEVEL), By.desc(DESC_SHOW_INFO))
    openAndCloseInfo()
    backTo { homeShown() }
    settle(SETTLE_MS)

    // 振动分析：惯性分类里，带曲线和采样率的分段选项
    openCategory(CATEGORY_MOTION)
    clickUntil(By.text(TOOL_VIBRATION), By.desc(DESC_SHOW_INFO))
    openAndCloseInfo()
    device.wait(Until.findObject(By.textStartsWith(VIBRATION_RATE_HIGH_PREFIX)), FIND_TIMEOUT_MS)?.let {
        it.click()
        settle(SHORT_SETTLE_MS)
        device.findObject(By.textStartsWith(VIBRATION_RATE_DEFAULT_PREFIX))?.click()
        settle(SHORT_SETTLE_MS)
    }
    backTo { homeShown() }
    settle(SETTLE_MS)
}

/** 路径 6：打开搜索、输入、点开一个结果，再一路返回首页。 */
internal fun MacrobenchmarkScope.search() {
    waitText(SEARCH).click()
    val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), FIND_TIMEOUT_MS)
        ?: error("搜索页没有输入框")
    settle(SHORT_SETTLE_MS)
    field.text = SEARCH_QUERY
    // 结果列表里的声级计（输入框里是拼音，不会和它重名）
    clickUntil(By.text(TOOL_SOUND_LEVEL), By.desc(DESC_SHOW_INFO))
    settle(SETTLE_MS)
    backTo { homeShown() }
    settle(SETTLE_MS)
}

/** 路径 7：数据源页签 → 加速度计详情页 → 返回。 */
internal fun MacrobenchmarkScope.openDataSource() {
    bottomTab(TAB_SOURCES).click()
    waitText(SOURCE_ACCELEROMETER)
    settle(SHORT_SETTLE_MS)
    clickUntil(By.text(SOURCE_ACCELEROMETER), By.desc(DESC_BACK))
    settle(SETTLE_MS)
    backTo { homeShown() }
    settle(SETTLE_MS)
    backToToolsTab()
}

/** 路径 8：记录页签；有记录时打开第一条的详情再返回。 */
internal fun MacrobenchmarkScope.openRecord() {
    bottomTab(TAB_RECORDS).click()
    settle(SETTLE_MS)
    val summary = device.findObject(By.textContains(RECORDS_SUMMARY_PART))
    if (summary != null) {
        val below = summary.visibleBounds.bottom
        val row = device.findObjects(By.clickable(true))
            .filter { it.visibleBounds.top >= below }
            .minByOrNull { it.visibleBounds.top }
        if (row != null) {
            row.click()
            waitDesc(DESC_BACK)
            settle(SETTLE_MS)
            backTo { homeShown() }
            settle(SETTLE_MS)
        }
    }
    backToToolsTab()
}

/**
 * 挨个打开每个分类里的每个工具，和分类页最下面列的数据源，停一会儿、上下滚一下再返回。
 * 只给生成基线配置用（几十页，走一遍要几分钟）。工具和分类都从界面上读，加了、改了名字的不用改这里。
 */
internal fun MacrobenchmarkScope.openEveryPage() {
    val opened = mutableSetOf<String>()
    for (category in blockTitles { texts -> texts.any { it.endsWith(TOOL_COUNT_SUFFIX) } }) {
        openCategory(category)
        val categoryPage = By.text("$TAB_TOOLS / $category")
        // 有的分类一屏放不下，滚下去再看一遍
        for (screen in 0..1) {
            for (title in blockTitles()) if (opened.add(title)) openAndReturn(title, categoryPage)
            if (screen == 0) scrollScreen(Direction.DOWN)
        }
        backTo { homeShown() }
        settle(SETTLE_MS)
    }
}

/** 设置页，和它里面的两页。只看，不拨开关。 */
internal fun MacrobenchmarkScope.openSettings() {
    clickUntil(By.desc(SETTINGS), By.text(SETTINGS_ABOUT))
    settle(SETTLE_MS)
    for (page in listOf(SETTINGS_VISIBLE_TOOLS, SETTINGS_ABOUT)) {
        waitText(page).click()
        settle(SETTLE_MS * 2)
        scrollScreen(Direction.DOWN)
        backTo { device.hasObject(By.text(SETTINGS_VISIBLE_TOOLS)) && device.hasObject(By.text(SETTINGS_ABOUT)) }
        settle(SETTLE_MS)
    }
    backTo { homeShown() }
    settle(SETTLE_MS)
}

/** 「新录制」页：打开看一眼就返回，不开始录。 */
internal fun MacrobenchmarkScope.openNewRecording() {
    bottomTab(TAB_RECORDS).click()
    settle(SETTLE_MS)
    waitText(NEW_RECORDING).click()
    waitDesc(DESC_BACK)
    settle(SETTLE_MS)
    scrollScreen(Direction.DOWN)
    backTo { homeShown() }
    settle(SETTLE_MS)
    backToToolsTab()
}

// ── 小工具 ──

/**
 * 点 [target]，等 [expected] 出现。页面转场期间的点击会被应用挡掉（防止连点），所以等不到时再点一次。
 */
private fun MacrobenchmarkScope.clickUntil(target: BySelector, expected: BySelector) {
    repeat(2) {
        val obj = device.wait(Until.findObject(target), FIND_TIMEOUT_MS) ?: error("$FIND_TIMEOUT_MS ms 内没找到 $target")
        obj.click()
        if (device.wait(Until.hasObject(expected), FIND_TIMEOUT_MS / 2)) return
    }
    error("点了两次 $target 都没等到 $expected")
}

/** 首页露出来了（三个页签都算）。 */
private fun MacrobenchmarkScope.homeShown(): Boolean = device.hasObject(By.text(SEARCH)) || device.hasObject(By.desc(SEARCH))

/** 每隔一小会儿看一次 [done]，成立或到时间就走。 */
private fun waitUntil(timeoutMillis: Long, done: () -> Boolean) {
    val end = SystemClock.uptimeMillis() + timeoutMillis
    while (!done() && SystemClock.uptimeMillis() < end) settle(50)
}

/**
 * 屏幕上每个能点的块的第一行字，从上到下、从左到右。[accept] 按块里全部的字挑。
 * 读数一直在变，节点可能刚拿到就过期，过期了重新取。
 */
private fun MacrobenchmarkScope.blockTitles(accept: (List<String>) -> Boolean = { true }): List<String> {
    repeat(8) {
        try {
            return device.findObjects(By.clickable(true))
                .sortedWith(compareBy({ it.visibleBounds.top }, { it.visibleBounds.left }))
                .mapNotNull { block ->
                    val texts = block.findObjects(By.clazz("android.widget.TextView")).mapNotNull { it.text }
                    texts.firstOrNull()?.takeIf { it.isNotBlank() && accept(texts) }
                }
        } catch (_: StaleObjectException) {
            settle(120)
        }
    }
    error("界面一直在变，读不出能点的块")
}

/** 在分类页 [from] 上打开 [title]，停一会儿、上下滚一下，再回到 [from]。 */
private fun MacrobenchmarkScope.openAndReturn(title: String, from: BySelector) {
    repeat(3) {
        if (!device.hasObject(from)) return@repeat
        try {
            device.findObject(By.text(title))?.click()
        } catch (_: StaleObjectException) {
            settle(120)
        }
        device.wait(Until.gone(from), FIND_TIMEOUT_MS / 4)
    }
    settle(PAGE_STAY_MS)
    scrollScreen(Direction.DOWN)
    scrollScreen(Direction.UP)
    backTo { device.hasObject(from) }
    settle(SHORT_SETTLE_MS)
}

/** 首页点分类色块进分类页，等展开的转场走完。 */
private fun MacrobenchmarkScope.openCategory(title: String) {
    clickUntil(By.text(title), By.desc(DESC_BACK_HOME))
    settle(SETTLE_MS)
}

/** 工具页：等打开的转场走完，点「查看说明卡」，等说明卡展开，再点「关闭说明卡」收起。 */
private fun MacrobenchmarkScope.openAndCloseInfo() {
    waitDesc(DESC_SHOW_INFO)
    settle(SETTLE_MS)
    clickUntil(By.desc(DESC_SHOW_INFO), By.desc(DESC_CLOSE_INFO))
    settle(SETTLE_MS)
    waitDesc(DESC_CLOSE_INFO).click()
    if (!device.wait(Until.gone(By.desc(DESC_CLOSE_INFO)), FIND_TIMEOUT_MS)) error("说明卡没有收起")
    settle(SHORT_SETTLE_MS)
}

/** 底部导航里的页签。「工具」「数据源」在首页的分段切换里也有，取屏幕上最靠下的那个。 */
private fun MacrobenchmarkScope.bottomTab(label: String): UiObject2 {
    waitText(label)
    return device.findObjects(By.text(label)).maxByOrNull { it.visibleBounds.top }
        ?: error("找不到页签「$label」")
}

private fun MacrobenchmarkScope.backToToolsTab() {
    bottomTab(TAB_TOOLS).click()
    settle(SHORT_SETTLE_MS)
}

/** 按返回直到 [done]（键盘、说明卡、多层页面都可能要按几次），最多 4 次。 */
private fun MacrobenchmarkScope.backTo(done: () -> Boolean) {
    repeat(4) {
        if (done()) return
        device.pressBack()
        waitUntil(SETTLE_MS, done)
    }
    check(done()) { "按了 4 次返回还没回到首页" }
}

private fun MacrobenchmarkScope.scrollScreen(direction: Direction) {
    val w = device.displayWidth
    val h = device.displayHeight
    // 从屏幕中间偏下 / 偏上划，避开状态栏、底部导航和系统手势区
    val (fromY, toY) = if (direction == Direction.DOWN) h * 7 / 10 to h * 3 / 10 else h * 3 / 10 to h * 7 / 10
    device.swipe(w / 2, fromY, w / 2, toY, 12)
    settle(SHORT_SETTLE_MS)
}

private fun MacrobenchmarkScope.waitText(text: String): UiObject2 = waitFor(By.text(text), "「$text」")

private fun MacrobenchmarkScope.waitDesc(desc: String): UiObject2 = waitFor(By.desc(desc), "描述为「$desc」的元素")

private fun MacrobenchmarkScope.waitFor(selector: BySelector, what: String): UiObject2 =
    device.wait(Until.findObject(selector), FIND_TIMEOUT_MS) ?: error("$FIND_TIMEOUT_MS ms 内没找到$what")

private fun settle(millis: Long) = SystemClock.sleep(millis)
