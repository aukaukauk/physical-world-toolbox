# 框架说明（给写页面的人）

非界面框架和各页面共用的约定。目录里有 88 个工具，其中 46 个已经做成页面，其余 42 个先登记在目录里、标「待做」；录制、「记录」页签和搜索也接上了。写页面、改页面之前读这一篇。

## 包结构

```
dev.toolbox
├── ToolboxApp.kt            Application，建 AppContainer
├── MainActivity.kt          唯一的 Activity，竖屏；套主题、放导航图
├── core/
│   ├── AppContainer.kt      手写依赖容器：hardware、sources、catalog、foreground、appScope、records（记录存储，用到才建）
│   ├── ViewModelSupport.kt  appViewModel { … }、appViewModelWithSavedState { … }、stateInScreen(…)
│   ├── measure/             共用的姿态 / 角度计算（纯函数，有单元测试）
│   │   ├── TiltMath.kt        重力 → 倾角（左右、前后、总倾角），首页和水平仪共用
│   │   ├── HeadingMath.kt     旋转向量或加速度计 + 磁力计 → 磁北方向角、八方位，首页和指南针共用
│   │   ├── AngleMath.kt       角度归一化、跨 0° / 360° 的最短差和插值
│   │   ├── OneEuroFilter.kt   One Euro 平滑（连续时间写法，支持对数、角度周期）+ Trajectory（按帧求值的轨迹）
│   │   ├── Smoothing.kt       各种读数的 One Euro 参数（重力、方向角、磁场、照度……）
│   │   ├── DisplayHysteresis.kt 显示最后一位的回差
│   │   └── LowPass.kt         按时间常数的一阶低通
│   ├── catalog/             工具目录（纯数据，无界面类型）
│   │   ├── Category.kt        七个分类 + Direction（测 / 发）
│   │   ├── Hardware.kt        硬件枚举（含后置相机、闪光灯）+ HardwareRequirement（anyOf）
│   │   ├── DataSourceId.kt    数据层数据源：分类、单位、轴数、物理参照、pending（待做）
│   │   ├── SourceKey.kt       数据源的键：Builtin(DataSourceId) 或 Sensor(任意一个系统传感器)
│   │   ├── SensorTypes.kt     标准传感器类型表：中文名、单位、各轴含义、所需权限
│   │   ├── Tool.kt            ToolId（88 个）+ Tool
│   │   └── ToolCatalog.kt     88 条目录、分区、头部统计、「背后的数据源」「用到它的工具」
│   ├── source/              数据源
│   │   ├── DataSource.kt      DataSource<R> 接口、Reading、SourceInfo、shareWhileForeground
│   │   ├── SensorSource.kt    任意一个 SensorManager 传感器，带 status
│   │   ├── RateSharedFlow.kt  每个订阅者各要一个采样间隔、硬件按最快的注册一次
│   │   ├── FramePacing.kt     perFrame / frameTicks：每帧最多一次，60 Hz（工具页）或 10 Hz（列表页）
│   │   ├── SmoothPerFrame.kt  smoothPerFrame：每条读数进平滑器，按帧发出平滑后的轨迹
│   │   ├── SensorListing.kt   系统传感器列表 → 去重排序后的清单（纯函数）
│   │   ├── RollingHistory.kt  按时间窗口的多轴滚动历史 + historySnapshots 操作符
│   │   ├── DataSources.kt     全部数据源的入口（按 id 或键取，传感器用到才创建）
│   │   ├── HardwareProbe.kt   启动时检测硬件 → HardwareInventory（含全部传感器清单）
│   │   ├── ForegroundTracker.kt
│   │   ├── SampleRateMeter.kt / SensorMath.kt
│   │   ├── location/LocationSource.kt   一次性大致位置 + 持续卫星定位（gnssFixes；gnssLocations 多带速度、航向、海拔和各自的精度）
│   │   ├── audio/MicrophoneSource.kt    48 kHz 单声道 AudioRecord，优先「未处理」音源，退回「语音识别」
│   │   ├── battery/                     电池：BatterySource（广播 + 电流轮询）、BatteryMath（换算，纯函数）
│   │   ├── gnss/GnssStatusSource.kt     GnssStatus 回调 → 卫星列表
│   │   ├── gnss/GnssMeasurementSource.kt 原始观测量（每历元一份）；GnssMeasurementMath.kt、GnssRanging.kt（伪距）、RinexCodes.kt / RinexWriter.kt（RINEX 观测文件）是纯计算
│   │   ├── bluetooth/BluetoothScanSource.kt BLE 扫描，每秒一份设备表；BleDevices.kt、BleAdvertising.kt 是纯计算
│   │   ├── wifi/                        WifiSource：当前连接的 RSSI、频率、速率、代际、加密方式，以及周围热点的扫描结果（WifiScan）；
│   │   │                                WifiRtt、WifiRttRanger：802.11mc / az 往返时间测距；WifiMath 是纯函数
│   │   └── cellular/CellularSource.kt   服务小区的信号强度、制式；小区身份（CellularMath 是纯函数）
│   ├── audio/               发声：AudioOutput（AudioTrack 播放线程、音频焦点、输出路由）、AudioGenerator、AudioLevel、AudioPageEffects
│   ├── camera/              相机：CameraSession（CameraX 预览 + 逐帧分析 + Camera2 互操作）、rememberCameraSession / CameraPreview、
│   │                        TorchController（闪光灯）、CameraArbiter（相机和闪光灯同一时刻只给一方）、CameraWarmup、取样和颜色计算
│   ├── nfc/                 NFC 读卡：NfcReader（前台读卡模式）、标签摘要、NDEF 解析；transit/ 是交通卡的只读查询
│   ├── ir/                  红外：IrTransmitter（ConsumerIrManager）、IrEncoder（NEC、Samsung32、Sony、RC5、RC6 编码）、Pronto 学习码
│   ├── gatt/                BLE GATT：GattClient（连接、发现服务、读写、订阅，一次一个操作排队）、名称表、数值解析
│   ├── input/               ExternalInputTap：外接手柄、键盘的按键和摇杆事件由 MainActivity 先交给开着的测试页
│   ├── record/              录制：Recorder、RecordStore（CSV + 元数据 + 可选附件）、导出；见 docs/recording.md
│   ├── export/              Exports：工具导出的一次性文件（GPX、WAV、清单）写进缓存目录再交给系统分享面板
│   ├── search/              搜索：SearchIndex、CatalogSearch（工具和数据源的条目）、Pinyin（拼音和首字母匹配）
│   ├── permission/          权限：AppPermission、PermissionGate、PermissionPrompt
│   ├── perf/                JankTracking：profile 包里按页面记录掉帧（见 docs/performance.md）
│   └── nav/                 Routes、AppNavigator、ToolboxNavHost、PageTransitionSpec、
│                            PendingToolPage（还没做的工具的占位页，全部做完后删掉）
├── feature/                 每屏一个包
│   ├── home/ category/ datasource/ search/ records/                      首页、分类页、数据源详情页、搜索、记录（列表和详情）
│   ├── light/ colorpick/ colortemp/ exposure/ flicker/ torch/ colorgen/ strobe/            光与色
│   │   barcode/ qrtransfer/
│   ├── sound/ pitch/ scope/ spectrum/ actimer/ reverb/ timegrapher/ tonegen/ noisegen/ metronome/   声音
│   │   bounce/ taptest/ tacho/ mains/ doppler/ dtmf/ hearing/ radioclock/
│   ├── gmeter/ attitude/ vibration/ steps/                               运动与振动
│   │   freefall/ friction/ elevator/ jumprope/ pdr/ dice/
│   ├── level/ ruler/ protractor/ height/ armeasure/ sonar/ rtt/ uwb/     尺寸与角度
│   │   pairrange/ csranging/
│   ├── compass/ sky/ altitude/ gps/ speed/ track/ sunmoon/               位置与导航
│   │   sextant/ satpass/ carperf/ gnsstime/ navmsg/ dualfreq/
│   ├── cellsignal/ wifisignal/ blescan/ gatt/ nfc/ irremote/             无线信号
│   │   celllog/ signalmap/ blefinder/ trackers/ btclassic/ droneid/ beacon/ blesensor/ hid/
│   │   tagemu/ readerprobe/ bankcard/ passport/ irlibrary/ irshutter/
│   └── battery/ usb/ sensorlist/                                         设备本体
│       audiocheck/ inputtest/ noiserng/
└── ui/                      设计系统（主题、组件、CategoryStyle），由设计那边维护
```

