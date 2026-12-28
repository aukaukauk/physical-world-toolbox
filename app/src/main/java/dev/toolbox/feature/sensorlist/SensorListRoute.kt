package dev.toolbox.feature.sensorlist

import android.content.ActivityNotFoundException
import android.content.Intent
import android.hardware.SensorManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.export.Exports
import dev.toolbox.core.nav.AppNavigator

/** 全传感器列表的入口。签名固定，导航图直接调用。 */
@Composable
fun SensorListRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val vm = appViewModel {
        SensorListViewModel(it.hardware, appContext.getSystemService(SensorManager::class.java), it.options.of(ToolId.SENSOR_LIST))
    }
    val items by vm.items.collectAsStateWithLifecycle()
    val options by vm.options.collectAsStateWithLifecycle()
    val export by vm.export.collectAsStateWithLifecycle()
    val title = stringResource(R.string.tool_sensor_list)
    val chooserTitle = stringResource(R.string.sensorlist_export_chooser)
    // 文件写好了：交给系统分享面板
    LaunchedEffect(export) {
        val ready = export as? SensorExportState.Ready ?: return@LaunchedEffect
        val shown = try {
            val intent = Exports.shareIntent(context, ready.file, CSV_MIME)
            context.startActivity(Intent.createChooser(intent, chooserTitle))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: IllegalArgumentException) {
            false // FileProvider 不认这个位置
        }
        if (shown) vm.onExportShown() else vm.onShareFailed()
    }
    SensorListScreen(
        counts = vm.counts,
        items = items,
        options = options,
        export = export,
        onBack = nav::back,
        onQuery = vm::setQuery,
        onGrouping = vm::setGrouping,
        onSort = vm::setSort,
        onToggleDetails = vm::toggleDetails,
        onSensor = nav::openDataSource,
        onExport = {
            val device = SensorListCsv.Device(Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT)
            vm.export(context, title, device, appContext.resources::getString)
        },
    )
}

private const val CSV_MIME = "text/csv"
