package dev.toolbox.core.nav

import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.LocalOwnersProvider
import androidx.navigation.createGraph
import androidx.navigation.get
import dev.toolbox.ui.theme.LocalPageLayer
import dev.toolbox.ui.theme.LocalPageStage
import dev.toolbox.ui.theme.LocalPageTransitions
import dev.toolbox.ui.theme.PageLayer
import dev.toolbox.ui.theme.PageOverlay
import dev.toolbox.ui.theme.PageTransitions
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.pageSurface
import dev.toolbox.ui.theme.rememberPageStage
import dev.toolbox.ui.theme.screenCorner
import androidx.navigation.compose.composable as navComposable

/** 一页的内容。 */
internal typealias PageContent = @Composable (NavBackStackEntry) -> Unit

/** 导航图的声明：每个目的地用 [composable] 登记路由和内容。 */
internal class PageGraphBuilder(
    private val builder: NavGraphBuilder,
    private val pages: MutableMap<String, PageContent>,
) {
    /** 声明一页。转场需要的那几层由 [PageHost] 加在外面，各页面自己不用写任何东西。 */
    fun composable(route: String, arguments: List<NamedNavArgument> = emptyList(), content: PageContent) {
        // 导航库只拿它认路由；内容由 PageHost 自己画
        builder.navComposable(route = route, arguments = arguments) { }
        pages[route] = content
    }
}

/**
 * 显示返回栈最上面的那一页，换页时播转场（规则见 `ui/theme/Transitions.kt` 开头）。页面栈、生命周期、状态保存都还是导航库的，
 * 这里只替掉它的 `NavHost` 播转场的那一段。
 *
 * 原因是自带的那一段一次只能播一个转场：展开到一半返回时，它会换成一条快得多的曲线；上一页还没收完就打开别的，两段会混在一起。
 * 这里每一页各有各的动画（`PageLayers`），互不影响。
 *
 * 系统返回由每一页自己登记（见 `rememberNavigator`），这里只在换页的空当里兜底；没有预测性返回，也不支持对话框目的地。
 */
@Composable
internal fun PageHost(
    navController: NavHostController,
    startDestination: String,
    modifier: Modifier = Modifier,
    graph: PageGraphBuilder.() -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val viewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current) { "PageHost 外面要有 ViewModelStoreOwner" }
    val pages = remember(navController) { HashMap<String, PageContent>() }
    // 必须在设导航图之前
    navController.setViewModelStore(viewModelStoreOwner.viewModelStore)
    navController.graph = remember(navController, startDestination) {
        navController.createGraph(startDestination) { PageGraphBuilder(this, pages).graph() }
    }
    val navigator = remember(navController) { navController.navigatorProvider[ComposeNavigator::class] }
    DisposableEffect(navController, lifecycleOwner) {
        navController.setLifecycleOwner(lifecycleOwner)
        onDispose { }
    }

    val saveable = rememberSaveableStateHolder()
    val backStack by navigator.backStack.collectAsState()
    val visible by navController.visibleEntries.collectAsState()
    val top by remember { derivedStateOf { visible.lastOrNull() } }
    val entry = top ?: return
    BackBetweenPages(navController, entry.id)

    // 离开的页已经不在返回栈里，但动画走完之前还要画，条目留在这里
    val entries = remember(navController) { HashMap<String, NavBackStackEntry>() }
    val transitions = remember(navController) {
        // 分类页只订阅目录。首页在没有操作中的工具、数据源页签单独登记，两个目录都由导航库停用。
        PageTransitions { id -> entries[id]?.destination?.route == Routes.CATEGORY }
    }
    val layers = transitions.layers
    layers.mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    transitions.background = ToolboxTheme.colors.background
    val view = LocalView.current
    visible.forEach { entries[it.id] = it }
    layers.show(entry.id, pageKey(entry), ToolboxTheme.motion.reduced) { id -> backStack.any { it.id == id } }

    DisposableEffect(navigator) {
        // 直接问导航库：刚按的返回，组合里的 visible 可能还没跟上
        onDispose { navController.visibleEntries.value.forEach(navigator::onTransitionComplete) }
    }
    CompositionLocalProvider(LocalPageTransitions provides transitions) {
        Box(
            modifier.onSizeChanged {
                layers.root = it.toSize()
                layers.corner = view.screenCorner()
            },
        ) {
            for (layer in layers.all) {
                key(layer.id) {
                    entries[layer.id]?.let { shown ->
                        LaunchedEffect(layer, layer.goal) { layers.run(layer) }
                        PageSlot(transitions, layer, shown, saveable) { pages[shown.destination.route]?.invoke(shown) }
                    }
                }
            }
            Box(Modifier.zIndex(2f)) { PageOverlay(transitions) }
        }
    }
    // 一页的动画走完了就告诉导航库：离开的那页销毁，被盖住的那页停下，留下的那页推到 RESUMED。
    // 还有别的页在动时，跟它们有关的先不动
    val resting = layers.all.filter { !it.moving && it.current == it.target }.map { it.id }
    val shownIds = layers.all.map { it.id }
    LaunchedEffect(resting, shownIds, visible) {
        // 组合完到这里之间又按了返回：上面算的已经不是现在的样子，照着收尾会把正要播收回动画的那页提前销毁。
        // 栈变了 visible 就会变，这一段会重新来一次
        if (navController.currentBackStackEntry?.id != entry.id) return@LaunchedEffect
        visible.forEach { if (it.id in resting || it.id !in shownIds) navigator.onTransitionComplete(it) }
        entries.keys.retainAll { id -> id in shownIds || visible.any { it.id == id } }
    }
}

