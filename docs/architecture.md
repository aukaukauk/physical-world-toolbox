# 框架说明（给写页面的人）

v0.0.1 第 2 步搭好的非界面框架，v0.0.2 补上全部传感器、滚动历史、相机权限和光与色七个入口（原来的八个里砍掉了放大镜）。写页面之前读这一篇。

## 包结构

```
dev.toolbox
├── ToolboxApp.kt            Application，建 AppContainer
├── MainActivity.kt          唯一的 Activity，竖屏；套主题、放导航图
├── core/
│   ├── AppContainer.kt      手写依赖容器：hardware、sources、catalog、foreground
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
│   │   ├── Tool.kt            ToolId（46 个）+ Tool
│   │   └── ToolCatalog.kt     46 条目录、分区、头部统计、「背后的数据源」「用到它的工具」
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
│   │   ├── location/LocationSource.kt   一次性大致位置 + 持续卫星定位
│   │   ├── audio/MicrophoneSource.kt    48 kHz 单声道 AudioRecord，优先「未处理」音源，退回「语音识别」
│   │   ├── battery/                     电池：BatterySource（广播 + 电流轮询）、BatteryMath（换算，纯函数）
│   │   ├── gnss/GnssStatusSource.kt     GnssStatus 回调 → 卫星列表
│   │   ├── gnss/GnssMeasurementSource.kt 原始观测量（每历元一份）；GnssMeasurementMath.kt 是纯计算
│   │   ├── bluetooth/BluetoothScanSource.kt BLE 扫描，每秒一份设备表；BleDevices.kt 是纯计算
│   │   ├── wifi/WifiSource.kt           当前 Wi-Fi 连接的 RSSI、频率、速率、代际、加密方式（WifiMath 是纯函数）
│   │   └── cellular/CellularSource.kt   服务小区的信号强度、制式；小区身份（CellularMath 是纯函数）
│   ├── permission/          权限：AppPermission、PermissionGate、PermissionPrompt
│   └── nav/                 Routes、AppNavigator、ToolboxNavHost
├── feature/
│   ├── home/ category/ datasource/ light/ level/ compass/ sound/ sky/   每屏一个包
│   └── colorpick/ colortemp/ exposure/ flicker/ torch/ colorgen/ strobe/   光与色（v0.0.2）
└── ui/                      设计系统（主题、组件、CategoryStyle），由设计那边维护
```

## 谁能改哪些文件

| 你在做 | 只改这些 |
| --- | --- |
| 首页 | `feature/home/**`、`res/values/strings_home.xml` |
| 分类页 | `feature/category/**`、`strings_category.xml` |
| 数据源详情页 | `feature/datasource/**`、`strings_datasource.xml` |
| 测光表 / 水平仪 / 指南针 | `feature/light|level|compass/**`、对应的 `strings_light|level|compass.xml` |
| 声级计 | `feature/sound/**`、`strings_sound.xml`、`core/source/audio/MicrophoneSource.kt` |
| 卫星天空图 | `feature/sky/**`、`strings_sky.xml`、`core/source/gnss/GnssStatusSource.kt` |
| 色彩侦测 | `feature/colorpick/**`、`strings_colorpick.xml` |
| 色温估算 | `feature/colortemp/**`、`strings_colortemp.xml` |
| 曝光计算 | `feature/exposure/**`、`strings_exposure.xml` |
| 频闪检测 | `feature/flicker/**`、`strings_flicker.xml` |
| 手电 | `feature/torch/**`、`strings_torch.xml` |
| 颜色发生器 | `feature/colorgen/**`、`strings_colorgen.xml` |
| 频闪仪 | `feature/strobe/**`、`strings_strobe.xml` |

