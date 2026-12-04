package dev.toolbox.baselineprofile

import android.os.SystemClock
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/**
 * 生成基线配置和测帧共用的「用户路径」。每条路径都从首页的「工具」页签开始，走完回到首页的「工具」页签。
 *
 * 应用是 Compose，没有资源 id：界面元素一律按文字和 contentDescription 找（和读屏念的一样）。
 * 改了这些文字（strings_*.xml）要同步改这里，否则路径会在找不到元素时报错。
 *
 * 权限：默认不授予（这些测试也会在用户的真机上跑，不能替用户授权）。没有权限时工具页显示权限提示，路径照样走完。
 * 传仪器化参数 `-e grantPermissions true` 时才在开始前授予麦克风权限（见 [grantPermissionsIfAsked]）。
 */
internal const val TARGET_PACKAGE = "dev.toolbox"

private const val FIND_TIMEOUT_MS = 5_000L

/** 页面转场（容器变换、横滑）走完、内容停稳要的时间。按设计系统的弹簧，0.7 秒足够。 */
private const val SETTLE_MS = 700L

/** 页签切换、点开说明卡这类小动画等的时间。 */
private const val SHORT_SETTLE_MS = 450L

// 界面上的文字，和 res/values/strings_*.xml 一致
private const val DESC_SEARCH = "搜索工具" // home_search
private const val DESC_BACK_HOME = "返回首页" // 分类页的返回
private const val DESC_BACK = "返回"
private const val DESC_SHOW_INFO = "查看说明卡"
private const val DESC_CLOSE_INFO = "关闭说明卡"
private const val TAB_TOOLS = "工具"
private const val TAB_SOURCES = "数据源"
private const val TAB_RECORDS = "记录"
private const val TILE_LEVEL = "水平仪"
private const val CATEGORY_SOUND = "声音"
private const val CATEGORY_MOTION = "运动与振动"
private const val TOOL_SOUND_LEVEL = "声级计"
private const val TOOL_VIBRATION = "振动频谱 / 转速"
private const val VIBRATION_RATE_HIGH_PREFIX = "高采样"
private const val VIBRATION_RATE_DEFAULT_PREFIX = "默认"
private const val SOURCE_ACCELEROMETER = "加速度计"
private const val SEARCH_QUERY = "shengji" // 拼音，搜到声级计
private const val RECORDS_SUMMARY_PART = "条记录"

/** 仪器化参数 `grantPermissions` 为 `true` 时才授予麦克风权限；默认不授予。 */
internal fun MacrobenchmarkScope.grantPermissionsIfAsked() {
    val args = InstrumentationRegistry.getArguments()
    if (args.getString("grantPermissions")?.toBoolean() != true) return
    device.executeShellCommand("pm grant $TARGET_PACKAGE android.permission.RECORD_AUDIO")
}

/** 冷启动后等首页出来。 */
internal fun MacrobenchmarkScope.waitForHome() {
    waitDesc(DESC_SEARCH)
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
        backTo { device.hasObject(By.desc(DESC_SEARCH)) }
        settle(SETTLE_MS)
    }
}

/** 路径 5：从首页打开几个工具再返回。水平仪（传感器）、声级计（麦克风）、振动频谱（曲线）；工具页里开关说明卡、切一次分段选项。 */
internal fun MacrobenchmarkScope.openTools() {
    // 水平仪：首页的常用读数卡
    clickUntil(By.text(TILE_LEVEL), By.desc(DESC_SHOW_INFO))
    openAndCloseInfo()
    backTo { device.hasObject(By.desc(DESC_SEARCH)) }
    settle(SETTLE_MS)

    // 声级计：声音分类里
    openCategory(CATEGORY_SOUND)
    clickUntil(By.text(TOOL_SOUND_LEVEL), By.desc(DESC_SHOW_INFO))
    openAndCloseInfo()
    backTo { device.hasObject(By.desc(DESC_SEARCH)) }
    settle(SETTLE_MS)

    // 振动频谱：运动与振动分类里，带曲线和采样率的分段选项
    openCategory(CATEGORY_MOTION)
    clickUntil(By.text(TOOL_VIBRATION), By.desc(DESC_SHOW_INFO))
    openAndCloseInfo()
    device.wait(Until.findObject(By.textStartsWith(VIBRATION_RATE_HIGH_PREFIX)), FIND_TIMEOUT_MS)?.let {
        it.click()
        settle(SHORT_SETTLE_MS)
        device.findObject(By.textStartsWith(VIBRATION_RATE_DEFAULT_PREFIX))?.click()
        settle(SHORT_SETTLE_MS)
    }
    backTo { device.hasObject(By.desc(DESC_SEARCH)) }
    settle(SETTLE_MS)
}

/** 路径 6：打开搜索、输入、点开一个结果，再一路返回首页。 */
internal fun MacrobenchmarkScope.search() {
    waitDesc(DESC_SEARCH).click()
    val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), FIND_TIMEOUT_MS)
        ?: error("搜索页没有输入框")
    settle(SHORT_SETTLE_MS)
    field.text = SEARCH_QUERY
    // 结果列表里的声级计（输入框里是拼音，不会和它重名）
    clickUntil(By.text(TOOL_SOUND_LEVEL), By.desc(DESC_SHOW_INFO))
    settle(SETTLE_MS)
    backTo { device.hasObject(By.desc(DESC_SEARCH)) }
    settle(SETTLE_MS)
}

/** 路径 7：数据源页签 → 加速度计详情页 → 返回。 */
internal fun MacrobenchmarkScope.openDataSource() {
    bottomTab(TAB_SOURCES).click()
    waitText(SOURCE_ACCELEROMETER)
    settle(SHORT_SETTLE_MS)
    clickUntil(By.text(SOURCE_ACCELEROMETER), By.desc(DESC_BACK))
    settle(SETTLE_MS)
    backTo { device.hasObject(By.desc(DESC_SEARCH)) }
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
            backTo { device.hasObject(By.desc(DESC_SEARCH)) }
            settle(SETTLE_MS)
        }
    }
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
        device.wait(Until.hasObject(By.desc(DESC_SEARCH)), SETTLE_MS)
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