## 谁能改哪些文件

| 你在做 | 只改这些 |
| --- | --- |
| 首页 | `feature/home/**`、`res/values/strings_home.xml` |
| 分类页 | `feature/category/**`、`strings_category.xml` |
| 数据源详情页 | `feature/datasource/**`、`strings_datasource.xml` |
| 搜索 | `feature/search/**`、`strings_search.xml` |
| 记录（列表和详情） | `feature/records/**`、`strings_records.xml` |
| 某个工具页 | `feature/<工具的包>/**`、对应的 `strings_<包>.xml`（包名见上面的包结构和下面的入口表） |

用相机的工具（色彩侦测、色温估算、频闪检测、量角器的相机量角、测高仪）共用 `core/camera` 的会话封装，手电和频闪仪用其中的
`TorchController`；发声的工具（音调发生器、噪声 / 扫频、节拍器、声呐）共用 `core/audio`。不要在自己的包里另写一份。
AR 测量自己管 ARCore 会话，但也要向 `CameraArbiter` 登记，和别的相机会话、闪光灯互斥。

不要改：`core/nav/ToolboxNavHost.kt`、`core/catalog/**`、`strings_catalog.xml`、`strings_permission.xml`、
`AppContainer`、`DataSources`、清单和构建文件、别人的 `feature/` 包。确实需要改 core，先和负责人说，
由一个人统一改。只有自己用的纯计算（FFT、统计、读数格式……）放在自己的 feature 包里，单元测试放
`app/src/test/java/dev/toolbox/feature/<屏幕>/`；几屏共用的姿态、角度计算已经在 `core/measure`，直接用，不要另写一份。
`core/measure` 的函数遇到非有限输入（NaN、无穷大）返回 null，调用方显示「—」（`NO_READING_TEXT`，
界面上用 `R.string.value_missing`），不要把 NaN 往下传。

每屏的文案放在自己的 `strings_<屏幕>.xml`，资源名用屏幕名做前缀（`light_`、`level_`……），这样合并时不冲突。

## 页面的固定入口

导航图已经接好下面这些入口，签名不要改，换掉函数体和文件里的其余内容即可：

```kotlin
@Composable fun HomeRoute(nav: AppNavigator)
@Composable fun CategoryRoute(category: Category, nav: AppNavigator)
@Composable fun DataSourceRoute(key: SourceKey, nav: AppNavigator)   // feature/datasource/DataSourceKeyRoute.kt
@Composable fun DataSourceRoute(source: DataSourceId, nav: AppNavigator)
@Composable fun LightMeterRoute(nav: AppNavigator)   // feature/light
@Composable fun LevelRoute(nav: AppNavigator)        // feature/level
@Composable fun CompassRoute(nav: AppNavigator)      // feature/compass
@Composable fun SoundLevelRoute(nav: AppNavigator)   // feature/sound
@Composable fun SkyViewRoute(nav: AppNavigator)      // feature/sky
@Composable fun ColorPickRoute(nav: AppNavigator)    // feature/colorpick
@Composable fun ColorTempRoute(nav: AppNavigator)    // feature/colortemp
@Composable fun ExposureRoute(nav: AppNavigator)     // feature/exposure
@Composable fun FlickerRoute(nav: AppNavigator)      // feature/flicker
@Composable fun TorchRoute(nav: AppNavigator)        // feature/torch
@Composable fun ColorGenRoute(nav: AppNavigator)     // feature/colorgen
@Composable fun StrobeRoute(nav: AppNavigator)       // feature/strobe
@Composable fun SearchRoute(nav: AppNavigator)       // feature/search
@Composable fun RecordDetailRoute(recordId: String, nav: AppNavigator)   // feature/records
@Composable fun GattRoute(nav: AppNavigator, address: String?)   // feature/gatt；address 不为 null 时直接连这台设备
```

其余工具的入口，每个工具一个包（`feature/<包>/<入口>.kt`）：

| 分类 | 工具 → 包 / 入口 |
| --- | --- |
| 光与色 | 条码生成 `barcode/BarcodeRoute`、屏幕传文件 `qrtransfer/QrTransferRoute` |
| 声音 | 音调侦测 `pitch/PitchRoute`、示波器 `scope/ScopeRoute`、频谱分析仪 `spectrum/SpectrumRoute`、声学秒表 `actimer/AcousticTimerRoute`、混响时间 `reverb/ReverbRoute`、校表仪 `timegrapher/TimegrapherRoute`、音调发生器 `tonegen/ToneGenRoute`、噪声 / 扫频 `noisegen/NoiseGenRoute`、节拍器 `metronome/MetronomeRoute`、弹跳球 `bounce/BounceRoute`、敲击听诊 `taptest/TapTestRoute`、声学转速表 `tacho/TachoRoute`、电网频率表 `mains/MainsRoute`、多普勒测速 `doppler/DopplerRoute`、DTMF 按键音 `dtmf/DtmfRoute`、听力上限 `hearing/HearingTestRoute`、电波钟对时 `radioclock/RadioClockRoute` |
| 运动与振动 | G 值仪表 `gmeter/GMeterRoute`、姿态仪 `attitude/AttitudeRoute`、振动频谱 `vibration/VibrationRoute`、计步 `steps/PedometerRoute`、自由落体测高 `freefall/FreeFallRoute`、摩擦系数 `friction/FrictionRoute`、电梯测速 `elevator/ElevatorRoute`、跳绳计数 `jumprope/JumpRopeRoute`、室内步行轨迹 `pdr/PdrRoute`、物理骰子 `dice/DiceRoute` |
| 尺寸与角度 | 直尺 `ruler/RulerRoute`、量角器 `protractor/ProtractorRoute`、测高仪 `height/HeightRoute`、AR 测量 `armeasure/ArMeasureRoute`、声呐测距 `sonar/SonarRoute`、Wi-Fi RTT `rtt/WifiRttRoute`、UWB `uwb/UwbRoute`、双机声学测距 `pairrange/PairRangeRoute`、蓝牙测距 `csranging/CsRangingRoute` |
| 位置与导航 | 海拔与气压趋势 `altitude/AltitudeRoute`、GPS `gps/GpsRoute`、速度表 `speed/SpeedometerRoute`、轨迹测量 `track/TrackRoute`、太阳 / 月亮 `sunmoon/SunMoonRoute`、电子六分仪 `sextant/SextantRoute`、空间站过境 `satpass/SatPassRoute`、车辆性能计 `carperf/CarPerfRoute`、卫星授时 `gnsstime/GnssTimeRoute`、导航电文 `navmsg/NavMessageRoute`、双频实验 `dualfreq/DualFreqRoute` |
| 无线信号 | 蜂窝信号 `cellsignal/CellSignalRoute`、Wi-Fi 信号 `wifisignal/WifiSignalRoute`、蓝牙扫描 `blescan/BleScanRoute`、GATT 浏览器 `gatt/GattRoute`、NFC `nfc/NfcRoute`、红外遥控 `irremote/IrRemoteRoute`、基站收集簿 `celllog/CellLogRoute`、信号地图 `signalmap/SignalMapRoute`、蓝牙寻物 `blefinder/BleFinderRoute(nav, address: String?)`、跟踪器雷达 `trackers/TrackersRoute`、经典蓝牙 `btclassic/BtClassicRoute`、无人机识别 `droneid/DroneIdRoute`、信标发射 `beacon/BeaconRoute`、BLE 传感器 `blesensor/BleSensorRoute`、蓝牙键鼠 `hid/HidRoute`、标签模拟 `tagemu/TagEmuRoute`、读卡器探测 `readerprobe/ReaderProbeRoute`、银行卡 `bankcard/BankCardRoute`、电子护照 `passport/PassportRoute`、红外码库 `irlibrary/IrLibraryRoute`、红外快门 `irshutter/IrShutterRoute` |
| 设备本体 | 充电与电池 `battery/BatteryRoute`、USB `usb/UsbRoute`、全传感器列表 `sensorlist/SensorListRoute`、声学硬件体检 `audiocheck/AudioCheckRoute`、手柄与键盘 `inputtest/InputTestRoute`、噪声随机数 `noiserng/NoiseRngRoute` |

