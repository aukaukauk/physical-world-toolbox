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
  用数字表示状态的列（制式、办法、是否削波）把编码表写在 `label` 的括号里：「制式（1 GSM，2 CDMA，…）」。
  详情页切换看哪一列的那排选项只显示第一个括号之前的字，所以括号前面要是一个能单独看懂、各列不重名的短名字。
  各列都以同一个词开头时（数据源页的列都带传感器名：「光线传感器 照度」「光线传感器 系统报告的精度」），选项上再去掉这个词。
- 追加放在**每一条读数**都会经过的地方（`perFrame()` 之前），不要放在界面状态里（那里每帧最多一次，会丢数据）。
- 「变了才报」的数据源（光线、蜂窝信号）读数不变时没有新行，这是如实的，不按固定节拍补行；
  但开始录制时先补一行手里最新的读数，免得读数一直不变时整条记录是空的（`feature/light`、`feature/cellsignal`，
  数据源页里的蜂窝小区和不是持续上报的传感器）。
- 读数很密、或者一条读数是一整段频谱时，录摘要而不是原样照录：振动每秒 4 行，频谱每 0.05 秒一行（峰值、总电平、各倍频程）。
  每秒不要超过约 100 行。
- 数据源断了（麦克风被占用、传感器出错）时调用 `recorder.stop(StopCause.SOURCE_LOST)`，状态条会写「数据源中断，已自动停止并保存」。
- 录制中改了会改变数据含义的设置（单位、计权、轴、量程、参考零点）：录制中把它禁用（`recorder.state.value.isActive`），
  或者把这个设置作为一列也录进去。声级计两样都做了：录制中「校准」按钮不能点，每一行也记了当时的校准偏移。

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
状态条出现时从按钮上方展开、消失时收起，正文底部的留白跟着平滑变化；「录制中」→「已保存」是原地淡出淡入换内容，
「正在保存」那一瞬间录制中的条留着不动。时长、行数每秒更新不触发过渡。「减少动态效果」时直接出现和消失。
只要按钮不要状态条时用 `RecordButton(state, onClick)`；自己排状态条和按钮时用 `RecordingStatus(state, onOpenRecord, onDismiss, gap = 10.dp)`，
间距算在状态条里跟着展开（放进 `spacedBy` 的 Column 时状态条出现那一下间距会跳 10 dp）。

## 3. 记录是谁录的：`tool` 和 `sourceKey`

`recorder.start(tool, toolName, columns, sourceKey)` 的前两个参数和 `sourceKey` 决定「记录」页签里这一条显示成什么
（`feature/records/RecordOrigin.kt`）：

- 工具页：`tool = ToolId.XXX`，`toolName` 是工具名。读数来自某一个数据源时再传
  `sourceKey = SourceKey.Builtin(DataSourceId.X).encode()`（蜂窝信号、测光表、频谱、电池都传了）；
  这条记录仍然算工具的，显示工具的名字、分类色和「打开工具」。
- 数据源详情页：`tool = null`，`toolName` 传页面标题，`sourceKey = key.encode()`。
  记录显示数据源的名字、图标和「数据源」标签；这台手机上有这个数据源时详情页有「打开〈数据源名〉」。
  数据源页录的是原始读数（各分量、原始数组的每一项），不是工具页那种换算、平滑过的量。
- 同一个量在工具页和数据源页都录时，列的 `key`、名称、单位、编码保持一致（不要跨 feature 包引用，各写一份，
  用单元测试逐项核对：电池、蜂窝都是这样）。
- 数据源详情页共用的部件在 `feature/datasource`：`sourceRecorder(…)`（时钟是 `elapsedRealtimeNanos`，追加时传读数自带的时间戳）、
  `SourceActionBar`（「● 录制」加「导出 CSV」的底部按钮行）、`RecentRows` 加 `SourceCsvExporter`
  （「导出 CSV」导出最近 10 秒的行，列和录制的一样）、`RowThrottle`（快的数据源每秒最多约 100 行）。

