# 给工具接上录制

声级计（`feature/sound`）是样板，照着它改。存储层在 `core/record`（`RecordStore`、`ActiveRecording`），
录制器 `Recorder` 也在那里；按钮和状态条是 `ui/components/RecordingControls.kt`。
记录列表（首页「记录」页签）和详情页（曲线、改名、分享、保存、删除）已经做好，接上的工具什么都不用管。

## 约定

- 这一版没有前台服务：**录制只在工具页开着时进行**。离开页面、打开别的页面、切到后台、锁屏时停止并**保存**（不丢弃），
  回来后状态条显示「离开了这一页，已自动停止并保存」。数据源这时本来就关了。
- 一条记录一个 CSV：UTF-8 带 BOM、CRLF，第一列是从开始录制算起的秒数，后面每列一个读数；没有读数的格子留空（传 `Double.NaN`）。
  每条上限 2000 万行、200 MB，到了自动停止，状态条写明原因。
- 默认标题「工具名 月日 时:分」，用户可以在详情页改名。

## 1. ViewModel

```kotlin
class XxxViewModel(
    …,
    records: () -> RecordStore,      // { container.records }，录制器在 IO 线程上第一次取
    appScope: CoroutineScope,        // container.appScope：ViewModel 清掉后也要把排队的行写完
) : ViewModel() {
    val recorder = Recorder(store = records, scope = viewModelScope, finishScope = appScope)
    // 读数自带 elapsedRealtimeNanos 时间戳（传感器、麦克风帧）时，用同一个时钟：
    //   Recorder(…, clock = SystemClock::elapsedRealtimeNanos)，再 append(values, reading.timestampNanos)

    private val row = DoubleArray(COLUMNS.size)  // 可以复用，录制器会复制

    // 在吃每一条读数的地方（合并到每帧之前、Default 线程上）追加，不阻塞：
    //   if (recorder.isRecording) { row[0] = …; row[1] = …; recorder.append(row, timestamp) }

    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) recorder.stop()
        else recorder.start(ToolId.XXX, toolName, COLUMNS)
    }

    fun dismissRecording() = recorder.dismiss()

    override fun onCleared() = recorder.close()   // 离开页面：停止并保存
}
```

- 列：`RecordColumn(key, label, unit)`。`key` 只能是小写字母、数字、下划线，各列不重复；`label` 写进 CSV 表头和详情页，
  中文、写清是什么（计权、轴、参考方向）；`unit` 没有就传 null。顺序就是 `append` 里数值的顺序。
- 追加放在**每一条读数**都会经过的地方（`perFrame()` 之前），不要放在界面状态里（那里每帧最多一次，会丢数据）。
- 数据源断了（麦克风被占用、传感器出错）时调用 `recorder.stop(StopCause.SOURCE_LOST)`，状态条会写「数据源中断，已自动停止并保存」。
- 录制中改了会改变数据含义的设置（单位、计权、轴、量程、参考零点）：录制中把它禁用（`recorder.state.value.isActive`），
  或者把这个设置作为一列也录进去。声级计两样都做了：录制中校准标签不能点，每一行也记了当时的校准偏移。

## 2. Route 和 Screen

```kotlin
@Composable
fun XxxRoute(nav: AppNavigator) {
    val vm = appViewModel { XxxViewModel(…, records = { it.records }, appScope = it.appScope) }
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    StopRecordingWhenHidden(vm.recorder)                  // 离开页面、切到后台：停止并保存
    val toolName = stringResource(R.string.tool_xxx)
    XxxScreen(
        …,
        recording = recording,
        onRecord = { vm.toggleRecording(toolName) },
        onOpenRecord = nav::openRecord,                   // 状态条上的「查看」
        onDismissRecording = vm::dismissRecording,
    )
}

// XxxScreen 里，ToolScaffold 的 bottomBar 把原来的 ToolActionRow 换成：
RecordingActionRow(
    state = recording,
    onToggle = onRecord,
    onOpenRecord = onOpenRecord,
    onDismiss = onDismissRecording,
    enabled = permission.isReady,                       // 没有权限、数据源打不开时不能开始（在录时总能停）
    secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
)
```

`RecordingActionRow` 自己处理：空闲「● 录制」，录制中红色「停止 01:23」和上面一条「录制中 · 行数 · 大小 · 只在这一页开着时录制」，
停止后「已保存到记录 · 时长 · 行数」带「查看」（用户停止的几秒后自己消失），到上限、离开页面、出错时写明原因。
只要按钮不要状态条时用 `RecordButton(state, onClick)`。

删掉工具里原来的「后续版本提供」提示（`recordHint`、对应的字符串）。

## 3. 测

- 单元测试：列定义（key 合法、不重复）、追加的值（NaN 的处理）。录制器本身的状态机已经在 `core/record/RecorderTest` 里测过。
- 模拟器：开始 → 时长在走 → 停止 → 「查看」进详情看曲线；录制中按返回、按 Home，回来后「记录」里有这一条、标着正常结束。