`Routes.toolRoute(id)` 是每个工具的路由（导航图用它注册），`Routes.tool(id)` 只对目录里 `implemented = true` 的工具返回路由，
所以没做完的工具点不开。目录里 88 个工具，其中 46 个是 `implemented = true`，其余做完之前标 false，分类页显示「待做」。
还没做的工具的入口文件现在都调 `PendingToolPage`（只有标题和返回），做一个工具时把它包里的入口文件整个换掉。

导航图调的是 `DataSourceRoute(key, nav)`：Builtin 键转给 `DataSourceRoute(source, nav)`，
其余传感器用通用的传感器数据源页（名称、不可读的原因、`values[i]` 列表）。

`AppNavigator` 提供 `back()`、`openCategory(Category)`、`openTool(ToolId)`、`openDataSource(SourceKey)`
（`openDataSource(DataSourceId)` 等于 `openDataSource(SourceKey.Builtin(id))`）、`openSearch()`、
`openRecord(id)`（记录详情页；id 不合法时什么也不做）、`openGattDevice(address)`（蓝牙扫描页点「连接并查看服务」时用，
地址不合法时什么也不做）、`openBleFinder(address)`（直接找某台设备的蓝牙寻物；蓝牙寻物还没实现、或地址不合法时
什么也不做，路由是 `Routes.BLE_FINDER_DEVICE`，参数和 GATT 的一样）。没实现的工具 `openTool` 什么也不做。预览里用 `AppNavigator.Noop`。转场期间的重复点击已经被挡掉。

### 页面转场：返回和「展开完了没有」

转场的样子见 `docs/design-system.md`「页面转场」，代码在 `ui/theme/Transitions.kt` 和 `core/nav/PageTransitionSpec.kt`。写页面时要知道的：

- **返回只走系统返回**（手势松手、返回键）：清单里 `android:enableOnBackInvokedCallback="false"`，没有预测性返回，页面不跟手。
  targetSdk 36 在 Android 16 上预测性返回默认是开的，这个属性写 false 仍然关得掉（官方文档列为退出方式）；以后升 targetSdk 要再确认。
  页面里拦返回用普通的 `BackHandler`，不要用 `PredictiveBackHandler`。
- **重活等页面展开完再开始。** 导航图给每个页面提供一个信号（`LocalPageStage`），页面里这样读：
  - `rememberPageSettled(): State<Boolean>`：打开的转场走完了。变成 true 后不再变回 false。
  - `rememberPageLeaving(): State<Boolean>`：页面正在离开（返回时收起、被新页面盖住）。
  - `StateFlow.collectAsStateWhenSettled()`：代替 `collectAsStateWithLifecycle()`。展开完以前不订阅，显示这个流现在的值
    （`stateInScreen` 的初值，或者上次离开时的值），所以 `WhileSubscribed` 后面的传感器、麦克风这时还没打开。
  - `Flow.whenSettled()`：交给图表自己收集的快照流（`rememberHistoryBuffer(vm.history.whenSettled())`），展开完以前是空流。
  - 相机不用管：`rememberCameraSession` / `CameraPreview` 自己等（见下面）。
- settled 的判定（`PageStageRules`，有单元测试）：「减少动态效果」时一直是 true；页面的进出场状态已经是 Visible → Visible
  （没有转场：冷启动的第一页、进程恢复、配置变化后重建）时第一帧就是 true；否则等进场转场走完（`transition.currentState` 到 Visible）
  或者返回栈条目到了 RESUMED（导航图在转场全部结束后才推到 RESUMED），两者谁先到算谁；最多等 1.2 秒（`SETTLE_TIMEOUT_MILLIS`），
  不会一直是 false。打开途中就开始离开（刚点开马上返回）的页面不会变成 settled，重活一次都不开始。导航图外面（预览、组件展示页）一直是 true。
- 展开完以前页面照常画完整的版式，读数是「—」或上次的读数、曲线是空坐标格，大小和有数据时一样，换上真内容时版式不跳。
- 离开时：条目的生命周期一开始就降到 CREATED，`collectAsStateWithLifecycle` / 图表的收集随之停下，收起途中页面不再逐帧重组。
- **相机**：`rememberCameraSession` 的前后台跟 Activity 的生命周期（退后台立即释放），打开还要等 settled；页面开始离开时会话静默
  （摘掉分析器、关补光、不发拍摄参数、不新打开），预览被占位盖回去、盖满后 PreviewView 设为不可见（TextureView 不再合成）；
  离开被打断时全部恢复。页面离开组合（离开的转场走完）时也不当场解绑：释放交给 `CameraReleaseQueue`，等所有页面的转场走完
  （`PageTransitionCount`）、主线程空闲时一次一步（解绑 → 销毁会话生命周期 → 关分析线程池），最多再等 600 ms；
  退后台、新的相机会话 / AR / 手电要用相机前（`CameraArbiter.releasePending`）当场全部做完。排程规则 `ReleasePlan` 有单元测试。
  解绑以后相机设备还要一会儿（一般几百毫秒）才在 CameraX 的相机线程上关好，这之前系统报手电不可用、开灯报占用：
  `TorchController` 在这段时间（`CameraArbiter.closingLeftMillis`，最多约 1 s）里先不报「不可用」，开灯报占用时等系统报能点再试一次。
  绑定、解绑都在主线程上，所以都不放在转场中间。`CameraPreview` 在 settled 以前不建 PreviewView，只画 `CameraViewfinderPlaceholder`；
  第一帧出来（`PreviewView.StreamState.STREAMING`）后占位 150 ms 淡出。
- **AR 测量**：开始离开时 GLSurfaceView 只改成按需渲染（不调 `onPause`，主线程不等 GL 线程画完手上那一帧），ARCore 会话在
  会话线程上暂停；ViewModel 清掉时在会话线程上关闭。
- **相机预热**：`MainActivity` 启动约一秒后（`CameraWarmup.start`），在后台线程初始化 CameraX（`ProcessCameraProvider.getInstance`，
  只读设备信息，不打开摄像头、不要权限）并读好闪光灯信息（`TorchController.prewarm`）。没有摄像头的设备什么也不做。
  `CameraSession` 打开时 future 已经完成就直接绑定。

## 一屏的写法

每屏三块：

1. **UiState**：纯数据 `data class`，预览里能直接构造。
2. **ViewModel**：构造参数从 `AppContainer` 里拿，对外只暴露 `StateFlow<UiState>`。
3. **界面**：`XxxRoute` 绑 ViewModel，`XxxScreen(state, 回调…)` 只收状态，带 `@Preview`。

```kotlin
class LightMeterViewModel(sources: DataSources) : ViewModel() {
    val state: StateFlow<LightMeterUiState> =
        (sources.sensor(DataSourceId.LIGHT)?.readings ?: emptyFlow())
            .map { LightMeterUiState(lux = it.x) }
            .stateInScreen(viewModelScope, LightMeterUiState())
}

@Composable
fun LightMeterRoute(nav: AppNavigator) {
    val vm = appViewModel { LightMeterViewModel(it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    LightMeterScreen(state, onBack = nav::back)
}
```

- ViewModel 要在进程被系统回收后恢复一点界面状态（例如首页选中的页签）时，用
  `appViewModelWithSavedState { container, savedStateHandle -> HomeViewModel(…, savedStateHandle) }`，
  和 `appViewModel` 一样从 `AppContainer` 取依赖，多一个 `SavedStateHandle`。不需要的页面照常用 `appViewModel`。
- 用 `collectAsStateWithLifecycle()`，页面不在前台时停止收集。高频读数（每帧刷新）的页面用 `collectAsStateWhenSettled()`，
  转场期间不订阅（见上面「页面转场」）。