四个相机工具（色彩侦测、色温估算、频闪检测、用相机测光时的曝光计算）共用一份 CameraX 封装。它放在 `core/` 里，由负责人统一加；在那之前先写在自己的包里，不要各自往 core 里加。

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
```

其余 34 个工具的入口也已经接进导航图，每个工具一个包，包里先放了一个空的入口函数（`feature/<包>/<入口>.kt`）：

| 分类 | 工具 → 包 / 入口 |
| --- | --- |
| 声音 | 音调侦测 `pitch/PitchRoute`、示波器 `scope/ScopeRoute`、频谱分析仪 `spectrum/SpectrumRoute`、声学秒表 `actimer/AcousticTimerRoute`、混响时间 `reverb/ReverbRoute`、校表仪 `timegrapher/TimegrapherRoute`、音调发生器 `tonegen/ToneGenRoute`、噪声 / 扫频 `noisegen/NoiseGenRoute`、节拍器 `metronome/MetronomeRoute` |
| 运动与振动 | G 值仪表 `gmeter/GMeterRoute`、姿态仪 `attitude/AttitudeRoute`、振动频谱 `vibration/VibrationRoute`、计步 `steps/PedometerRoute` |
| 尺寸与角度 | 直尺 `ruler/RulerRoute`、量角器 `protractor/ProtractorRoute`、测高仪 `height/HeightRoute`、AR 测量 `armeasure/ArMeasureRoute`、声呐测距 `sonar/SonarRoute`、Wi-Fi RTT `rtt/WifiRttRoute`、UWB `uwb/UwbRoute` |
| 位置与导航 | 海拔与气压趋势 `altitude/AltitudeRoute`、GPS `gps/GpsRoute`、速度表 `speed/SpeedometerRoute`、轨迹测量 `track/TrackRoute`、太阳 / 月亮 `sunmoon/SunMoonRoute` |
| 无线信号 | 蜂窝信号 `cellsignal/CellSignalRoute`、Wi-Fi 信号 `wifisignal/WifiSignalRoute`、蓝牙扫描 `blescan/BleScanRoute`、GATT 浏览器 `gatt/GattRoute`、NFC `nfc/NfcRoute`、红外遥控 `irremote/IrRemoteRoute` |
| 设备本体 | 充电与电池 `battery/BatteryRoute`、USB `usb/UsbRoute`、全传感器列表 `sensorlist/SensorListRoute` |

`Routes.toolRoute(id)` 是每个工具的路由（导航图用它注册），`Routes.tool(id)` 只对目录里 `implemented = true` 的工具返回路由，
所以没做完的工具点不开。做完一个工具：换掉自己包里的入口函数（签名不变，可以挪到包里任意文件），再把目录里的 `implemented` 改成 true。

导航图调的是 `DataSourceRoute(key, nav)`：Builtin 键转给原来的 `DataSourceRoute(source, nav)`，
其余传感器先用一个原始读数页（名称、不可读的原因、`values[i]` 列表）。做数据源页的人可以把它换成正式版式，签名不变。

`AppNavigator` 提供 `back()`、`openCategory(Category)`、`openTool(ToolId)`、`openDataSource(SourceKey)`
（`openDataSource(DataSourceId)` 仍可用，等于 `openDataSource(SourceKey.Builtin(id))`）。
没实现的工具 `openTool` 什么也不做。预览里用 `AppNavigator.Noop`。转场期间的重复点击已经被挡掉。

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
  （不分析、不发拍摄参数、不新打开），预览被占位盖回去，等页面离开组合（离开的转场走完）才解绑。绑定、解绑都在主线程上，
  所以都不放在转场中间。`CameraPreview` 在 settled 以前不建 PreviewView，只画 `CameraViewfinderPlaceholder`；
  第一帧出来（`PreviewView.StreamState.STREAMING`）后占位 150 ms 淡出。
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
  界面每帧只取最新一条，不影响。请求的间隔不短于 5 ms（200 Hz），所以不需要 `HIGH_SAMPLING_RATE_SENSORS` 权限。
  硬件信息里的 `requestedPeriodMicros` 是 60 Hz 和最快间隔里较慢的那个（详情页打开时一定按它注册），
  注册时日志标签 `SensorSource` 打印 `periodUs=…`（换间隔时也打一次）；数据源页显示的「实际采样率」是 `sampleRateHz` 的实测值
  （每次注册重新计）。
- 注册和注销（`registerListener` / `unregisterListener`）都排在同一个后台单线程上（`DataSources` 里的
  `Dispatchers.IO.limitedParallelism(1)`，传给 `SensorSource(registration = …)`）：系统的 `SensorManager` 注册、注销共用一把锁，
  首页一次订阅七八个传感器时，在主线程上并发注册会互相等锁（日志里的 `Long monitor contention`）。
  读数回调和共享规则不变：仍然只注册一次、没人订阅立即注销、退后台注销。
- 数据源的单位、轴数、物理参照、所属分类在 `DataSourceId` 上；主读数用 `SensorMath.primaryValue`。
- 位置：`location.currentApproximate()` 一次性拿大致位置（磁偏角用），`location.gnssFixes` 是持续卫星定位。
  `currentApproximate()` 也跟随前后台：等待中退到后台会立即取消并注销监听，回到前台重新请求。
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
- 蓝牙：`BleScanSnapshot`（扫描状态 + 最近 10 秒有广播的设备，已按信号排序），每秒一份。只做低延迟 BLE 扫描，
  不做经典蓝牙发现；设备名从广播包读，不需要 `BLUETOOTH_CONNECT`。开始扫描前先过 `ScanStartBudget`（系统限制 30 秒 5 次），
  到上限时状态是 `WAITING`。蓝牙关着时状态是 `BLUETOOTH_OFF`，设备表清空，打开后自动开始。界面只显示地址末两段（`macTail`）。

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
  - 需要权限的（计步、心率等，见 `SensorTypeInfo.permission`）：列出，这一轮不申请；订阅时没有授权，`status` 是 `Unavailable(NEEDS_PERMISSION)`，不注册。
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

## 权限

工具在目录里声明权限（`Tool.permissions`，可选的放 `optionalPermissions`）。页面里：

```kotlin
val gate = rememberPermissionGate(AppPermission.MICROPHONE)
LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }   // 拿到权限才订阅
if (!gate.state.isReady) PermissionPrompt(gate, rationale = stringResource(R.string.sound_rationale))
```

- `gate.state: PermissionUiState`，纯数据，可以传给无状态的 Screen 做预览：
  `status` 是 `NotRequested / Denied / PermanentlyDenied / ApproximateOnly(canUpgrade) / Granted`，
  `locationEnabled` 是系统定位开关（只对 `requiresLocationOn` 的权限有意义：定位权限，以及 Android 11 及以下的附近设备），
  `isReady` = 已授权且定位开关开着，
  `nextAction` 告诉界面该显示哪个按钮（允许 / 去设置 / 打开定位）。
- 动作：`gate.performNextAction()`，或分别 `request()`、`openAppSettings()`、`openLocationSettings()`。
- 状态在进入页面、申请返回、回到前台、定位开关变化时自动重查。
- ViewModel 要等 `isReady` 才订阅需要权限的数据源（见上面的 `setActive`）。权限闸门在页面里，不在 ViewModel 里。
- 只有 `MICROPHONE`、`LOCATION_APPROXIMATE`、`LOCATION_PRECISE`、`CAMERA`、`NEARBY_DEVICES` 在清单里声明了，可以真正申请。
- 附近设备（蓝牙扫描）随系统版本不同：Android 12 起是 `BLUETOOTH_SCAN`（清单里 `neverForLocation`，不要定位权限和定位开关）；
  Android 10、11 是精确位置加系统定位开关（`BLUETOOTH` / `BLUETOOTH_ADMIN` 安装时就有，`maxSdkVersion="30"`），
  名称也写作「精确位置」。见 `nearbyDevicesPermissions(sdkInt)`。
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

## 目录（对应新设计）

- `ToolCatalog.sections(category)`：分类页的分区（标题、说明、计数文案、工具），`showsSectionCounts` 表示分区标题旁是否带数量。
- `ToolCatalog.header(category).format { id, args -> resources.getString(id, *args) }`（`resources` 取自
  `LocalContext.current.resources`）：头部统计，例如「8 个工具 · 5 个测量，3 个发出」。
- `ToolCatalog.sourcesBehind(category)`：分类页底部「背后的数据源」；`ToolCatalog.usingSource(id)`：数据源页「用到它的工具」。
- `Tool.tag`（卡片上的小标签）、`Tool.cardTitle`（卡片上的名称，水平仪的卡片名和页面标题不同）。
- `HardwareInventory.EVERYTHING` 给预览用。

## 和设计系统的接口

- 分类色、字体、形状都在 `ui/`。目录里只有 `Category` 枚举，不带颜色；界面里用 `ui/CategoryStyle.kt`
  的扩展属性取色：`Category.color`、`DataSourceId.color`（按数据源所属分类），得到 `CategoryColor`。
- `MainActivity` 已经套上 `ToolboxTheme`（固定浅色配色、减少动态效果跟随系统），各屏不需要再套。

## 测试与验证

- `.\gradlew.bat testDebugUnitTest`：目录数量和分区、采样率、共享 / 前台规则、权限推断、路由和键的编码、
  传感器清单去重排序、滚动历史、
  `core/measure` 的姿态和角度、各屏的纯计算（EV、对数刻度、电平和 FFT、卫星落点……）。
- 模拟器：`adb emu sensor set light 1234`、`emu sensor set acceleration 0:9.8:0`、
  `emu sensor set magnetic-field 20:30:-40`、`emu geo fix <经度> <纬度>`。
- 退到后台后 `adb shell dumpsys sensorservice` 里不应有本 app 的活动连接；
  日志标签 `SensorSource` / `LocationSource` 会打印每次注册和注销，`PermissionGate` 打印每次申请结果。
