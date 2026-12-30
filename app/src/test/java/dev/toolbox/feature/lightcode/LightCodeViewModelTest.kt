package dev.toolbox.feature.lightcode

import dev.toolbox.core.settings.MemoryToolOptions
import dev.toolbox.core.settings.ToolOptions
import java.io.File
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LightCodeViewModelTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val dispatcher = UnconfinedTestDispatcher()
    private var nowNanos = 0L

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val written = mutableListOf<Pair<String, ByteArray>>()

    private fun viewModel(
        store: ReceivedFileStore = ReceivedFileStore { name, data ->
            written += name to data
            File(temp.root, name).also { it.writeBytes(data) }
        },
        canReceive: Boolean = true,
        clock: () -> Long = { nowNanos },
        io: CoroutineDispatcher = dispatcher,
        options: ToolOptions = ToolOptions.None,
    ) = LightCodeViewModel(
        store, canReceive, compute = dispatcher, io = io, random = Random(1), clock = clock,
        // 每 10 毫秒刷新一次的屏幕
        awaitFrame = {
            delay(10)
            clock()
        },
        options = options,
    )

    /** 读文件挂在这个调度器上，直到 `runCurrent` 才真正读。 */
    private fun slowIo() = StandardTestDispatcher(dispatcher.scheduler)

    private fun schedulerClock(): () -> Long = { dispatcher.scheduler.currentTime * 1_000_000 }

    // ── 发送 ──

    @Test
    fun `opens with the mode and speed used last time`() {
        val options = MemoryToolOptions()
        viewModel(options = options).run {
            selectFps(30)
            selectKind(PayloadKind.FILE)
            selectMode(TransferMode.RECEIVE)
        }
        val state = viewModel(options = options).state.value
        assertEquals(TransferMode.RECEIVE, state.mode)
        assertEquals(PayloadKind.FILE, state.send.kind)
        assertEquals(30, state.send.fps)
        // 没有后置相机的机器收不了，不停在接收页
        assertEquals(TransferMode.SEND, viewModel(canReceive = false, options = options).state.value.mode)
    }

    @Test
    fun `a speed that is no longer offered falls back`() {
        val options = MemoryToolOptions(mutableMapOf("speed" to "12"))
        assertEquals(TransferSpeed.DEFAULT, viewModel(options = options).state.value.send.fps)
    }

    @Test
    fun `starts on send with the sample text ready`() {
        val vm = viewModel()
        val state = vm.state.value
        assertEquals(TransferMode.SEND, state.mode)
        assertEquals(SendStatus.READY, state.send.status)
        assertTrue(state.send.ready)
        assertTrue(state.canReceive)
        assertEquals(0L, vm.sendFrame.value!!.seq)
    }

    @Test
    fun `start does nothing until a file is picked`() {
        val vm = viewModel()
        vm.selectKind(PayloadKind.FILE)
        vm.startSending()
        assertFalse(vm.state.value.send.playing)
        assertNull(vm.sendFrame.value)
    }

    @Test
    fun `typing counts utf8 bytes`() {
        val vm = viewModel()
        vm.setText("你好")
        assertEquals(6, vm.state.value.send.textBytes)
        assertEquals(SendStatus.READY, vm.state.value.send.status)
    }

    @Test
    fun `playing steps through frames at the chosen rate and stops cleanly`() = runTest(dispatcher) {
        val vm = viewModel(clock = schedulerClock())
        vm.setText("hello")
        vm.selectFps(5)
        vm.startSending()
        assertTrue(vm.state.value.send.playing)
        assertEquals(0L, vm.sendFrame.value!!.seq)
        assertEquals(1, vm.sendFrame.value!!.k)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(5L, vm.sendFrame.value!!.seq)
        vm.stopSending()
        assertFalse(vm.state.value.send.playing)
        // 停下后回到第 0 帧，不再往前走
        assertEquals(0L, vm.sendFrame.value!!.seq)
        advanceTimeBy(1_000)
        assertEquals(0L, vm.sendFrame.value!!.seq)
    }

    @Test
    fun `before playing the panel shows the first frame of the current content`() = runTest(dispatcher) {
        val vm = viewModel(clock = schedulerClock())
        val sample = vm.sendFrame.value!!
        vm.setText("hello")
        val preview = vm.sendFrame.value!!
        assertFalse(preview.colors.contentEquals(sample.colors))
        assertEquals(0L, preview.seq)
        // 点开始后的第一帧和预览的一模一样（同一个会话号）
        vm.startSending()
        assertArrayEquals(preview.colors, vm.sendFrame.value!!.colors)
        vm.stopSending()
        // 删成空白：回到默认内容；改发文件、还没选：没有码
        vm.setText("   ")
        assertNotNull(vm.sendFrame.value)
        vm.selectKind(PayloadKind.FILE)
        assertNull(vm.sendFrame.value)
    }

    @Test
    fun `switching to receive or going to the background stops playing`() = runTest(dispatcher) {
        val vm = viewModel(clock = schedulerClock())
        vm.setText("hello")
        vm.startSending()
        vm.selectMode(TransferMode.RECEIVE)
        assertFalse(vm.state.value.send.playing)
        assertEquals(0L, vm.sendFrame.value!!.seq)
        vm.selectMode(TransferMode.SEND)
        vm.startSending()
        assertTrue(vm.state.value.send.playing)
        vm.onBackground()
        assertFalse(vm.state.value.send.playing)
    }

    @Test
    fun `the speed changes while playing, content changes stop it`() = runTest(dispatcher) {
        val vm = viewModel(clock = schedulerClock())
        vm.setText("hello")
        vm.selectFps(5)
        vm.startSending()
        // 换速度：已经排好的这一帧照旧，之后按新的间隔
        vm.selectFps(10)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(1L, vm.sendFrame.value!!.seq)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(11L, vm.sendFrame.value!!.seq)
        assertTrue(vm.state.value.send.playing)
        vm.setText("hello!")
        assertFalse(vm.state.value.send.playing)
        assertEquals("hello!", vm.state.value.send.text)
    }

    @Test
    fun `a sent stream decodes on the other side`() = runTest(dispatcher) {
        val sender = viewModel(clock = schedulerClock())
        val data = Random(3).nextBytes(3_000)
        sender.loadFile { FileRead.Ok("notes.txt", data) }
        sender.startSending()
        val receiver = ReceiveSession()
        var progress = receiver.current
        var frames = 0
        while (progress.phase != ReceivePhase.SOLVING) {
            val frame = sender.sendFrame.value!!
            progress = receiver.offer(TransferFrame.parse(DotCodeCodec.decode(frame.colors)!!)!!, frames.toLong())
            advanceTimeBy(50)
            runCurrent()
            frames++
            assertTrue(frames < 50)
        }
        sender.stopSending()
        val file = receiver.finish(0).content as TransferContent.File
        assertEquals("notes.txt", file.name)
        assertArrayEquals(data, file.data)
    }

    @Test
    fun `every frame stays up for the same number of display refreshes`() = runTest(dispatcher) {
        val vm = viewModel(clock = schedulerClock())
        vm.setText("hello")
        vm.selectFps(20)
        vm.startSending()
        val shownAt = mutableListOf<Long>()
        var last = -1L
        repeat(500) {
            val seq = vm.sendFrame.value!!.seq
            if (seq != last) shownAt += dispatcher.scheduler.currentTime
            last = seq
            advanceTimeBy(1)
            runCurrent()
        }
        vm.stopSending()
        assertEquals(listOf(50L), shownAt.zipWithNext { a, b -> b - a }.distinct())
    }

    @Test
    fun `loading a file covers ok, too large and unreadable`() {
        val vm = viewModel()
        vm.loadFile { FileRead.Ok("a.pdf", ByteArray(1_000)) }
        var send = vm.state.value.send
        assertEquals(PayloadKind.FILE, send.kind)
        assertEquals(PickedFile("a.pdf", 1_000), send.file)
        assertTrue(send.ready)
        assertFalse(send.loading)

        vm.loadFile { FileRead.TooLarge("video.mp4") }
        send = vm.state.value.send
        assertEquals(SendStatus.TOO_LARGE, send.status)
        assertFalse(send.ready)

        vm.loadFile { FileRead.Unreadable }
        send = vm.state.value.send
        assertEquals(FileIssue.UNREADABLE, send.fileIssue)
        assertNull(send.file)
        assertEquals(SendStatus.EMPTY, send.status)

        // 文字不受影响，切回去照样能发
        vm.setText("hi")
        vm.selectKind(PayloadKind.TEXT)
        assertTrue(vm.state.value.send.ready)
    }

    @Test
    fun `a picker that cannot open is reported`() {
        val vm = viewModel()
        vm.onPickFailed()
        assertTrue(vm.state.value.send.noPicker)
        assertEquals(PayloadKind.FILE, vm.state.value.send.kind)
        assertEquals(ContentNote.NO_PICKER, contentNote(vm.state.value.send))
        assertFalse(vm.state.value.send.ready)
    }

    @Test
    fun `a picker that cannot open keeps the file already picked`() {
        val vm = viewModel()
        vm.loadFile { FileRead.Ok("a.pdf", ByteArray(1_000)) }
        vm.onPickFailed()
        val send = vm.state.value.send
        assertEquals(PickedFile("a.pdf", 1_000), send.file)
        assertNull(send.fileIssue)
        assertEquals(SendStatus.READY, send.status)
        assertTrue(send.ready)
        assertEquals(ContentNote.NO_PICKER, contentNote(send))
        // 提示说「还能发」，按开始发的就是这个文件
        vm.startSending()
        assertTrue(vm.state.value.send.playing)
        vm.stopSending()
        // 下一次选成了，提示就收起
        vm.loadFile { FileRead.Ok("b.pdf", ByteArray(10)) }
        assertFalse(vm.state.value.send.noPicker)
        assertEquals(ContentNote.FILE_SIZE, contentNote(vm.state.value.send))
    }

    @Test
    fun `a slow file read does not block sending text`() = runTest(dispatcher) {
        val vm = viewModel(io = slowIo())
        vm.loadFile { FileRead.Ok("cloud.pdf", ByteArray(1_000)) }
        assertTrue(vm.state.value.send.loading)
        assertFalse(vm.state.value.send.ready)
        vm.selectKind(PayloadKind.TEXT)
        vm.setText("hello")
        val send = vm.state.value.send
        assertTrue(send.loading)
        assertFalse(send.loadingFile)
        assertTrue(send.ready)
        vm.startSending()
        assertTrue(vm.state.value.send.playing)
        // 读完以后文件也就绪，但不会把选择改回文件，也不打断正在发的文字
        runCurrent()
        val after = vm.state.value.send
        assertTrue(after.playing)
        vm.stopSending()
        assertEquals(PayloadKind.TEXT, after.kind)
        assertEquals(PickedFile("cloud.pdf", 1_000), after.file)
        assertFalse(after.loading)
    }

    @Test
    fun `a background file result never interrupts text or replaces its session`() = runTest(dispatcher) {
        for (result in listOf(FileRead.Ok("cloud.pdf", ByteArray(1000)), FileRead.TooLarge("large"), FileRead.Unreadable)) {
            val vm = viewModel(io = slowIo(), clock = schedulerClock())
            vm.loadFile { result }
            vm.selectKind(PayloadKind.TEXT)
            vm.setText("先把这段话发完")
            vm.startSending()
            fun current() = TransferFrame.parse(DotCodeCodec.decode(vm.sendFrame.value!!.colors)!!)!!
            val first = current()
            runCurrent()
            assertFalse(vm.state.value.send.loading)
            assertEquals(PayloadKind.TEXT, vm.state.value.send.kind)
            assertTrue(vm.state.value.send.playing)
            advanceTimeBy(1200)
            val next = current()
            assertTrue(next.seq > first.seq)
            assertEquals(first.sessionId, next.sessionId)
            vm.stopSending()
            assertEquals(first.sessionId, current().sessionId)
            vm.selectKind(PayloadKind.FILE)
            val after = vm.state.value.send
            assertEquals(result is FileRead.Ok, after.ready)
            when (result) {
                is FileRead.Ok -> assertEquals(PickedFile(result.name, result.data.size), after.file)
                is FileRead.TooLarge -> assertEquals(FileIssue.TOO_LARGE, after.fileIssue)
                FileRead.Unreadable -> assertEquals(FileIssue.UNREADABLE, after.fileIssue)
            }
        }
    }

    @Test
    fun `picking again while reading drops the first read`() = runTest(dispatcher) {
        val vm = viewModel(io = slowIo())
        vm.loadFile { FileRead.Ok("first.bin", ByteArray(100)) }
        vm.loadFile { FileRead.Ok("second.bin", ByteArray(2_000)) }
        assertTrue(vm.state.value.send.loading)
        runCurrent()
        val send = vm.state.value.send
        assertEquals(PickedFile("second.bin", 2_000), send.file)
        assertFalse(send.loading)
        // 发出去的也是第二个文件：第一个只有一块，第二个有好几块
        vm.startSending()
        val stream = TransferContainer.pack(TransferContent.File("second.bin", ByteArray(2_000)))!!
        val k = TransferFrame.blockCount(stream.size, LightCodeFormat.blockSize)
        assertTrue(k > 1)
        assertEquals(k, vm.sendFrame.value!!.k)
        vm.stopSending()
    }

    @Test
    fun `an old frame cannot appear after selecting an empty file slot`() = runTest(dispatcher) {
        val worker = StandardTestDispatcher(testScheduler)
        var callbacks = 0
        lateinit var vm: LightCodeViewModel
        vm = LightCodeViewModel(
            store = { _, _ -> error("没有写文件") },
            compute = worker,
            clock = { testScheduler.currentTime * 1_000_000L },
            awaitFrame = {
                // 收到时间戳后，发布这一帧前，用户切换到尚未选择文件的页面。
                callbacks++
                vm.selectKind(PayloadKind.FILE)
                testScheduler.currentTime * 1_000_000L + 200_000_000L
            },
        )
        vm.setText("上次内容")
        runCurrent()
        vm.startSending()
        advanceTimeBy(1500)
        runCurrent()
        val state = vm.state.value.send
        check(callbacks == 1)
        check(!state.playing && !state.ready && state.kind == PayloadKind.FILE)
        assertNull(vm.sendFrame.value)
    }

    // ── 接收 ──

    private fun transferFrames(content: TransferContent, sessionId: Int = 77): FountainEncoder =
        FountainEncoder(TransferContainer.pack(content)!!, LightCodeFormat.blockSize, sessionId)

    private val camera = DotCodeTestCamera(fill = 0.75f)

    private fun LightCodeViewModel.see(encoder: FountainEncoder, seq: Long) {
        analyze(camera.shoot(SendFrame(encoder, seq).colors))
        nowNanos += 40_000_000
    }

    @Test
    fun `the analyzer receives text through the camera frame`() {
        val vm = viewModel()
        vm.selectMode(TransferMode.RECEIVE)
        val enc = transferFrames(TransferContent.Text("从屏幕上收到的字"))
        vm.see(enc, 0)
        val receive = vm.state.value.receive
        assertEquals(ReceivePhase.DONE, receive.progress.phase)
        assertEquals(TransferContent.Text("从屏幕上收到的字"), receive.progress.content)
        assertTrue(written.isEmpty())
    }

    @Test
    fun `frames without a code only tick`() {
        val vm = viewModel()
        vm.analyze(camera.shootEmpty())
        val progress = vm.state.value.receive.progress
        assertEquals(ReceivePhase.WAITING, progress.phase)
        assertFalse(progress.anyFrame)
    }

    @Test
    fun `a received file is written to the store`() {
        val vm = viewModel()
        val data = Random(9).nextBytes(1_500)
        val enc = transferFrames(TransferContent.File("photo.jpg", data))
        var seq = 0L
        while (vm.state.value.receive.progress.phase != ReceivePhase.DONE) {
            vm.see(enc, seq++)
            assertTrue(seq < 20)
        }
        val receive = vm.state.value.receive
        assertNotNull(receive.savedFile)
        assertArrayEquals(data, receive.savedFile!!.readBytes())
        assertEquals("photo.jpg", written.single().first)
    }

    @Test
    fun `a store failure is reported`() {
        val vm = viewModel(store = { _, _ -> throw IOException("disk full") })
        vm.see(transferFrames(TransferContent.File("a.bin", ByteArray(10))), 0)
        val receive = vm.state.value.receive
        assertEquals(ReceivePhase.DONE, receive.progress.phase)
        assertNull(receive.savedFile)
        assertEquals(ReceiveOutcome.WRITE_FAILED, receive.outcome)
    }

    @Test
    fun `restart drops the progress and starts a fresh session`() {
        val vm = viewModel()
        val first = transferFrames(TransferContent.File("a.bin", ByteArray(3_000)), sessionId = 1)
        vm.see(first, 0)
        vm.see(first, 1)
        assertEquals(2, vm.state.value.receive.progress.rank)
        vm.restartReceive()
        val reset = vm.state.value.receive
        assertEquals(1, reset.generation)
        assertEquals(ReceiveProgress(), reset.progress)
        // 新的一次接收不记得旧的：换成另一次传输也不算「别的传输」
        val second = transferFrames(TransferContent.File("b.bin", ByteArray(3_000)), sessionId = 2)
        vm.see(second, 0)
        val progress = vm.state.value.receive.progress
        assertEquals(1, progress.rank)
        assertEquals(0, progress.foreign)
        assertFalse(progress.switched)
    }

    @Test
    fun `save and share outcomes are reported`() {
        val vm = viewModel()
        vm.see(transferFrames(TransferContent.File("a.bin", ByteArray(10))), 0)
        var copied: File? = null
        vm.saveReceived { copied = it }
        assertEquals(vm.state.value.receive.savedFile, copied)
        assertEquals(ReceiveOutcome.SAVED, vm.state.value.receive.outcome)
        vm.saveReceived { throw IOException("gone") }
        assertEquals(ReceiveOutcome.SAVE_FAILED, vm.state.value.receive.outcome)
        vm.onShareFailed()
        assertEquals(ReceiveOutcome.SHARE_FAILED, vm.state.value.receive.outcome)
        vm.restartReceive()
        assertNull(vm.state.value.receive.outcome)
        assertNull(vm.state.value.receive.savedFile)
    }

    @Test
    fun `the preview opens once when the content arrives`() {
        val vm = viewModel()
        vm.see(transferFrames(TransferContent.Text("hi")), 0)
        assertEquals(ReceivedPreview.Text("hi"), vm.state.value.receive.preview)
        assertTrue(vm.state.value.receive.previewOpen)
        vm.setPreviewOpen(false)
        assertFalse(vm.state.value.receive.previewOpen)
        // 复制、保存的结果不会把关掉的窗口再弹出来
        vm.onCopied()
        assertFalse(vm.state.value.receive.previewOpen)
        vm.setPreviewOpen(true)
        assertTrue(vm.state.value.receive.previewOpen)
        vm.restartReceive()
        assertNull(vm.state.value.receive.preview)
        assertFalse(vm.state.value.receive.previewOpen)
    }

    @Test
    fun `a file without a preview opens nothing`() {
        val vm = viewModel()
        vm.see(transferFrames(TransferContent.File("a.bin", ByteArray(10))), 0)
        assertEquals(ReceivePhase.DONE, vm.state.value.receive.progress.phase)
        vm.setPreviewOpen(true)
        assertFalse(vm.state.value.receive.previewOpen)
    }

    @Test
    fun `copying text is remembered until the next receive`() {
        val vm = viewModel()
        vm.see(transferFrames(TransferContent.Text("hi")), 0)
        vm.onCopied()
        assertEquals(ReceiveOutcome.COPIED, vm.state.value.receive.outcome)
        vm.restartReceive()
        assertNull(vm.state.value.receive.outcome)
    }

    @Test
    fun `without a back camera the state says so`() {
        assertFalse(viewModel(canReceive = false).state.value.canReceive)
    }
}