- 用 `stateInScreen(...)`（`WhileSubscribed(1 s)`），不要自己写 `SharingStarted.Eagerly`，否则离开页面后传感器不关。
- 刷新节拍分两档（`core/source/FramePacing.kt`）：
  - 工具页、数据源详情页：传感器按 60 Hz 注册（`SENSOR_PERIOD_MICROS`，16667 µs），界面**每帧最多一次、最多 60 Hz**
    （`MAX_REFRESH_HZ`）。两次刷新至少隔 `MIN_FRAME_INTERVAL_NANOS`（15 ms）：60 Hz 屏幕每帧刷新，120 Hz 屏幕隔一帧，
    90 Hz 屏幕 45 Hz，144 Hz 屏幕 48 Hz。
  - 一屏很多读数的页面（首页「常用 · 实时读数」和「数据源」页签、分类页的深色实时卡）：`LIST_REFRESH_HZ`（10 Hz），
    传感器用 `sensor.readings(LIST_SENSOR_PERIOD_MICROS)` 订阅（66667 µs，约 15 Hz，同 `SENSOR_DELAY_UI`）。
    `perFrame(maxHz = LIST_REFRESH_HZ)`；几个读数合起来之后再合并一次。慢节拍之间先睡、再按帧等，不在中间的每一帧都醒。
  在拼界面状态、换算、复制快照之前先用 `perFrame()` 合并（上游照常逐条收，下游每帧最多算一次，最后一条一定发出），
  不要再写 `sample(200)` 这类固定间隔。要吃每一条读数的计算（平滑、统计）放在合并之前，并且
  `flowOn(Dispatchers.Default)`，别在主线程上逐条跑。读数不变时也要随时间变的值（时间加权平均）用 `frameTicks()`。
- **平滑**：工具页（水平仪、指南针、测光表、曝光、色温的照度一格）和数据源详情页的主读数区用 One Euro 滤波
  （`core/measure/OneEuroFilter.kt`，参数在 `Smoothing.kt`）：静止时截止频率低（数字和图形稳），动起来时随速度升高
  （跟手）。按连续时间写，和采样率无关；读数停下来（「变了才报」的光线传感器）后输出照样按时间走到最后一条。
  用 `readings.smoothPerFrame(oneEuro(Smoothing.X) { … })`：每条读数都进滤波器，按帧发出 `SmoothedFrame(state, nanos)`，
  没停稳时读数停了也接着每帧发。文字按 `state.at(nanos)` 求值（整度、0.1° 这类最后一位用 `DisplayHysteresis` 防跳）；
  图形（气泡、表盘、游标）把 `state` 这条轨迹交给界面，用 `rememberTrajectoryValue { flow.value }`（ui/theme/Motion.kt）
  在每个显示帧的帧时间上求值，120 Hz 屏幕上也每帧动，不多一点滞后。曲线、原始数据格、统计（最小 / 平均 / 最大）不平滑。
  列表页不平滑（每秒只换 10 次）。时间统一用 `System.nanoTime()`（和 Choreographer 的帧时间同一个基准）。
- 仪表的角度、位置在绘制阶段读（`Modifier.drawBehind { … }`、`graphicsLayer { … }` 里读 `State`），
  只重画不重组。平滑已经在轨迹里了，不要再给它们加跟随动画（`readingFollow` 之类的过渡会让指针落后于手）。
- 主题和组件从 `ui/` 来。

## 数据源

```kotlin
interface DataSource<out R : Reading> {
    val key: SourceKey
    val id: DataSourceId?         // = key.builtinId；厂商私有等没有 DataSourceId 的传感器为 null
    val info: SourceInfo          // name、vendor，各实现有更多字段
    val readings: Flow<R>         // 热流：订阅即开始，replay = 1
}
// 传感器还可以按订阅者要的间隔订阅：SensorSource.readings(periodMicros)
```

- 从 `container.sources` 拿：`sensor(DataSourceId.X)`（九种传感器和计步）、`sensor(key)`（任意传感器）、
  `microphone`、`gnssStatus`、`gnssMeasurements`、`bluetooth`、`location`、`battery`、`wifi`、`cellular`、
  或 `get(id)` / `get(key)`。**本机没有的返回 null**，页面据此显示「本机没有」，不要自己查 `SensorManager`。
  `DataSourceId.pending` 现在没有数据源标着；以后加进目录、还没接上的数据源标上它，`get(id)` 返回 null，也不申请权限。
- 约定：多个页面订阅同一个数据源只注册一次；没人订阅立即注销；app 不在前台时注销，回来后自动恢复。
  所以页面里不需要处理 onPause / onResume。
- 传感器读数 `SensorReading`：`values`（原始数组拷贝）、`timestampNanos`、`accuracy`（系统报告的精度，
  指南针的校准状态用它）、`sampleRateHz`（最近 1 秒实测；「变了才报」的传感器读数不变时为 null）。
  硬件信息 `SensorHardwareInfo`：名称、厂商、量程、分辨率、功耗、最快间隔、上报方式。
- 采样间隔按订阅者要的来，一个传感器只注册一次，按所有订阅者里**最快**的那个注册（`RateSharedFlow`）：
  `readings` 是 `SENSOR_PERIOD_MICROS`（16667 µs，60 Hz），工具页和数据源详情页用；`readings(LIST_SENSOR_PERIOD_MICROS)`
  （66667 µs，约 15 Hz）给列表页。只有列表页在看时按 15 Hz 注册；工具页或详情页一打开，先注销再按 60 Hz 注册，
  共享流不断、列表页照常收（收到的是快的读数）；详情页关了再换回 15 Hz。最快间隔比请求的慢的传感器按自己的最快间隔跑；
  「变了才报」的传感器照旧变了才报，这个间隔只是上限。硬件常按自己支持的档位取整，实际可能比请求的快一些，
  界面每帧只取最新一条，不影响。这两档都远不到 200 Hz，用不着 `HIGH_SAMPLING_RATE_SENSORS`。
  只有振动频谱按更快的间隔订阅：默认档 200 Hz（5 ms），「高采样」档请求传感器的最快速率，Android 12 起超过 200 Hz 要
  `HIGH_SAMPLING_RATE_SENSORS`（普通权限，清单里声明了，安装时就给）。
  硬件信息里的 `requestedPeriodMicros` 是 60 Hz 和最快间隔里较慢的那个（详情页打开时一定按它注册），
  注册时日志标签 `SensorSource` 打印 `periodUs=…`（换间隔时也打一次）；数据源页显示的「实际采样率」是 `sampleRateHz` 的实测值
  （每次注册重新计）。
- 注册和注销（`registerListener` / `unregisterListener`）都排在同一个后台单线程上（`DataSources` 里的
  `Dispatchers.IO.limitedParallelism(1)`，传给 `SensorSource(registration = …)`）：系统的 `SensorManager` 注册、注销共用一把锁，
  首页一次订阅七八个传感器时，在主线程上并发注册会互相等锁（日志里的 `Long monitor contention`）。
  读数回调和共享规则不变：仍然只注册一次、没人订阅立即注销、退后台注销。
- 数据源的单位、轴数、物理参照、所属分类在 `DataSourceId` 上；主读数用 `SensorMath.primaryValue`。
- 位置：`location.currentApproximate()` 一次性拿大致位置（磁偏角、日出日落用），`location.gnssFixes` 是持续卫星定位
  （`LocationFix`：经纬度、海拔、水平精度；卫星天空图、轨迹测量用）。要速度、航向、平均海平面高和各自精度的页面
  （GPS、速度表、海拔的卫星校准）用 `location.gnssLocations`（`GnssLocation`，系统没给的项为 null）。两条流都是每秒一次、共享注册、退后台注销；
  没有权限时流直接结束，不抛异常。`currentApproximate()` 也跟随前后台：等待中退到后台会立即取消并注销监听，回到前台重新请求。
- 麦克风：`AudioFrame`（归一化到 −1..1 的 PCM，20 ms 一帧，目标 48 kHz，实际值在 `sampleRateHz`）。
  系统声明支持 `UNPROCESSED` 时用它，否则或打开失败时用 `VOICE_RECOGNITION`，实际用的音源见 `info`。
  每帧带着实际打开的音源 `audioSource`，换算分贝按它来。
  `microphone.status: StateFlow<MicStatus>` 是 `Idle / Opening / Running(音源、采样率) / Failed(原因)`：
  打不开（`OPEN_FAILED`，常见是通话或带声音的录屏占着）或中途断了（`STREAM_ERROR`）时停在 `Failed`，
  不会自己悄悄重开，也不抛异常；页面显示原因和「重试」按钮，点了调 `microphone.retry()`，已有的订阅者不用重新订阅。
