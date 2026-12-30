package dev.toolbox.feature.records

import dev.toolbox.core.record.ActiveRows
import dev.toolbox.core.record.LatestAndHistory
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.core.record.RecordMeta
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.status
import dev.toolbox.core.record.totalBytes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections

/** 由记录页的单条收集协程使用。旧行在当地同一天内不用每秒再排版。 */
internal class RecordingRows {
    private class History(
        val entries: List<RecordMeta>,
        val date: LocalDate,
        val zone: ZoneId,
        val rows: List<RecordListItem>,
        val bytes: Long,
    )

    private var history: History? = null

    fun render(metas: List<RecordMeta>, now: Long, zone: ZoneId, live: Set<String>): RecordsTabState.Ready {
        if (metas is ActiveRows) {
            val old = cached(metas.base, now, zone)
            val rows = metas.mapChanges(old.rows) { recording(it, now, zone, live) }
            val bytes = old.bytes + metas.difference { it.totalBytes }
            return RecordsTabState.Ready(rows, RecordFormat.bytes(bytes))
        }
        if (metas !is LatestAndHistory || metas.latest.status != RecordStatus.RECORDING) {
            history = null
            return RecordsModel.tab(metas, now, zone, live)
        }
        val old = cached(metas.history, now, zone)
        val row = recording(metas.latest, now, zone, live)
        return RecordsTabState.Ready(LatestAndHistory(row, old.rows), RecordFormat.bytes(old.bytes + metas.latest.totalBytes))
    }

    private fun recording(meta: RecordMeta, now: Long, zone: ZoneId, live: Set<String>): RecordListItem {
        val item = RecordsModel.item(meta, now, zone)
        return if (item.id in live && !item.selectable) item.copy(stoppable = true) else item
    }

    private fun cached(entries: List<RecordMeta>, now: Long, zone: ZoneId): History {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return history?.takeIf { it.entries === entries && it.date == today && it.zone == zone } ?: History(
            entries, today, zone,
            Collections.unmodifiableList(RecordsModel.items(entries, now, zone)),
            entries.sumOf { it.totalBytes },
        ).also { history = it }
    }
}
