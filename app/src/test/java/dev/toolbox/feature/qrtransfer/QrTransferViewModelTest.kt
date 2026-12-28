package dev.toolbox.feature.qrtransfer

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import java.io.File
import java.io.IOException
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class QrTransferViewModelTest {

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
        code: CodeKind = CodeKind.QR,
    ) = QrTransferViewModel(store, canReceive, compute = dispatcher, io = io, random = Random(1), clock = clock).also { it.selectCode(code) }

    private val SendFrame.grid get() = (image as CodeImage.Qr).grid
    private val SendFrame.colors get() = (image as CodeImage.Dots).colors

    /** 读文件挂在这个调度器上，直到 `runCurrent` 才真正读。 */
    private fun slowIo() = StandardTestDispatcher(dispatcher.scheduler)

    private fun schedulerClock(): () -> Long = { dispatcher.scheduler.currentTime * 1_000_000 }

    // ── 发送 ──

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
        assertEquals(77, vm.sendFrame.value!!.grid.width)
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
        assertFalse(preview.grid.cells.contentEquals(sample.grid.cells))
        assertEquals(0L, preview.seq)
        assertEquals(77, preview.grid.width)
        // 点开始后的第一帧和预览的一模一样（同一个会话号）
        vm.startSending()
        assertArrayEquals(preview.grid.cells, vm.sendFrame.value!!.grid.cells)
        vm.stopSending()
        vm.selectDensity(Density.LARGE)
        assertEquals(97, vm.sendFrame.value!!.grid.width)
        // 删成空白：回到默认内容；改发文件、还没选：没有码
        vm.setText("   ")
        assertNotNull(vm.sendFrame.value)
        vm.selectKind(PayloadKind.FILE)
        assertNull(vm.sendFrame.value)
    }

    @Test
    fun `the density picks the qr size`() = runTest(dispatcher) {
        val vm = viewModel(clock = schedulerClock())
        vm.setText("hello")
        vm.selectDensity(Density.LARGE)
        vm.startSending()
        assertEquals(97, vm.sendFrame.value!!.grid.width)
        vm.stopSending()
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
    fun `density and speed change while playing, content changes stop it`() = runTest(dispatcher) {
        val vm = viewModel(clock = schedulerClock())
        vm.setText("hello")
        vm.selectFps(5)
        vm.startSending()
        assertEquals(77, vm.sendFrame.value!!.grid.width)
        // 换密度：下一帧起按新的块大小，从第 0 帧重新编
        vm.selectDensity(Density.LARGE)
        advanceTimeBy(200)
        runCurrent()
        assertTrue(vm.state.value.send.playing)
        assertEquals(97, vm.sendFrame.value!!.grid.width)
        assertEquals(0L, vm.sendFrame.value!!.seq)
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
            val (pixels, side) = QrTestImages.render(frame.grid, scale = 3)
            val text = QrFrameCodec.read(com.google.zxing.qrcode.QRCodeReader(), pixels, side, side)!!
            progress = receiver.offer(QrFrameCodec.parse(text)!!, frames.toLong())
            advanceTimeBy(125)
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
    fun `dots are the default and switching the code while playing starts over`() = runTest(dispatcher) {
        val vm = viewModel(clock = schedulerClock(), code = CodeKind.DOTS)
        vm.setText("hello")
        assertEquals(12, vm.state.value.send.fps)
        val preview = vm.sendFrame.value!!.colors
        vm.startSending()
        assertArrayEquals(preview, vm.sendFrame.value!!.colors)
        advanceTimeBy(300)
        runCurrent()
        assertTrue(vm.sendFrame.value!!.seq > 0)
        vm.selectCode(CodeKind.QR)
        assertEquals(8, vm.state.value.send.fps)
        advanceTimeBy(100)
        runCurrent()
        assertTrue(vm.state.value.send.playing)
        assertEquals(77, vm.sendFrame.value!!.grid.width)
        assertEquals(0L, vm.sendFrame.value!!.seq)
        vm.stopSending()
    }

    @Test
    fun `the receiver takes either code without being told`() {
        val vm = viewModel()
        val dots = FountainEncoder(TransferContainer.pack(TransferContent.File("a.bin", ByteArray(3_000)))!!, SendUiState().blockSize, 5)
        val camera = DotCodeTestCamera(fill = 0.7f)
        vm.analyze(camera.shoot(DotCodeCodec.encode(dots.frame(0).toBytes())))
        assertEquals(1, vm.state.value.receive.progress.rank)
        // 对面换成二维码：先当成漏帧，过一会儿两种都试
        vm.restartReceive()
        val qr = transferFrames(TransferContent.Text("换了一种码"))
        repeat(10) { vm.see(qr, 0) }
        assertEquals(TransferContent.Text("换了一种码"), vm.state.value.receive.progress.content)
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
        vm.stopSending()
        // 读完以后文件也就绪，但不会把选择改回文件
        runCurrent()
        val after = vm.state.value.send
        assertEquals(PayloadKind.TEXT, after.kind)
        assertEquals(PickedFile("cloud.pdf", 1_000), after.file)
        assertFalse(after.loading)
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
        val k = TransferFrame.blockCount(stream.size, Density.MEDIUM.blockSize)
        assertTrue(k > 1)
        assertEquals(k, vm.sendFrame.value!!.k)
        vm.stopSending()
    }

    // ── 接收 ──

    private fun transferFrames(content: TransferContent, sessionId: Int = 77): FountainEncoder =
        FountainEncoder(TransferContainer.pack(content)!!, Density.MEDIUM.blockSize, sessionId)

    private fun QrTransferViewModel.see(encoder: FountainEncoder, seq: Long) {
        analyze(QrTestImages.cameraFrame(QrFrameCodec.toGrid(encoder.frame(seq).toBytes())!!))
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
        vm.analyze(QrTestImages.cameraFrame(null))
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

    @Test
    fun `the center square is copied row by row from a padded plane`() {
        val frame = QrTestImages.cameraFrame(null, width = 8, height = 4, padding = 3)
        val buffer = frame.y.buffer
        for (y in 0 until 4) for (x in 0 until 8) buffer.put(y * frame.y.rowStride + x, (y * 10 + x).toByte())
        val out = ByteArray(16)
        assertTrue(QrTransferViewModel.copyCenterSquare(frame.y, 8, 4, out))
        assertArrayEquals(
            byteArrayOf(2, 3, 4, 5, 12, 13, 14, 15, 22, 23, 24, 25, 32, 33, 34, 35),
            out,
        )
        assertEquals(0, buffer.position())
    }
}