- GNSS 状态：`GnssSnapshot`（`Satellite` 列表：星座、方位角、仰角、C/N0、是否参与定位）。
- 两者都照 `SensorSource` 的写法：`callbackFlow { 打开硬件; awaitClose { 关闭 } }.shareWhileForeground(foreground, scope)`，
  退到后台即释放麦克风、注销 GNSS 回调。
- GNSS 原始观测量：`GnssMeasurementSnapshot`（状态 `STARTING / RUNNING / NOT_SUPPORTED / LOCATION_DISABLED / NOT_ALLOWED`、
  这一历元的 `GnssObservation` 列表、Android 13 起的 AGC 列表）。订阅时同时向 GPS 请求每秒一次定位（很多机型没人定位就不开引擎）。
  `readings` 在 Android 12 起要求完整跟踪（载波相位才连续），数据源页用；`listReadings` 不要求，首页列表用。
  星座字母、频段名、双频、载波相位状态、AGC 在 `GnssMeasurementMath.kt`（纯函数，有单元测试）。
  快照还带这一历元的钟（`GnssClockData`）、固定的钟基准（`ClockReference`：每次订阅第一次拿到的 `fullBiasNanos` / `biasNanos`，
  硬件钟不连续时重取）和接收时刻的 GPS 时；每条观测量带原始量（卫星时间及不确定度、时间偏移、状态位、ADR、伪距率不确定度、
  码型、多路径）和算好的伪距（算不出时 `rangeIssue` 写原因）。伪距、载波相位、多普勒的换算在 `GnssRanging.kt`
  （各星座的时间基准、周 / 日翻转、Galileo 100 ms 模糊度），RINEX 3.05 观测码表和相位对齐在 `RinexCodes.kt`，
  观测文件写出器在 `RinexWriter.kt`，三者都是纯 Kotlin、有单元测试。GNSS 原始观测量页录制时把 RINEX 写成记录的附件。
- 蓝牙：`BleScanSnapshot`（扫描状态 + 最近 10 秒有广播的设备，已按信号排序），每秒一份。只做低延迟 BLE 扫描，
  不做经典蓝牙发现；设备名从广播包读，不需要 `BLUETOOTH_CONNECT`。开始扫描前先过 `ScanStartBudget`（系统限制 30 秒 5 次），
  到上限时状态是 `WAITING`。蓝牙关着时状态是 `BLUETOOTH_OFF`，设备表清空，打开后自动开始。界面只显示地址末两段（`macTail`）。
  本机支持时也收扩展广播（关掉 legacy，只在 1M 主信道上收；`BluetoothScanSource.SCAN_EXTENDED` 一处可关），
  系统回「功能不支持」时改用旧式扫描。快照的 `extendedScan` 说这次扫描收不收（开关关着时为 null，不说成手机不支持）；设备记着发没发过扩展广播、周期广播间隔，广播内容里解出广播名（AD 类型 0x30）。
  `serviceAdverts(uuid16, prefix)` 另开一个带过滤器的扫描（只收某个服务数据 UUID 下、以某几个字节开头的广播），
  每条回调原样发一份、不合并（同一个 UUID 下轮流发几种内容的格式，从每秒快照里会丢；无人机识别用它）。冷流，每个收集者一份，
  退后台即停；和快照共用 `ScanStartBudget`，本机支持时 1M 和长距离主信道都收，连续扫 8 分钟重开一次。

### 电池

`sources.battery`（`core/source/battery/BatterySource.kt`）发 `BatteryReading`：`currentMilliAmps`（充电为正、放电为负；
本机不上报时为 null）、`state: BatteryState`（电量、充电状态、电源、健康、电压、温度、类型、循环次数，系统没给的项为 null）、
`powerWatts`（|V × I|）。

- 订阅时注册 `ACTION_BATTERY_CHANGED` 接收器（粘性广播，注册当下就有一份），同时每 250 ms 读一次
  `BATTERY_PROPERTY_CURRENT_NOW`（电流没有广播，只能轮询，约 4 Hz）。没人订阅、退到后台时注销、停止轮询（`shareWhileForeground`）。
- 电流的换算在 `BatteryCurrent.normalize`（纯函数，有单元测试）。文档说是微安、充电为正，厂商实现不一，所以：
  - **单位看大小**：绝对值 ≥ 20000 一定是微安（按毫安算就超过 20 A），见过一次就认定。没认定时，放电中的小数值按毫安算，
    连续 3 条就认定毫安；充电中的小数值也按毫安算但不拿来认定；方向不明（充满、接着电源没在充）时按文档的微安算。
  - **正负号看充电状态**：没接电源或系统说在放电 → 负数，顺便记下本机放电时报正还是负；充电 → 正数
    （不照记下的约定：模拟器不管充放电都报 +900000，照约定的话充电会一直是负数）；方向不明（充满、接着电源没在充）
    → 照记下的约定，没有约定时原样。
  - 认出来的约定存在数据源里，跨订阅保留；日志标签 `BatterySource` 打印注册、注销和认定的约定（`unit=… inverted=…`）。
- 电压按 mV（个别机型报 V、µV，按大小认），温度是 0.1 °C（−40 到 100 °C 之外当作没报），循环次数只在 Android 14 起读
  （`android.os.extra.CYCLE_COUNT`）。
- 数据源页 `BatteryDetailRoute`：电流读数区、最近 10 秒曲线（纵轴自动取整、总包含 0）、参照（写明上面的猜法）、键值格、
  用到它的工具。电池不在首页列表里，从设备本体分类页「背后的数据源」进入。

### 厂商私有传感器这一组

`DataSourceId.VENDOR_SENSORS` 是一组，不是一个传感器：首页一行显示本机有几个（`HomeSourceRow.Kind.STATIC`，不订阅、没有迷你曲线），
点开是 `VendorSensorsRoute` 列表（`HardwareInventory.vendorSensors`，能订阅的在前、再按名称排，`vendorSensorRows` 有单元测试），
每行点开是通用的传感器数据源页（`SourceKey.Sensor`）。只有一个也列出来，不自动跳过去；一个都没有时 `Hardware.VENDOR_SENSORS`
不存在，首页没有这一行，分类页的药丸是「本机没有」。列表页是静态信息，没有录制 / 导出。

### Wi-Fi 和蜂窝

两者的 `readings` 都**不需要运行时权限**，照上面的写法共享、没人订阅即注销、退后台即注销；日志标签 `WifiSource`、`CellularSource`
打印每次注册和注销。无效值（−127、`Int.MAX_VALUE`、范围外的数）在 `WifiMath` / `CellularMath` 里换成 null，界面写「—」，不写 0。

- **Wi-Fi**（`WifiReading`）：`link`（关闭 / 未连接 / 已连接）、RSSI、频率、信道（由频率推出）、协商速率、代际（Android 11 起）、
  加密方式（Android 12 起）。连上 / 断开靠 `ConnectivityManager` 的网络回调立即重读；数值每 500 ms 读一次
  `WifiManager.getConnectionInfo()`：系统只在信号格数变化时才发广播、才更新回调里的 `WifiInfo`，逐次的 RSSI 只能这样拿。
  只用清单里的普通权限 `ACCESS_WIFI_STATE`、`ACCESS_NETWORK_STATE`。带宽只在扫描结果里有：**已经**有精确位置权限时按 BSSID
  去系统缓存的扫描结果里找（不触发扫描），没有就是 null；这个数据源从不申请位置。
- **周围热点**：`wifi.scans(continuous, rescans)`（`WifiScanSnapshot`，每秒一份，Wi-Fi 信号工具和 Wi-Fi RTT 用）要精确位置权限和
  系统定位开关，页面用权限闸门拿到后再订阅；缺哪样在快照的状态里写明（`WIFI_OFF / LOCATION_OFF / NO_PERMISSION`）。
  结果读系统缓存；主动扫描（`startScan`，`CHANGE_WIFI_STATE`）由 `WifiScanPlanner` 按系统的次数限制安排，不去撞限制：
  `continuous` 为 true 时在限额内一直扫，`rescans` 每发一次就在允许的最早时刻扫一次。冷流，退后台即停。
  测距在 `WifiRttRanger`，权限见下面「权限」里的 `WIFI_RANGING`。
