package dev.toolbox.core

import android.app.Application
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.nfc.hce.HceHub
import dev.toolbox.core.record.BackgroundRecorder
import dev.toolbox.core.record.LiveRecordings
import dev.toolbox.core.record.PageRecordings
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.RecordingPower
import dev.toolbox.core.record.RecordingService
import dev.toolbox.core.record.SettingsRecordingPower
import dev.toolbox.core.settings.AppSettings
import dev.toolbox.core.settings.PreferencesAppSettings
import dev.toolbox.core.settings.PreferencesToolOptionStore
import dev.toolbox.core.settings.ToolOptionStore
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.ForegroundTracker
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HardwareProbe
import dev.toolbox.core.source.SourceGate
import dev.toolbox.core.source.SystemSensors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow

/**
 * 手写的依赖容器，整个进程一份，挂在 [dev.toolbox.ToolboxApp] 上。不用 DI 框架。
 * ViewModel 通过 [appViewModel] 拿到它。
 */
class AppContainer(app: Application, foregroundTracker: ForegroundTracker) {

    /** 进程级协程作用域：数据源的共享流跑在这里。 */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** app 是否在前台。 */
    val foreground: StateFlow<Boolean> = foregroundTracker.inForeground

    // 设置文件在另一条线程上读盘。先打开它，检测硬件的这几毫秒里它就读完了，下面不用干等
    init {
        PreferencesAppSettings.preload(app)
    }

    private val systemSensors = SystemSensors.read(app)

    /** 启动时检测到的硬件，之后不变。 */
    val hardware: HardwareInventory = HardwareProbe(app).probe(systemSensors)

    /** 应用设置：首次启动的体检做过没有，加上设置页里的选项。 */
    val settings: AppSettings = PreferencesAppSettings(app)

    /** 各工具上次用的选项。 */
    val options: ToolOptionStore = PreferencesToolOptionStore(app) { settings.preferences.value.rememberOptions }

    init {
        DisplayFrameClock.foreground = foreground
    }

    private val gate = SourceGate(foreground, appScope)

    /** 全部数据源。 */
    val sources: DataSources = DataSources(app, hardware, foreground, appScope, gate, systemSensors)

    /** 工具目录（静态数据，放在这里只是为了让 ViewModel 的依赖一目了然）。 */
    val catalog: ToolCatalog = ToolCatalog

    /**
     * 录制的存储（`filesDir/records`），整个进程一份。第一次取会读盘、修复上次中断的录制，
     * 所以第一次要在 IO 线程上取：`withContext(Dispatchers.IO) { container.records }`。
     */
    val records: RecordStore by lazy { RecordStore.forApp(app) }

    /** 全部正在录的。 */
    val live: LiveRecordings = LiveRecordings(gate, onAdd = { RecordingService.start(app) })

    /** 开始录制前的省电提示。 */
    val power: RecordingPower = SettingsRecordingPower.forApp(app, settings)

    /** 工具页、数据源页里开始的录制：离开页面也接着录。 */
    val pages: PageRecordings = PageRecordings(live, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), appScope)

    /** 「记录」页的「新录制」。 */
    val background: BackgroundRecorder = BackgroundRecorder({ records }, appScope, live)

    /** 卡模拟服务和页面的会合处：服务由系统创建，拿不到页面的 ViewModel，两边都从这里取同一份。 */
    val hce: HceHub = HceHub()
}
