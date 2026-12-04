package dev.toolbox.feature.records

import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordMeta
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 详情页正文的过渡键：只有「读取中 / 找不到 / 有内容」变了才换内容，同一条记录的元数据变了原地更新。 */
class DetailBodyTest {
    private val zone = ZoneOffset.ofHours(8)
    private val now = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli()

    private fun meta(title: String = "声级计", rows: Long = 100, ended: Boolean = true) = RecordMeta(
        id = "r",
        tool = ToolId.SOUND_LEVEL,
        sourceKey = null,
        title = title,
        startedAtEpochMillis = now - 60_000,
        endedAtEpochMillis = if (ended) now - 30_000 else null,
        columns = listOf(RecordColumn("laf", "A 计权声级 LAF", "dB(A)")),
        rowCount = rows,
        fileBytes = rows * 20,
        complete = ended,
    )

    private fun detail(m: RecordMeta) = RecordDetails.of(m, now, zone)

    @Test fun kindFollowsTheMetaState() {
        assertEquals(DetailBody.Kind.LOADING, DetailBody.of(null, DetailMeta.Loading).kind)
        assertEquals(DetailBody.Kind.MISSING, DetailBody.of(null, DetailMeta.Missing).kind)
        val m = meta()
        assertEquals(DetailBody.Kind.CONTENT, DetailBody.of(detail(m), DetailMeta.Present(m)).kind)
    }

    @Test fun renameAndRecordingProgressKeepTheSameKey() {
        val before = meta(title = "声级计", rows = 100, ended = false)
        val renamed = before.copy(title = "楼下的车流")
        val progressed = before.copy(rowCount = 160, fileBytes = 3_200)
        val a = DetailBody.of(detail(before), DetailMeta.Present(before))
        val b = DetailBody.of(detail(renamed), DetailMeta.Present(renamed))
        val c = DetailBody.of(detail(progressed), DetailMeta.Present(progressed))
        // 内容变了（要重画），但过渡的键不变（不做淡出淡入）
        assertNotEquals(a, b)
        assertNotEquals(a, c)
        assertEquals(a.kind, b.kind)
        assertEquals(a.kind, c.kind)
    }

    @Test fun detailWinsOverMetaState() {
        // 删掉以后页面正在返回：ViewModel 继续给删之前的内容，正文不换成「找不到」
        val m = meta()
        assertEquals(DetailBody.Kind.CONTENT, DetailBody.of(detail(m), DetailMeta.Missing).kind)
    }
}