- **蜂窝**（`CellularReading`）：大状态（飞行模式 / 没有 SIM / 无服务 / 在服务中）、制式、主读数那一路 `CellSignal`
  （LTE 的 RSRP、RSRQ、RSSNR；NR 的 SS-RSRP 等；WCDMA、TD-SCDMA、GSM、CDMA 只有它们有的）、卡槽。跟着移动数据用的那张卡。
  信号和服务状态来自 `TelephonyCallback`（Android 10、11 用 `PhoneStateListener`），调制解调器几秒报一次，不轮询；
  制式由信号类型推（LTE 加 NR 是 5G NSA，主读数取 LTE 锚点），卡槽用 `SubscriptionManager` 的静态方法，都**不要 `READ_PHONE_STATE`**。
- **小区身份**：`cellular.cellInfo`（`CellInfoSnapshot`，频段、PCI、信道号、LTE 带宽、是否已注册）要精确位置权限，系统规定的。
  没有权限时流直接结束；页面用权限闸门拿到权限后再订阅，约每 3 秒 `requestCellInfoUpdate` 一次。

### 全部传感器

系统列表里的每一个传感器（包括厂商私有类型）都能列出、打开、读数。目标机型上有几十个，**不会全部订阅**：
清单只是启动时读的静态信息，`SensorSource` 在第一次 `sources.sensor(key)` 时才创建，有人收集 `readings` 时才注册。

```kotlin
// 键：已知类型的默认实例是 Builtin，其余是 Sensor（类型、名称、厂商、唤醒型、同名序号）
sealed interface SourceKey {
    data class Builtin(val id: DataSourceId) : SourceKey
    data class Sensor(val type: Int, val name: String, val vendor: String, val wakeUp: Boolean, val ordinal: Int = 0) : SourceKey
}

// 清单：从 HardwareInventory 拿，已去重、已排序
val entries: List<SensorEntry> = container.hardware.sensors
val vendor = container.hardware.vendorSensorCount
val onChange = container.hardware.onChangeSensorCount
entries.forEach { e -> e.key; e.name; e.typeInfo /* 厂商私有为 null */; e.kind; e.reportingMode; e.subscribable }

// 打开：键会被编码进路由（Routes.dataSource(key)），名称和厂商按 UTF-8 转十六进制，任何字符都安全
nav.openDataSource(entry.key)

// 订阅：和九种传感器一样
val source = container.sources.sensor(entry.key) ?: return       // 键不对或本机没有
source.readings.collect { r -> r.values /* 原始数组 */ }
source.status.collect { s -> /* Idle / Listening / Unavailable(TRIGGER_ONLY | NEEDS_PERMISSION | REGISTER_FAILED) */ }
```

- **标准类型**（`SensorTypes`）带中文名、单位、各轴含义。只写 Android 文档里确定的含义；不确定的轴不写，界面显示 `values[i]`。
  **厂商私有类型**（类型编号 ≥ `Sensor.TYPE_DEVICE_PRIVATE_BASE`）和不认识的编号只显示系统给的字符串类型、名称和原始数组，不猜含义。
- **去重**（`SensorListing`，有单元测试）：
  1. 类型、厂商相同，名称去掉 wakeup / non-wakeup 字样后相同，一个唤醒型一个不是 → 合并为一项（`hasWakeUpVariant`）。
     订阅的代表实例：`getDefaultSensor` 返回的优先，其次非唤醒型，最后第一个。app 只在前台读，用不到唤醒。
  2. 同类型多个实例：名称不同就各占一项。名称也完全相同的，按系统列表顺序第 n 个唤醒型配第 n 个非唤醒型，各自成项，`ordinal` 区分。
  3. 只有已知类型的**默认实例**用 `Builtin` 键；同类型的其他实例用 `Sensor` 键，打开的是原始读数页。
  4. 顺序：首页那几种数据源 → 其余标准类型（按编号）→ 不认识的标准编号 → 厂商私有（按字符串类型、名称）。
- **上报方式**：
  - 连续、变化时、特殊：正常订阅。「变化时」的传感器读数不变就没有新读数，`sampleRateHz` 为 null，界面显示上一次的值。
  - 一次性（显著运动、手势类）：列出，`subscribable = false`，`status` 直接是 `Unavailable(TRIGGER_ONLY)`，不注册。
  - 需要权限的（计步、心率等，见 `SensorTypeInfo.permission`）：列出；数据源层不申请权限，订阅时没有授权，`status` 是
    `Unavailable(NEEDS_PERMISSION)`，不注册。计步器、步伐检测要的「身体活动」由页面用权限闸门申请（计步页和它们的数据源页），
    拿到之前一次也不订阅：没有权限时订阅过一次，数据源就停在「需要权限」，同一采样间隔的订阅还在的话授权后也不会重新注册。
    心率这类身体传感器权限这一版不申请，数据源页只说明。
  - `registerListener` 返回 false 或抛异常：`Unavailable(REGISTER_FAILED)`，不崩溃，`readings` 不发读数。
- 共享注册、没人订阅注销、退后台注销、丢弃非有限值、实测采样率，这些约定对任意传感器都一样。
- `HardwareInventory`：`sensors`（全部清单）、`sensorCount`、`vendorSensors`、`vendorSensorCount`、`onChangeSensorCount`、
  `sensorEntry(key)`、`homeSources`（首页「数据源」一栏，本机有的，按设计稿顺序）。启动时日志标签 `HardwareProbe` 打印每一项和它的键。

### 滚动历史

数据源页和几个工具要画最近几秒的曲线，统一用 `core/source/RollingHistory.kt`：

```kotlin
class SensorChartViewModel(source: SensorSource) : ViewModel() {
    val history: StateFlow<HistorySnapshot> = source.readings
        .historySnapshots(axes = 3)                        // 默认窗口 10 s，每帧最多发一份快照
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, HistorySnapshot.empty(3))
}
// 绘制阶段读：for (i in 0 until s.size) { x = s.xFraction(i); y = s.valueAt(i, axis) }，纵轴范围 s.range()
```

- 放在 core/source、在 ViewModel 里持有：缓冲区不随重组丢失；只有页面在收集时才记录，离开页面就停（和数据源同一套规则）；
  几个页面不必各写一份裁剪逻辑。
- `RollingHistory(axes, windowNanos, capacity, bucketNanos)` 是定长环形缓冲，按读数自带的时间戳裁剪，窗口起点之前多留一个点，
  曲线能画到左边缘。**按格抽稀**：窗口分成 `HISTORY_BUCKETS`（1000）格，一格 10 ms，同一格里第三条读数起只留各分量的
  最低、最高两个点（合成值在原始读数上算好，也取最低、最高）。60 Hz 的传感器每格最多一条，10 秒约 600 个点原样保留；
  硬件给到 200 Hz 也一条不少；再快才合成包络。所以 10 秒窗口最多约 2000 个点（`HISTORY_CAPACITY`），一定装得下整整 10 秒。
  `snapshot()` 返回不可变的 `HistorySnapshot`（`timeAt`、`valueAt`、`magnitudeAt`、`xFraction`、`range`），可以跨线程交给界面；
  `snapshot(select = intArrayOf(…))` 只复制挑出的分量（厂商私有传感器几十个通道、只画一个时用）。
- `historySnapshots` 逐条写缓冲、**每帧最多复制一份快照**（`perFrame`），停下来时最后一条也一定发出；先发一个空快照。
  60 Hz 时每帧复制约 600 个点，三轴加合成值约 14 KB（上限约 2000 个点、48 KB）。非有限值在数据源层已经丢掉了。
- 「变化时」的传感器读数不变时曲线也要往左滚：数据源页用 `holdLast()`（feature/datasource），超过 100 ms 没有新读数后每帧补一个
  和上一条相同的点。
