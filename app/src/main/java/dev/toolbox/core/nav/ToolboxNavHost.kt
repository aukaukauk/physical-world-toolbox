package dev.toolbox.core.nav

import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.toolbox.feature.category.CategoryRoute
import dev.toolbox.feature.colorgen.ColorGenRoute
import dev.toolbox.feature.colorpick.ColorPickRoute
import dev.toolbox.feature.colortemp.ColorTempRoute
import dev.toolbox.feature.compass.CompassRoute
import dev.toolbox.feature.datasource.DataSourceRoute
import dev.toolbox.feature.exposure.ExposureRoute
import dev.toolbox.feature.flicker.FlickerRoute
import dev.toolbox.feature.home.HomeRoute
import dev.toolbox.feature.level.LevelRoute
import dev.toolbox.feature.light.LightMeterRoute
import dev.toolbox.feature.magnifier.MagnifierRoute
import dev.toolbox.feature.sky.SkyViewRoute
import dev.toolbox.feature.sound.SoundLevelRoute
import dev.toolbox.feature.strobe.StrobeRoute
import dev.toolbox.feature.torch.TorchRoute
import dev.toolbox.ui.theme.LocalPageTransitions
import dev.toolbox.ui.theme.PageTransitions
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 导航图。每个页面的入口函数签名在这里固定下来：做页面的人只改自己包里的文件，不改这里。
 *
 * 首页 → 分类页 → 工具页；工具页 ↔ 数据源详情页。
 *
 * 转场：从卡片打开的页面从卡片展开、关闭时收回卡片，其余整屏横向滑动；返回手势拖动时页面跟着手指走
 * （见 [PageTransitionSpec] 和 `ui/theme/Transitions.kt`）。下面的 `composable` 是本包里的同名版本
 * （在 PageTransitionSpec.kt），它给每个页面套上转场需要的那一层。
 */
@Composable
fun ToolboxNavHost(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    val reduced = ToolboxTheme.motion.reduced
    SharedTransitionLayout(modifier) {
        val transitions = remember(this) { PageTransitions(this) }
        val spec = remember(transitions, reduced) { PageTransitionSpec(transitions, reduced) }
        CompositionLocalProvider(LocalPageTransitions provides transitions) {
            ToolboxNavGraph(
                navController = navController,
                spec = spec,
                modifier = Modifier.onSizeChanged { transitions.rootWidth = it.width.toFloat() },
            )
        }
    }
}

@Composable
private fun ToolboxNavGraph(navController: NavHostController, spec: PageTransitionSpec, modifier: Modifier) {
    NavHost(
        navController = navController,
        startDestination = Routes.HOME,
        modifier = modifier,
        enterTransition = spec.enter,
        exitTransition = spec.exit,
        popEnterTransition = spec.popEnter,
        popExitTransition = spec.popExit,
        predictivePopEnterTransition = spec.predictivePopEnter,
        predictivePopExitTransition = spec.predictivePopExit,
    ) {
        composable(Routes.HOME) { entry ->
            HomeRoute(nav = rememberNavigator(navController, entry))
        }
        composable(
            Routes.CATEGORY,
            arguments = listOf(navArgument(Routes.ARG_CATEGORY) { type = NavType.StringType }),
        ) { entry ->
            val category = Routes.parseCategory(entry.arguments?.getString(Routes.ARG_CATEGORY))
            if (category != null) CategoryRoute(category = category, nav = rememberNavigator(navController, entry))
        }
        composable(
            Routes.DATA_SOURCE,
            arguments = listOf(navArgument(Routes.ARG_SOURCE) { type = NavType.StringType }),
        ) { entry ->
            val key = Routes.parseSourceKey(entry.arguments?.getString(Routes.ARG_SOURCE))
            if (key != null) DataSourceRoute(key = key, nav = rememberNavigator(navController, entry))
        }
        composable(Routes.LIGHT_METER) { entry -> LightMeterRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.LEVEL) { entry -> LevelRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.COMPASS) { entry -> CompassRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SOUND_LEVEL) { entry -> SoundLevelRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SKY_VIEW) { entry -> SkyViewRoute(nav = rememberNavigator(navController, entry)) }

        // 光与色
        composable(Routes.COLOR_PICK) { entry -> ColorPickRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.COLOR_TEMP) { entry -> ColorTempRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.EXPOSURE) { entry -> ExposureRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.FLICKER) { entry -> FlickerRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.MAGNIFIER) { entry -> MagnifierRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.TORCH) { entry -> TorchRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.COLOR_GEN) { entry -> ColorGenRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.STROBE) { entry -> StrobeRoute(nav = rememberNavigator(navController, entry)) }
    }
}

@Composable
private fun rememberNavigator(navController: NavHostController, entry: NavBackStackEntry): AppNavigator =
    remember(entry) { NavControllerNavigator(navController, entry) }
