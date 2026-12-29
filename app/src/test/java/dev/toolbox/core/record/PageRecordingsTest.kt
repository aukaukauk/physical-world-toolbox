package dev.toolbox.core.record

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.SourceGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PageRecordingsTest {
    @get:Rule val temp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val foreground = MutableStateFlow(true)
    private val gate = SourceGate(foreground, scope)
    private var added = 0
    private val live = LiveRecordings(gate) { added++ }
    private val pages = PageRecordings(live, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), scope)
    private val store by lazy { RecordStore(temp.newFolder()) }

    @After fun stop() = scope.cancel()

    /** 和工具页一样：读数经过 [state] 才记一行，没人收就断开。 */
    private inner class Page(
        val source: MutableSharedFlow<Double>,
        override val extraSources: Set<SourceKey> = emptySet(),
    ) : ViewModel(), RecordingPage {
        @Volatile var cleared = false
        override val recorder = Recorder({ store }, scope, scope)
        val state = source.onEach { recorder.append(doubleArrayOf(it)) }.stateIn(scope, SharingStarted.WhileSubscribed(0), 0.0)
        override val pipeline get() = state

        fun start(name: String = "照度计", source: DataSourceId = DataSourceId.LIGHT) =
            recorder.start(null, name, listOf(RecordColumn("v", "值", "u")), source.key.encode())

        override fun onCleared() {
            cleared = true
        }
    }

    private fun open(page: Page, key: String = "light"): ViewModelStore = pages.enter(key).also {
        it.put("vm", page)
        pages.attach(key, page)
    }

    private suspend fun <T> soon(block: suspend () -> T): T = withTimeout(10_000) { block() }

    private suspend fun recording(count: Int) = soon { live.state.first { all -> all.size == count && all.all { it.recordId != null } } }

    @Test fun keepsRecordingAfterThePageIsGoneAndTheScreenIsOff() = runBlocking {
        val source = MutableSharedFlow<Double>()
        val page = Page(source)
        open(page)
        page.start()
        val one = recording(1).single()
        assertEquals("照度计", one.name)
        assertEquals(1, added)

        pages.leave("light")
        foreground.value = false
        assertFalse(page.cleared)
        assertTrue(soon { gate.of(DataSourceId.LIGHT.key).first { it } })
        assertFalse(soon { gate.of(DataSourceId.PRESSURE.key).first { !it } })
        // 页面不在了，读数照样有人收
        soon { source.subscriptionCount.first { it == 1 } }
        source.emit(3.0)
        source.emit(4.0)

        // 从通知或记录列表停
        live.stop(one.recordId!!)
        soon { live.state.first { it.isEmpty() } }
        soon { while (!page.cleared) kotlinx.coroutines.delay(5) }
        val meta = soon { store.records.map { it.single() }.first { it.complete } }
        assertEquals(2, meta.rowCount)
        soon { source.subscriptionCount.first { it == 0 } }
        assertFalse(soon { gate.of(DataSourceId.LIGHT.key).first { !it } })
    }

    @Test fun reopeningThePageFindsTheSameRecording() = runBlocking {
        val page = Page(MutableSharedFlow())
        val first = open(page)
        page.start()
        recording(1)
        pages.leave("light")
        assertSame(first, pages.enter("light"))
        // 录完时页面开着：不清
        page.recorder.stop()
        soon { live.state.first { it.isEmpty() } }
        assertFalse(page.cleared)
        pages.leave("light")
        assertTrue(page.cleared)
        assertNotSame(first, pages.enter("light"))
    }

    @Test fun aPageThatIsNotRecordingIsClearedAtOnce() {
        val page = Page(MutableSharedFlow())
        open(page)
        pages.leave("light")
        assertTrue(page.cleared)
        assertTrue(live.state.value.isEmpty())
        assertEquals(0, added)
    }

    @Test fun bluetoothCountsAsLocationBeforeAndroid12() {
        val bluetooth = setOf(DataSourceId.BLUETOOTH.key)
        assertEquals(listOf(true, true, false, false), listOf(29, 30, 31, 36).map { PageRecordings.usesLocation(bluetooth, it) })
        assertTrue(PageRecordings.usesLocation(setOf(DataSourceId.CELLULAR.key), 36))
        assertFalse(PageRecordings.usesLocation(setOf(DataSourceId.LIGHT.key, DataSourceId.WIFI.key), 29))
    }

    @Test fun severalPagesRecordSideBySide() = runBlocking {
        val light = Page(MutableSharedFlow())
        val speed = Page(MutableSharedFlow(), setOf(DataSourceId.PRESSURE.key))
        open(light)
        open(speed, "speed")
        light.start()
        recording(1)
        speed.start("速度表", DataSourceId.GNSS)
        val both = recording(2)
        assertEquals(listOf(false, true), both.map { it.usesLocation })
        foreground.value = false
        for (id in listOf(DataSourceId.LIGHT, DataSourceId.GNSS, DataSourceId.PRESSURE)) assertTrue(soon { gate.of(id.key).first { it } })
        // 停一条，另一条要的数据源还开着
        live.stop(both.first().recordId!!)
        assertEquals("速度表", recording(1).single().name)
        assertFalse(soon { gate.of(DataSourceId.LIGHT.key).first { !it } })
        assertTrue(soon { gate.of(DataSourceId.PRESSURE.key).first { it } })
        live.stopAll()
        soon { live.state.first { it.isEmpty() } }
        Unit
    }
}