- 界面这一侧用 `ui/HistoryCharts.kt` 的 `rememberHistoryBuffer(vm.history, …)` 把快照流接到 `TimeSeriesChart`：
  只在页面至少 `STARTED` 时收集，每份快照整段替换图表缓冲，只重画图表。三轴加合成值是默认；单分量传
  `lineCount = 1, withMagnitude = false`；分量多于三个（四元数、厂商私有的原始数组）用 `axes = listOf(…)` 按下标挑线。
  缓冲最多 16 条线。参数详见 `docs/design-system.md`。

### 加一个新的数据源

新建 `core/source/<名字>/XxxSource.kt`，实现 `DataSource<你的读数>`，在 `DataSources` 里加一个属性
（这一步要动 core，先说一声）。需要权限的数据源，没有权限时 `close()` 而不是抛异常。

## 不走数据源的硬件

下面几样不是「订阅一条读数流」的形状，各有自己的封装，都在 `core/` 里。规矩和数据源一样：页面开着才用，离开页面、退到后台就放开。

- **相机**（`core/camera`）：页面里用 `rememberCameraSession` + `CameraPreview`，生命周期和转场的处理见上面「页面转场」。
  手电、频闪仪用 `TorchController`（不要相机权限）。相机会话、闪光灯、AR 会话同一时刻只有一方能用，由 `CameraArbiter` 协调。
- **发声**（`core/audio`）：`AudioOutput` 开一条播放线程，反复向 `AudioGenerator.render` 要下一段 PCM，起停带淡入淡出。
  停下的原因在 `StopReason`（用户自己停、失去音频焦点、耳机拔出、打不开、中途出错），页面按 `StopReason.message` 说明。
  发声页面在 `XxxRoute` 里放一行 `AudioPageEffects(playing, onStop = vm::stop)`：退到后台、页面开始离开时立即停，发声时保持亮屏。
- **NFC**（`core/nfc`）：`NfcReader` 用前台读卡模式，页面进入时 `start`、离开时 `stop`；标签摘要、NDEF 解析是纯函数。
  `transit/` 只读交通卡的余额和交易记录，不写卡。
- **红外**（`core/ir`）：`IrTransmitter` 包着系统的 `ConsumerIrManager`；`IrEncoder` 把协议、地址、命令编成亮灭时长，
  `Pronto` 解析学习码。
- **GATT**（`core/gatt`）：`GattClient` 一个实例管一次连接，断开后换新实例；读、写、订阅排队逐个执行、各有超时；
  几个收集者订阅同一个特征时共用一个 CCCD。只在 GATT 浏览器页开着时连接，离开即断开。
- **外接手柄、键盘**（`core/input`）：`MainActivity` 的 `dispatchKeyEvent` / `dispatchGenericMotionEvent` 先问 `ExternalInputTap`，
  没有页面挂着监听者时照常分发。手柄与键盘页在前台、转场走完时挂上，离开时摘下；监听者当场取数，不保留事件对象。

## 录制、导出、搜索

- **录制**：工具页用 `core/record/Recorder` 把读数写成一条记录（CSV + 元数据，存在应用私有目录），按钮和状态条是
  `ui/components/RecordingControls.kt`。没有前台服务，只在工具页开着时录，离开页面、退到后台时停止并保存。
  接法、列的约定、时间戳用哪个时钟都在 [`docs/recording.md`](recording.md)，样板是 `feature/sound`。
  记录列表在首页「记录」页签，详情页（曲线、改名、分享、保存、删除）在 `feature/records`，接上的工具不用管。
  一条记录可以再带一个附件（`RecordAttachment`，文件在 `records/attach/`，由 `Recorder.appendAttachment` 在写盘协程上写），
  详情页有附件卡、列表上有小标签；见 `docs/recording.md` 第 5 节。
- **导出一次性文件**（GPX、WAV、传感器清单这类不进「记录」的文件）：`core/export/Exports.kt`。`exportFileName(标题, 扩展名, 时间)` 起名，
  `Exports.newFile` 给出缓存目录 `exports/` 里的位置（顺便清掉 24 小时以前的），写完后 `Exports.shareIntent` 交给系统分享面板，
  或者让用户选位置再 `Exports.copyTo`。文件经 `FileProvider`（`${applicationId}.records`）给出去，不需要存储权限。
- **搜索**（`core/search`、`feature/search`）：首页的搜索按钮打开搜索页，按名称、说明、拼音和拼音首字母找工具和数据源。
  条目由 `CatalogSearch` 从工具目录生成，新加的工具不用另外登记。

## 权限

工具在目录里声明权限（`Tool.permissions`，可选的放 `optionalPermissions`）。页面里：

```kotlin
val gate = rememberPermissionGate(AppPermission.MICROPHONE)
LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }   // 拿到权限才订阅
if (!gate.state.isReady) PermissionPrompt(gate, rationale = stringResource(R.string.sound_rationale))
```

- `gate.state: PermissionUiState`，纯数据，可以传给无状态的 Screen 做预览：
  `status` 是 `NotRequested / Denied / PermanentlyDenied / ApproximateOnly(canUpgrade) / Granted`，
  `locationEnabled` 是系统定位开关（只对 `requiresLocationOn` 的权限有意义：定位权限、Wi-Fi 测距，以及 Android 11 及以下的蓝牙扫描），
  `isReady` = 已授权且定位开关开着，
  `nextAction` 告诉界面该显示哪个按钮（允许 / 去设置 / 打开定位）。
- 动作：`gate.performNextAction()`，或分别 `request()`、`openAppSettings()`、`openLocationSettings()`。
- 状态在进入页面、申请返回、回到前台、定位开关变化时自动重查。
- ViewModel 要等 `isReady` 才订阅需要权限的数据源（见上面的 `setActive`）。权限闸门在页面里，不在 ViewModel 里。
- 清单里声明了、可以真正申请的：`MICROPHONE`、`LOCATION_APPROXIMATE`、`LOCATION_PRECISE`、`CAMERA`、`NEARBY_DEVICES`、
  `NEARBY_DEVICES_CONNECT`、`BLUETOOTH_CONNECT`、`UWB_RANGING`、`WIFI_RANGING`、`ACTIVITY_RECOGNITION`、
  `BLUETOOTH_ADVERTISE`、`BLUETOOTH_PERIPHERAL`、`BLE_CS_RANGING`。
  `PHONE_STATE`、`USB_DEVICE` 只用于目录展示：蜂窝的读数不要 `READ_PHONE_STATE`，USB 由系统按设备弹窗授权。
- 附近设备（蓝牙扫描，`NEARBY_DEVICES`）随系统版本不同：Android 12 起是 `BLUETOOTH_SCAN`（清单里 `neverForLocation`，不要定位权限和
  定位开关）；Android 10、11 是精确位置加系统定位开关（`BLUETOOTH` / `BLUETOOTH_ADMIN` 安装时就有，`maxSdkVersion="30"`），
  名称也写作「精确位置」。见 `nearbyDevicesPermissions(sdkInt)`。
- 系统设置里同属「附近设备」一组的还有几项，各自申请、各自记录，拒绝一个不影响另一个：
  - `NEARBY_DEVICES_CONNECT`（GATT 浏览器选设备）：Android 12 起 `BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT`，系统只弹一次；更低的系统同 `NEARBY_DEVICES`。
  - `BLUETOOTH_CONNECT`（GATT 浏览器带地址直接连一台设备）：Android 12 起只要 `BLUETOOTH_CONNECT`；更低的系统没有运行时权限，页面直接放行。
  - `UWB_RANGING`：Android 12 起的 `UWB_RANGING`；更低的系统没有 UWB 接口，UWB 页直接说明，不用闸门。
  - `WIFI_RANGING`（Wi-Fi RTT）：精确位置，Android 13 起再加 `NEARBY_WIFI_DEVICES`（清单里没有写 `neverForLocation`，测距就是在推断位置），
    系统定位开关也要开着。别的页面读 Wi-Fi 扫描结果只要精确位置。
  - `BLUETOOTH_ADVERTISE`（发 BLE 广播，信标发射）：Android 12 起 `BLUETOOTH_ADVERTISE`；更低的系统靠安装时的 `BLUETOOTH_ADMIN`，
    页面直接放行。见 `bluetoothAdvertisePermissions(sdkInt)`。
  - `BLUETOOTH_PERIPHERAL`（手机当蓝牙外设：BLE 传感器、蓝牙键鼠）：Android 12 起 `BLUETOOTH_ADVERTISE` + `BLUETOOTH_CONNECT`，
    系统只弹一次；更低的系统页面直接放行。见 `bluetoothPeripheralPermissions(sdkInt)`。
  - `BLE_CS_RANGING`（蓝牙测距，信道探测）：Android 16 起 `BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT` + `BLUETOOTH_ADVERTISE` + `RANGING`；
    更低的系统没有这个接口，页面直接说明，不用闸门。见 `bleCsRangingPermissions(sdkInt)`。