/**
 * 换页的空当里接住系统返回：旧页的返回处理已经停了，新页的还没登记上，这时来的返回没人接就会直接退出应用。
 * 登记得最早，排在最后，平时轮不到它。开还是关跟着返回栈当场变，不等重组。
 *
 * 下面还有页就退一页。已经退到首页的先记着，等首页组合好再交给它：它可能还开着搜索，这一下是关搜索的，不是退出应用。
 *
 * @param shownId 组合着的最上面那页。
 */
@Composable
private fun BackBetweenPages(navController: NavHostController, shownId: String) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher ?: return
    val gap = remember(navController, dispatcher) { BackGap(navController) }
    DisposableEffect(gap) {
        // 登记时会拿现在的目的地先调一次
        val listener = NavController.OnDestinationChangedListener { _, _, _ -> gap.refresh() }
        navController.addOnDestinationChangedListener(listener)
        dispatcher.addCallback(gap)
        onDispose {
            navController.removeOnDestinationChangedListener(listener)
            gap.remove()
        }
    }
    // 走到这里时，页面自己的返回处理已经登记好了
    LaunchedEffect(gap, shownId) { if (gap.arrived(shownId)) dispatcher.onBackPressed() }
}

private class BackGap(private val navController: NavHostController) : OnBackPressedCallback(false) {
    private var readyId: String? = null
    private var held = false

    fun refresh() {
        isEnabled = navController.previousBackStackEntry != null || navController.currentBackStackEntry?.id != readyId
    }

    override fun handleOnBackPressed() {
        if (navController.previousBackStackEntry != null) navController.popBackStack() else held = true
    }

    /** [id] 这一页组合好了。返回 true 是有一下返回等着它。 */
    fun arrived(id: String): Boolean {
        readyId = id
        refresh()
        return held.also { held = false }
    }
}

private val HideCoveredPage = Modifier.clearAndSetSemantics { }.layout { _, constraints ->
    layout(constraints.minWidth, constraints.minHeight) { }
}

/** 一页：给它提供生命周期、保存的状态和转场阶段，外面套上转场的画法（[pageSurface]）。 */
@Composable
private fun PageSlot(
    transitions: PageTransitions,
    layer: PageLayer,
    entry: NavBackStackEntry,
    saveable: SaveableStateHolder,
    content: @Composable () -> Unit,
) {
    val stage = rememberPageStage(layer, entry.lifecycle)
    CompositionLocalProvider(LocalPageLayer provides layer, LocalPageStage provides stage) {
        Box(
            Modifier
                .fillMaxSize()
                // 最上面的一页在上，先接到点击；正在离开的页只剩画布上的图
                .zIndex(if (transitions.layers.topId == layer.id) 1f else 0f)
                // 盖严后不放置任何后代，不留点击、焦点或无障碍节点。转场中的两页照常完整显示。
                .then(if (layer.covered) HideCoveredPage else Modifier)
                .pageSurface(transitions, layer),
        ) {
            entry.LocalOwnersProvider(saveable, content)
        }
    }
}
