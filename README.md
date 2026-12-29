# 物理世界工具箱

一个离线 Android 测量与信号工具箱（Kotlin + Jetpack Compose，minSdk 29 / targetSdk 36 / compileSdk 37.2，仅中文界面，锁定竖屏，无联网权限，仅在录制时后台定位）。安装包在 [Releases](https://github.com/aukaukauk/physical-world-toolbox/releases)，需要 Android 10 或更高版本。每个工具在说明卡中明确写出能测什么、范围、误差来源与失灵条件。

## 当前范围

工具目录定义在 `app/src/main/java/dev/toolbox/core/catalog/ToolCatalog.kt`（唯一事实来源）：当前共登记 **50 个工具**（均已实现可用），分为七类：**光学、声学、惯性、定位、射频、综合、设备本体**；另含首页常用实时读数、全系统传感器/硬件数据源列表与详情页、本地 CSV/RINEX 录制与导出、以及中文/拼音搜索。

权限仅在进入对应页面或触发对应功能时按需申请；离开页面或退到后台时，传感器、麦克风、相机、定位、扫描、蓝牙连接与发声均自动停止并释放。正在录制的除外：离开页面、切到后台、锁屏后继续录制，通知栏里可以随时停止（用相机测的色温不能在后台录制）。缺少对应硬件的工具在分类页自动标记「本机不支持」。

## 构建与检查

需要 Android Studio 2026.2+（自带 JDK 25）与 Android SDK Platform 37.2 / 36。

```powershell
# Windows（macOS / Linux 用 ./gradlew）
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

- **真机试用**请构建 `assembleProfile`（R8 优化 + debug 签名 + 掉帧记录），并用 `adb -s <序列号> install -r` 指定设备安装；为防止误覆盖连着的个人手机，`build.gradle.kts` 默认拦截 `install*` / `connected*` 等面向所有设备的 Gradle 任务。
- **JVM 静态排版截图**见 [`docs/screenshots.md`](docs/screenshots.md)；**帧率基准与基线配置**见 [`docs/performance.md`](docs/performance.md)；**面向开发与智能体的核心约定**见 [`AGENTS.md`](AGENTS.md)。

## 在模拟器上喂传感器数据

```shell
adb -s <序列号> emu sensor set light 1234
adb -s <序列号> emu sensor set acceleration 0:0:9.8
adb -s <序列号> emu sensor set magnetic-field 20:30:-40
adb -s <序列号> emu geo fix 116.39 39.91
```

## 已知物理与验证限制

- 手机内置传感器与麦克风未经计量级校准（如声级计为相对近似值，支持手动偏移校准；屏下光线传感器受屏幕亮度影响；磁力计易受金属与磁场干扰；相机测量受自动曝光/白平衡影响）。
- 计步只在页面打开时运行。应用有两个 Service：`RecordingService` 是后台录制的前台服务，只在用户点「录制」后运行；`TagEmulationService` 由系统 NFC 服务在 NFC 页的「模拟」启用时按需绑定。
- 硬件专用能力（真机麦克风频响、Wi-Fi RTT、NFC 实体卡/交通卡、红外发射、GNSS 原始观测量/RINEX）无法通过模拟器或 JVM 预览代替真机验证。

## 许可

- Space Grotesk 字体（SIL OFL 1.1）：[`licenses/SpaceGrotesk-OFL.txt`](licenses/SpaceGrotesk-OFL.txt)
- JetBrains Mono 字体（SIL OFL 1.1）：[`licenses/JetBrainsMono-OFL.txt`](licenses/JetBrainsMono-OFL.txt)
- ZXing Core（Apache 2.0）：[`licenses/ZXing-Apache-2.0.txt`](licenses/ZXing-Apache-2.0.txt)
- 手柄与键盘页的手柄轮廓取自 OpenGameArt 的 [8th gen console vector gamepad collection](https://opengameart.org/content/8th-gen-console-vector-gamepad-collection)（CC0）
- GPS 页地球的陆地轮廓由 [Natural Earth](https://www.naturalearthdata.com/) 1:50m 数据精简而来（公有领域），生成脚本见 [`tools/build_world_land.py`](tools/build_world_land.py)
- Wi-Fi 页的路由器厂商表由 [IEEE 公开的 MA-L 登记表](https://standards-oui.ieee.org/oui/oui.csv)转换而来，转换脚本见 [`tools/build_wifi_oui.py`](tools/build_wifi_oui.py)
