package dev.toolbox.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import dev.toolbox.core.catalog.Category
import androidx.compose.ui.graphics.vector.ImageVector
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.ui.components.CategoryIcons
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.theme.CategoryColor
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 目录和设计系统之间的唯一接点：分类 → 分类色。
 *
 * 目录（`core/catalog`）不含界面类型，主题（`ui/theme`）不认识目录，两边都只在这里相遇。
 * 页面里统一写 `category.color`，不要自己按分类写 `when`。
 */
val Category.color: CategoryColor
    @Composable
    @ReadOnlyComposable
    get() = when (this) {
        Category.LIGHT_COLOR -> ToolboxTheme.categories.light
        Category.SOUND -> ToolboxTheme.categories.sound
        Category.MOTION -> ToolboxTheme.categories.motion
        Category.SIZE_ANGLE -> ToolboxTheme.categories.size
        Category.POSITION -> ToolboxTheme.categories.position
        Category.WIRELESS -> ToolboxTheme.categories.wireless
        Category.DEVICE -> ToolboxTheme.categories.device
    }

/** 数据源沿用它所属分类的颜色。 */
val DataSourceId.color: CategoryColor
    @Composable
    @ReadOnlyComposable
    get() = category.color

/** 分类的线条图标（v2 首页色块、分类页头部）。 */
val Category.icon: ImageVector
    get() = when (this) {
        Category.LIGHT_COLOR -> CategoryIcons.Light
        Category.SOUND -> CategoryIcons.Sound
        Category.MOTION -> CategoryIcons.Motion
        Category.SIZE_ANGLE -> CategoryIcons.Size
        Category.POSITION -> CategoryIcons.Position
        Category.WIRELESS -> CategoryIcons.Wireless
        Category.DEVICE -> CategoryIcons.Device
    }

/**
 * 数据源的线条图标（数据源列表行）。目录里以后新加的数据源先落到通用的芯片图标，
 * 需要专门的图标时在 [SourceIcons] 里画一个再加到这里。
 *
 * 按枚举名匹配而不是写枚举常量：`core/catalog` 的数据源列表这一轮还在扩充（电池、厂商私有……），
 * 这样那边加、改条目时这里不会编译失败，名字对上就自动用上专门的图标。
 */
val DataSourceId.icon: ImageVector
    get() = when (name) {
        "ACCELEROMETER" -> SourceIcons.Accelerometer
        "LINEAR_ACCELERATION" -> SourceIcons.LinearAcceleration
        "GRAVITY" -> SourceIcons.Gravity
        "GYROSCOPE" -> SourceIcons.Gyroscope
        "ROTATION_VECTOR" -> SourceIcons.RotationVector
        "MAGNETIC_FIELD" -> SourceIcons.MagneticField
        "LIGHT" -> SourceIcons.Light
        "PRESSURE" -> SourceIcons.Pressure
        "PROXIMITY" -> SourceIcons.Proximity
        "MICROPHONE" -> SourceIcons.Microphone
        "GNSS" -> SourceIcons.Gnss
        "CELLULAR" -> SourceIcons.Cellular
        "WIFI" -> SourceIcons.Wifi
        "BLUETOOTH" -> SourceIcons.Bluetooth
        "STEP_COUNTER" -> SourceIcons.StepCounter
        "BATTERY" -> SourceIcons.Battery
        else -> SourceIcons.Sensor
    }