- 身体活动（`ACTIVITY_RECOGNITION`）：计步页读计步器、步伐检测前申请。
- 相机：`rememberPermissionGate(AppPermission.CAMERA)`，用途说明没有更具体的说法时用
  `stringResource(AppPermission.CAMERA.defaultRationale!!)`。「仅本次允许」被系统收回后（系统会结束进程），
  回到页面闸门按申请记录重查，状态是 `Denied`（还能再弹），不会误判为永久拒绝。
  手电筒（`CameraManager.setTorchMode`）不需要相机权限。清单里相机、闪光灯都是 `required="false"`，
  没有相机的机器也能安装，对应工具在分类页标「本机不支持」。
- 闸门创建时就是真实状态，已授权的页面不会先闪一下「允许」。
- 「永久拒绝」的判断（`PermissionLogic.looksLikeDialogShown` 判断这次对话框有没有弹出来）：
  - 申请后 350 ms 内就返回，算没弹；
  - 超过 350 ms 时，rationale 由 false 变成 true、或申请期间 Activity 进过 paused、或耗时 ≥ 1 秒，算弹过；
    三条都不满足才算没弹；
  - 没弹就被拒绝，判为永久拒绝，给「去设置」；弹过的拒绝按普通拒绝，下次还给「允许」；
  - 第二次拒绝且 rationale 为 false 时给「去设置」，这条不变（小米系统上 rationale 经常一直是 false）。
  - 拿不准时偏向「弹过」：多一次没反应的点击，比把还能弹的权限第一次拒绝就打成「去设置」好。
- 需要按申请结果决定下一步的页面（例如指南针点「真北」后要切过去）用 `gate.requestAndAwait()`：
  它弹对话框并挂起到系统返回结果，返回更新后的状态；对话框出来得多慢都不会误判。
  不要靠计时或生命周期去猜结果。只想要每次结果的信号时可以订阅 `gate.requestResults`（先订阅再申请）。

  ```kotlin
  // 指南针的真北（CompassScreen.kt 的写法，这里简化）
  scope.launch { if (gate.requestAndAwait().isReady) vm.useTrueNorth() }
  ```
- `PermissionPrompt` 放在主读数区的位置，代替主读数区，不要套在 `InstrumentPanel` 里面。工具页和数据源页都传
  `containerColor = 所属分类的 color.container`；不传时是白卡片，只在没有分类色的地方用。

## 加一个工具

1. `ToolId` 加一个值；`ToolCatalog.all` 里在对应分类的位置加一条：名称、说明、分类、方向、权限、数据源、硬件要求。
2. `strings_catalog.xml` 加 `tool_<名字>`、`tool_<名字>_blurb`，需要的话加 `_tag`；在 `ToolCatalog` 的分区表、
   `usedBy`（「用到它的工具」）和 `sourcesBehind`（分类页「背后的数据源」）里补上。
3. 做页面：`Routes` 加路由、`Routes.toolRoute()` 加映射、`ToolboxNavHost` 加一行，做完后 `implemented = true`。
4. 每类工具数由 `ToolCatalogTest` 锁住，数量变了要同步改测试。

以上前三步都改 core，由负责人统一做。

## 硬件检测

`HardwareProbe` 启动时查一遍（只查系统声明，不打开硬件），结果是 `HardwareInventory`：

- `inventory.dataLayer`：本机有的数据层数据源（v0.0.1 的数据源列表）；`inventory.homeSources`：新设计首页「数据源」一栏。
- `inventory.sensors` 等：全部传感器清单，见上面「全部传感器」。
- `inventory.supports(tool)`：工具的硬件要求是否满足（分类页的「本机不支持」）。
- 相机：`Hardware.BACK_CAMERA`（`FEATURE_CAMERA`，后置）、`Hardware.FLASH`（`FEATURE_CAMERA_FLASH`）。只查系统声明，不打开相机。
- `Hardware.ARCORE`：系统声明了 `FEATURE_CAMERA_AR`，或者装着 ARCore 服务（`com.google.ar.core`）就算有。很多支持 ARCore 的手机并不声明
  这个系统特性；到底能不能用，AR 测量页打开时再问 ARCore（需要安装、需要更新、本机不支持各有说明）。
- NFC、红外发射器、UWB、Wi-Fi RTT、USB 主机模式同样只查系统特性。
- `Hardware.BLUETOOTH_CLASSIC`（`FEATURE_BLUETOOTH`，经典蓝牙）、`Hardware.NFC_HCE`（`FEATURE_NFC_HOST_CARD_EMULATION`，
  NFC 主机卡模拟）、`Hardware.BLUETOOTH_CS`（`android.hardware.bluetooth_le.channel_sounding`，蓝牙信道探测；常量是 API 36 才有的，
  照 UWB 直接写字符串）也只查系统特性。系统版本的要求（读卡器探测要 Android 15、蓝牙测距要 Android 16）不进 `Hardware`，由页面自己判断。

上面两条里的硬件在清单里都是 `required="false"`，没有的机器也能安装，对应工具在分类页标「本机不支持」。

## 目录（对应新设计）

- `ToolCatalog.sections(category)`：分类页的分区（标题、说明、计数文案、工具），`showsSectionCounts` 表示分区标题旁是否带数量。
- `ToolCatalog.header(category).format { id, args -> resources.getString(id, *args) }`（`resources` 取自
  `LocalContext.current.resources`）：头部统计，例如「10 个工具 · 5 个测量，5 个发出」。
- `ToolCatalog.sourcesBehind(category)`：分类页底部「背后的数据源」；`ToolCatalog.usingSource(id)`：数据源页「用到它的工具」。
- `Tool.tag`（卡片上的小标签）、`Tool.cardTitle`（卡片上的名称，水平仪的卡片名和页面标题不同）。
- `HardwareInventory.EVERYTHING` 给预览用。

## 和设计系统的接口

- 分类色、字体、形状都在 `ui/`。目录里只有 `Category` 枚举，不带颜色；界面里用 `ui/CategoryStyle.kt`
  的扩展属性取色：`Category.color`、`DataSourceId.color`（按数据源所属分类），得到 `CategoryColor`。
- `MainActivity` 已经套上 `ToolboxTheme`（固定浅色配色、减少动态效果跟随系统），各屏不需要再套。

## 测试与验证

- 帧数字和基线配置见 `docs/performance.md`：`:baselineprofile` 模块（Macrobenchmark 测帧 + 基线配置生成器）、`tools/perf/` 的脚本、
  profile 包里的掉帧记录（`core/perf`，logcat 标签 `ToolboxJank`）。加了新页面以后要把它加进用户路径、重新生成基线配置。
- `.\gradlew.bat testDebugUnitTest`：目录数量和分区、采样率、共享 / 前台规则、权限推断、路由和键的编码、
  传感器清单去重排序、滚动历史、录制的文件格式和状态、搜索的匹配和排序、红外编码、NDEF 和 GATT 数值解析、
  `core/measure` 的姿态和角度、各屏的纯计算（EV、对数刻度、电平和 FFT、卫星落点……）。
  单元测试是纯 JVM 的 JUnit 4：`android.*` 的类和 `org.json` 在测试里用不了，要测的逻辑写成不碰它们的纯函数。
- 模拟器：`adb emu sensor set light 1234`、`emu sensor set acceleration 0:9.8:0`、
  `emu sensor set magnetic-field 20:30:-40`、`emu geo fix <经度> <纬度>`。
- 退到后台后 `adb shell dumpsys sensorservice` 里不应有本 app 的活动连接；
  日志标签 `SensorSource` / `LocationSource` 会打印每次注册和注销，`PermissionGate` 打印每次申请结果。
