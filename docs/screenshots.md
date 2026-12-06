# 界面截图（不用模拟器）

在 JVM 上把 app 里全部 `@Preview` 画成 PNG，用来先看静态排版：窄屏和大字体下挤不挤、留白对不对、新控件长什么样。
用的是 Robolectric（原生图形模式）+ Roborazzi，ComposablePreviewScanner 从编译好的类里找出所有预览，新加的预览不用登记。
只存图，不做像素比对，图不进仓库。截图只是近似，最终以真机为准。

## 怎么跑

```
.\gradlew.bat :app:testDebugUnitTest -Pscreenshots
```

macOS / Linux 上用 `./gradlew`。

- 加了 `-Pscreenshots`，`testDebugUnitTest` 只画截图，不跑别的单元测试。不加时截图测试和它的测试依赖都不接进来，
  平时的单元测试和安装包都不受影响。
- 只画一部分：`-Pscreenshots=noiserng,ui.components`。逗号分开，不分大小写，预览的名字里含其中一个词就画。
  名字是包名去掉 `dev.toolbox`、文件名、函数名连起来，比如 `feature.noiserng.NoiseRngScreen.NoiseRngCountingPreview`。
  一个都没匹配上时 Gradle 报「No tests found」。
- 第一次运行要下载两个大包：Robolectric 的 Android 框架（`android-all-instrumented`，跟 targetSdk 走，现在是 36，
  约 220 MB，运行时下载到 `~/.m2/repository`）和原生图形库（`nativeruntime-dist-compat`，约 165 MB，Gradle 缓存）。
- 全量约 1300 张，在 4 核的机器上画图本身不到 2 分钟，加上编译约 2 分钟。截图每次都真的画，不会因为「已是最新」或构建缓存跳过。

## 输出

`app/build/outputs/screenshots/`，每次运行先清空：

| 目录 | 画布 |
| --- | --- |
| `phone/` | 常见手机：411 dp 宽，字体 1.0 |
| `narrow/` | 窄屏大字：360 dp 宽，字体 1.3 |
| `declared/` | 预览自己写了 `fontScale` 或 `device` 的，照预览写的画一张（不再画上面两张） |

- 下面按包分目录，文件名是「文件.函数.png」，比如 `phone/feature/noiserng/NoiseRngScreen.NoiseRngCountingPreview.png`。
  一个函数上叠了几个 `@Preview`、又落到同一个目录时，文件名末尾加 `.1`、`.2`。
- 每 dp 2 像素（xhdpi），语言是简体中文。
- `report.tsv`：每张一行（结果、截图名、预览名、毫秒、原因、异常）。`summary.txt`：成功、跳过、失败的张数和跳过的原因，
  有「图和窗口一样高」的也单独计数（见下面），每张画完都更新。

## 怎么画的

- 预览写的宽度（多数是 390）换成上面两种画布的宽度。预览写的高度是按内容挑的画布高度：不超过一屏（914 dp）的是一屏的页面，
  两种画布都照用，窄屏大字这一屏里挤不挤、贴底的按钮和底栏压没压到内容才看得出来；高过一屏的长画布在窄屏大字下乘 1.3
  （进到 10 dp），免得字放大、换行变多以后底部被截掉。
- 没写高度的（也没写 `device`）跟内容走：窗口加高到 4000 dp，只加高窗口、不给内容定高，图按内容的自然高度出。
  图要是和这个窗口一样高（8000 像素），说明内容在 4000 dp 里也放不下，或者用 `fillMaxHeight` 之类撑满了窗口，
  最下面可能被压扁，报告里记成「图和窗口一样高（可能被压扁）」，统计里单独计数、不算成功（JUnit 里照样通过）；
  给预览写上 `heightDp` 再看。
- `LocalInspectionMode` 为 true，和 Android Studio 画预览时一样。Application 换成空的，没有应用的依赖容器。
- 要 ViewModel 或依赖容器、相机、传感器、系统服务才画得出来的预览记成「跳过」，原因写在报告里；别的异常算失败，测试照常报错。
- 一直在动画的预览（比如拿到焦点的输入框，光标一直闪）画了 10 秒还没截完，就停住画面再截，记成「成功（动画停住后截的）」。
- 字体：数字用应用自带的 Space Grotesk；界面文字用 Robolectric 自带的系统字体，拉丁字母是 Roboto，中文是 Noto Sans CJK 简体。
  中文只有常规一档字重，粗体是合成加粗，笔画粗细和真机会有差别，字宽不受影响。

## 代码在哪

- `app/src/screenshots/kotlin/`：截图测试本身（Robolectric），只有带 `-Pscreenshots` 时才并进单元测试。
- `app/src/test/java/dev/toolbox/screenshots/`：画布、文件名、过滤、跳过原因、报告这些不碰 Android 的部分，平时的单元测试也测。
- 要在 Android Studio 里改截图测试，临时在 `gradle.properties` 加一行 `screenshots=true` 再同步，改完删掉；
  它开着时 `testDebugUnitTest` 只画截图。