## 4. 一次性导出的文件

不是「从现在开始录」，而是把手里已有的东西存成一个文件（轨迹的 GPX、噪声的 WAV、传感器清单和数据源页的「导出 CSV」）：
用 `core/export/Exports.kt`。`exportFileName(名称, 扩展名, 时间)` 起名，`Exports.newFile` 在 `cache/exports` 下建文件，
在 IO 线程上写完后 `Exports.shareIntent` 打开系统分享面板，要「保存到…」时用 `CreateDocument` 加 `Exports.copyTo`。
CSV 的写法和记录一致：UTF-8 带 BOM、CRLF、第一行表头、数值用 `Locale.ROOT` 的普通十进制、非有限值留空。

## 5. 附件：CSV 之外再带一个文件

有的数据除了每行一组数，还要存成行业通用的格式（GNSS 原始观测量页的 RINEX 观测文件）。这时一条记录带一个附件，
和 CSV 放在一起、一起删、一起算进占用的空间，详情页有一张附件卡（是什么、多大，「分享附件」「保存到…」），
列表上打一个小标签（RINEX 是「RINEX」，别的是「附件」）。

```kotlin
recorder.start(tool = null, toolName = title, columns = COLUMNS, sourceKey = KEY,
    attachment = RecordAttachment(kind = "rinex_obs", extension = "obs", displayName = "RINEX 3.05 观测文件",
        mimeType = "application/octet-stream"))
// 每来一份读数：照常 append 一行，再排一个写附件的代码块
recorder.append(row, timestampNanos)
recorder.appendAttachment { sink -> writer.write(snapshot, sink) }   // 在写盘协程上执行，不阻塞读数线程
```

- `kind` 是稳定的类型标识（小写字母、数字、下划线），界面按它出标签和说明，已知的在 `RecordAttachmentKinds`；
  `extension` 是文件后缀；`mimeType` 是分享、另存时给系统的类型。文件在 `records/attach/<记录 id>.<后缀>`，
  FileProvider 的 `res/xml/record_paths.xml` 已经登记，接收方看到的文件名是「记录标题_日期时间.后缀」（和 CSV 同一个前缀）。
- 一个代码块是一个完整单元（例如一个历元）。`AttachmentSink.append` 写到文件尾，`overwrite` 原地改已经写下的字节
  （例如头部里预留的定长区域）。块里抛异常时文件截回块开始时的长度；先改头部、再追加正文。
- 代码块按调用顺序在附件自己的写盘协程上执行，里面用到的状态（例如写出器）只在那里碰，不要和读数线程共享；
  传进去的读数要是不可变的。
- 崩溃恢复：每个块写完记下长度，最多每秒写一次元数据旁文件；进程被杀后重开时附件截回旁文件里的长度，
  所以附件到最后一个登记过的完整单元为止都是好的（最多丢最后一秒）。格式本身要保证「截在任一单元之后都合法」，
  例如 RINEX 头部不写 `TIME OF LAST OBS` 这种事后才知道的项。
- 上限：附件单独有 200 MB 上限（`RecordingLimits.attachmentBytes`），到了自动停止，原因「附件达到上限」；
  代码块排队太多（256 个）和行一样按「写盘跟不上」停止；块里出别的错时整条记录按写入出错收尾，已经写完的单元留着。
- 录制中的附件大小在 `RecorderState.Recording.attachmentBytes`，保存后在 `Saved.attachmentBytes`。
- 老记录（没有附件的那几项）照常读，没有附件。

## 6. 测

- 单元测试：列定义（key 合法、不重复）、追加的值（NaN 的处理）。录制器本身的状态机已经在 `core/record/RecorderTest` 里测过，
  附件的存储、恢复、上限在 `core/record/RecordAttachmentTest`。
- 模拟器：开始 → 时长在走 → 停止 → 「查看」进详情看曲线；录制中按返回、按 Home，回来后「记录」里有这一条、标着正常结束。
