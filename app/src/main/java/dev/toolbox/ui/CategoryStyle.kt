package dev.toolbox.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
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
