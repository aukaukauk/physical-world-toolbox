package dev.toolbox.core.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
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

/**
 * 导航图。每个页面的入口函数签名在这里固定下来：做页面的人只改自己包里的文件，不改这里。
 *
 * 首页 → 分类页 → 工具页；工具页 ↔ 数据源详情页。
 */
@Composable
fun ToolboxNavHost(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    NavHost(navController = navController, startDestination = Routes.HOME, modifier = modifier) {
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
