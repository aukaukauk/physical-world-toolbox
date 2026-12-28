package dev.toolbox.feature.noiserng

import androidx.lifecycle.viewModelScope
import dev.toolbox.core.camera.CameraFrame
import dev.toolbox.core.camera.PlaneView
import dev.toolbox.core.source.audio.AudioFrame
import dev.toolbox.core.source.audio.MicStatus
import java.nio.ByteBuffer
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 页面的接线，用真的线程和时钟跑一遍：攒满就停，按下再开，出了结果又重新攒。 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoiseRngViewModelTest {
    private val start = System.nanoTime()
    private val random = Random(2)

    /** 麦克风现在开着没有（还没开过为 null），一共开过几次。 */
    private val listening = MutableStateFlow<Boolean?>(null)
    private val micStarts = AtomicInteger()

    private val microphone: Flow<AudioFrame> = flow {
        micStarts.incrementAndGet()
        listening.value = true
        try {
            while (true) {
                emit(AudioFrame(FloatArray(960) { noise() / 32768f }, 48_000, now()))
                delay(20)
            }
        } finally {
            listening.value = false
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(Dispatchers.Default.limitedParallelism(1))

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun now(): Long = System.nanoTime() - start

    private fun noise(): Int = Math.round(random.nextGaussian() * 6).toInt()

    private fun cameraFrame(): CameraFrame {
        val side = NoiseParams.CAMERA_GRID
        val plane = PlaneView(ByteBuffer.wrap(ByteArray(side * side) { (120 + noise()).toByte() }), side, 1, side, side)
        return CameraFrame(side, side, plane, plane, plane, rotationDegrees = 0, timestampNanos = now(), metadata = null)
    }

    private fun NoiseRngUiState.active(source: NoiseSource) = sources.single { it.source == source }.active

    @Test
    fun `camera and microphone stop once they are full and come back for a draw`() = runBlocking<Unit> {
        val vm = NoiseRngViewModel(
            hasCamera = true,
            mic = MicInput(microphone, MutableStateFlow(MicStatus.Idle)) {},
            sensors = emptyMap(),
            extras = emptyMap(),
            seed = { SEED },
            clock = ::now,
        )
        vm.setCameraPermitted(true)
        vm.setMicPermitted(true)
        val page = launch(Dispatchers.Default) { vm.state.collect {} }
        // 页面照它开关相机
        val camera = launch(Dispatchers.Default) {
            vm.cameraWanted.collectLatest { wanted ->
                while (wanted) {
                    vm.analyzer.analyze(cameraFrame())
                    delay(33)
                }
            }
        }
        val stopped = combine(listening, vm.cameraWanted) { mic, wanted -> mic == false && !wanted }
        try {
            withTimeout(20_000) {
                stopped.first { it }
                // 停着的时候来源还是亮的，格子也画出来了
                vm.state.first { it.active(NoiseSource.CAMERA) && it.active(NoiseSource.MIC) }
                assertTrue(vm.traces.value.bits[NoiseSource.CAMERA.ordinal].isNotEmpty())
                assertTrue(vm.traces.value.bits[NoiseSource.MIC.ordinal].isNotEmpty())

                val before = micStarts.get()
                vm.generate()
                val state = vm.state.first { it.drawCount == 1 }
                assertEquals(setOf(NoiseSource.CAMERA, NoiseSource.MIC), state.result?.trusted)
                assertTrue(micStarts.get() > before)

                // 攒的用掉了，又攒满一轮才停
                stopped.first { it }
            }
        } finally {
            page.cancelAndJoin()
            camera.cancelAndJoin()
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }
}
