# 框架说明（给写页面的人）

v0.0.1 第 2 步搭好的非界面框架。写页面之前读这一篇。

## 包结构

```
dev.toolbox
├── ToolboxApp.kt            Application，建 AppContainer
├── MainActivity.kt          唯一的 Activity，竖屏；套主题、放导航图
├── core/
│   ├── AppContainer.kt      手写依赖容器：hardware、sources、catalog、foreground
│   ├── ViewModelSupport.kt  appViewModel { … }、stateInScreen(…)
│   ├── measure/             共用的姿态 / 角度计算（纯函数，有单元测试）
│   │   ├── TiltMath.kt        重力 → 倾角（左右、前后、总倾角），首页和水平仪共用
│   │   ├── HeadingMath.kt     旋转向量或加速度计 + 磁力计 → 磁北方向角、八方位，首页和指南针共用
│   │   ├── AngleMath.kt       角度归一化、跨 0° / 360° 的最短差和插值
│   │   └── LowPass.kt         按时间常数的一阶低通
│   ├── catalog/             工具目录（纯数据，无界面类型）
│   │   ├── Category.kt        七个分类 + Direction（测 / 发）
│   │   ├── Hardware.kt        硬件枚举 + HardwareRequirement（anyOf）
│   │   ├── DataSourceId.kt    数据层数据源：分类、单位、轴数、物理参照
│   │   ├── Tool.kt            ToolId（47 个）+ Tool
│   │   └── ToolCatalog.kt     47 条目录
│   ├── source/              数据源
│   │   ├── DataSource.kt      DataSource<R> 接口、Reading、SourceInfo、shareWhileForeground
│   │   ├── SensorSource.kt    九种 SensorManager 传感器
│   │   ├── DataSources.kt     全部数据源的入口（按 id 取）
│   │   ├── HardwareProbe.kt   启动时检测硬件 → HardwareInventory
│   │   ├── ForegroundTracker.kt
│   │   ├── SampleRateMeter.kt / SensorMath.kt
│   │   ├── location/LocationSource.kt   一次性大致位置 + 持续卫星定位
│   │   ├── audio/MicrophoneSource.kt    48 kHz 单声道 AudioRecord，优先「未处理」音源，退回「语音识别」
│   │   └── gnss/GnssStatusSource.kt     GnssStatus 回调 → 卫星列表
│   ├── permission/          权限：AppPermission、PermissionGate、PermissionPrompt
│   └── nav/                 Routes、AppNavigator、ToolboxNavHost
├── feature/
│   └── home/ category/ datasource/ light/ level/ compass/ sound/ sky/   每屏一个包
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
@Composable fun DataSourceRoute(source: DataSourceId, nav: AppNavigator)
@Composable fun LightMeterRoute(nav: AppNavigator)   // feature/light
@Composable fun LevelRoute(nav: AppNavigator)        // feature/level
@Composable fun CompassRoute(nav: AppNavigator)      // feature/compass
@Composable fun SoundLevelRoute(nav: AppNavigator)   // feature/sound
@Composable fun SkyViewRoute(nav: AppNavigator)      // feature/sky
```

`AppNavigator` 提供 `back()`、`openCategory(Category)`、`openTool(ToolId)`、`openDataSource(DataSourceId)`。
没实现的工具 `openTool` 什么也不做。预览里用 `AppNavigator.Noop`。转场期间的重复点击已经被挡掉。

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

- 用 `collectAsStateWithLifecycle()`，页面不在前台时停止收集。
- 用 `stateInScreen(...)`（`WhileSubscribed(1 s)`），不要自己写 `SharingStarted.Eagerly`，否则离开页面后传感器不关。
- 传感器每秒几十条读数。仪表的角度、位置在绘制阶段读（`Modifier.drawBehind { … }`、`graphicsLayer { … }`
  里读 `State`），不要让整屏随每条读数重组。
- 主题和组件从 `ui/` 来。

## 数据源

