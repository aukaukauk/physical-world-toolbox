# 界面截图（JVM 无模拟器预览渲染）

使用 Robolectric 原生图形模式 + Roborazzi + ComposablePreviewScanner 在 JVM 上渲染全部 `@Preview` 为 PNG，用于快速检查窄屏与大字体下的静态排版，不替代真机验证，产出不提交进仓库。

## 运行命令

```powershell
# 全量渲染全部 @Preview（macOS / Linux 用 ./gradlew）
.\gradlew.bat :app:testDebugUnitTest -Pscreenshots

# 按名称子串过滤（逗号分隔、不区分大小写）
.\gradlew.bat :app:testDebugUnitTest -Pscreenshots=noiserng,ui.components

# 仅修改 res/values 字符串后强制重跑
.\gradlew.bat :app:testDebugUnitTest -Pscreenshots --rerun
```

- 带 `-Pscreenshots` 时 `testDebugUnitTest` **只画图、不跑普通单元测试**；提交前仍需单独跑不带该参数的完整检查。
- 首次运行会自动下载 Robolectric 框架包（约 220 MB 至 `~/.m2/repository`）与原生图形库（约 165 MB 至 Gradle 缓存）。

## 输出与画布

输出目录为 `app/build/outputs/screenshots/`（每次运行先清空），附带 `report.tsv` 与 `summary.txt`：

- `phone/`：411 dp 宽、fontScale 1.0（xhdpi，简体中文）
- `narrow/`：360 dp 宽、fontScale 1.3
- `declared/`：自带 `fontScale` 或 `device` 的 `@Preview` 按声明画布单出一张

未声明高度的预览在 4000 dp 窗口内按自然高度渲染；若成图高度顶满 8000 px 会在报告中单列为可能被压扁，需补充 `heightDp` 后再看。

## 已知近似局限

- 仅测静态排版，数据来自预览假状态，不验证硬件/传感器逻辑。
- 中文字体使用 Robolectric 自带 Noto Sans CJK 常规体（粗体为合成加粗，字重观感与真机略有差异）。
- 无状态栏/导航栏，持续动画会在超时后定格截帧，渐进模糊效果在 JVM 渲染中不呈现。
