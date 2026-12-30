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
        Category.POSITION -> ToolboxTheme.categories.position
        Category.WIRELESS -> ToolboxTheme.categories.wireless
        Category.OTHER -> ToolboxTheme.categories.other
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
        Category.POSITION -> CategoryIcons.Position
        Category.WIRELESS -> CategoryIcons.Wireless
        Category.OTHER -> CategoryIcons.Other
        Category.DEVICE -> CategoryIcons.Device
    }

/** 数据源的线条图标；没有专门画的用通用的芯片图标。 */
val DataSourceId.icon: ImageVector
    get() = when (this) {
        DataSourceId.ACCELEROMETER -> SourceIcons.Accelerometer
        DataSourceId.LINEAR_ACCELERATION -> SourceIcons.LinearAcceleration
        DataSourceId.GRAVITY -> SourceIcons.Gravity
        DataSourceId.GYROSCOPE -> SourceIcons.Gyroscope
        DataSourceId.ROTATION_VECTOR -> SourceIcons.RotationVector
        DataSourceId.MAGNETIC_FIELD -> SourceIcons.MagneticField
        DataSourceId.LIGHT -> SourceIcons.Light
        DataSourceId.PRESSURE -> SourceIcons.Pressure
        DataSourceId.PROXIMITY -> SourceIcons.Proximity
        DataSourceId.MICROPHONE -> SourceIcons.Microphone
        DataSourceId.GNSS -> SourceIcons.Gnss
        DataSourceId.CELLULAR -> SourceIcons.Cellular
        DataSourceId.WIFI -> SourceIcons.Wifi
        DataSourceId.BLUETOOTH -> SourceIcons.Bluetooth
        DataSourceId.STEP_COUNTER -> SourceIcons.StepCounter
        DataSourceId.BATTERY -> SourceIcons.Battery
        else -> SourceIcons.Sensor
    }