```kotlin
interface DataSource<out R : Reading> {
    val id: DataSourceId
    val info: SourceInfo          // name、vendor，各实现有更多字段
    val readings: SharedFlow<R>   // 订阅即开始，replay = 1
}
```

- 从 `container.sources` 拿：`sensor(DataSourceId.X)`（九种传感器）、`microphone`、`gnssStatus`、`location`、
  或 `get(id)`。**本机没有的返回 null**，页面据此显示「本机没有」，不要自己查 `SensorManager`。
- 约定：多个页面订阅同一个数据源只注册一次；没人订阅立即注销；app 不在前台时注销，回来后自动恢复。
  所以页面里不需要处理 onPause / onResume。
- 传感器读数 `SensorReading`：`values`（原始数组拷贝）、`timestampNanos`、`accuracy`（系统报告的精度，
  指南针的校准状态用它）、`sampleRateHz`（最近 1 秒实测；「变了才报」的传感器读数不变时为 null）。
  硬件信息 `SensorHardwareInfo`：名称、厂商、量程、分辨率、功耗、最快间隔、上报方式。
- 采样间隔统一是 `SENSOR_DELAY_GAME`（约 50 Hz，模拟器上可能更高）。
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
  `locationEnabled` 是系统定位开关（只对定位权限有意义），`isReady` = 已授权且定位开关开着，
  `nextAction` 告诉界面该显示哪个按钮（允许 / 去设置 / 打开定位）。
- 动作：`gate.performNextAction()`，或分别 `request()`、`openAppSettings()`、`openLocationSettings()`。
- 状态在进入页面、申请返回、回到前台、定位开关变化时自动重查。
- ViewModel 要等 `isReady` 才订阅需要权限的数据源（见上面的 `setActive`）。权限闸门在页面里，不在 ViewModel 里。
- 只有 `MICROPHONE`、`LOCATION_APPROXIMATE`、`LOCATION_PRECISE` 在清单里声明了，可以真正申请。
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
2. `strings_catalog.xml` 加 `tool_<名字>` 和 `tool_<名字>_blurb`。
3. 做页面：`Routes` 加路由、`Routes.tool()` 加映射、`ToolboxNavHost` 加一行、`implemented = true`。
4. 每类工具数由 `ToolCatalogTest` 锁住，数量变了要同步改测试。

以上前三步都改 core，由负责人统一做。

## 硬件检测

`HardwareProbe` 启动时查一遍（只查系统声明，不打开硬件），结果是 `HardwareInventory`：

- `inventory.dataLayer`：本机有的数据层数据源（首页「数据源」一栏）。
- `inventory.supports(tool)`：工具的硬件要求是否满足（分类页的「本机不支持」）。
- `HardwareInventory.EVERYTHING` 给预览用。

## 和设计系统的接口

- 分类色、字体、形状都在 `ui/`。目录里只有 `Category` 枚举，不带颜色；界面里用 `ui/CategoryStyle.kt`
  的扩展属性取色：`Category.color`、`DataSourceId.color`（按数据源所属分类），得到 `CategoryColor`。
- `MainActivity` 已经套上 `ToolboxTheme`（固定浅色配色、减少动态效果跟随系统），各屏不需要再套。

## 测试与验证

- `.\gradlew.bat testDebugUnitTest`：目录数量、采样率、共享 / 前台规则、权限推断、路由、
  `core/measure` 的姿态和角度、各屏的纯计算（EV、对数刻度、电平和 FFT、卫星落点……）。
- 模拟器：`adb emu sensor set light 1234`、`emu sensor set acceleration 0:9.8:0`、
  `emu sensor set magnetic-field 20:30:-40`、`emu geo fix <经度> <纬度>`。
- 退到后台后 `adb shell dumpsys sensorservice` 里不应有本 app 的活动连接；
  日志标签 `SensorSource` / `LocationSource` 会打印每次注册和注销，`PermissionGate` 打印每次申请结果。
