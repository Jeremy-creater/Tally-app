package app.tally.data

import android.content.ContentResolver
import android.net.Uri
import app.tally.core.export.CsvExporter
import app.tally.core.export.DateRangeFilter
import app.tally.core.export.ExportRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.ZoneId

/**
 * 导出 CSV：从数据库读出这段日期内的账（含标签，隐藏分类里的也导），查好分类名，交给 core 的 [CsvExporter]，
 * 再写进用户在系统“保存文件”界面选的位置。用 "wt"（写入并清空）打开，覆盖旧文件时不会留下旧内容的尾巴。
 * 不需要任何存储权限。
 */
class ExportRepository(private val db: TallyDatabase, private val resolver: ContentResolver, private val zone: ZoneId) {
    private val entries = EntryRepository(db)

    /** 把 [range] 内（null 表示全部）的账写到 [uri]，返回导出了几笔。打不开文件时抛 [IOException]。 */
    suspend fun export(uri: Uri, range: DateRangeFilter?): Int {
        val rows = rows(range)
        val bytes = CsvExporter.export(rows, zone)
        withContext(Dispatchers.IO) {
            val out = resolver.openOutputStream(uri, "wt") ?: throw IOException("cannot open $uri")
            out.use { it.write(bytes) }
        }
        return rows.size
    }

    private suspend fun rows(range: DateRangeFilter?): List<ExportRow> {
        val stored = if (range == null) {
            entries.between(Long.MIN_VALUE, Long.MAX_VALUE)
        } else {
            entries.between(range.startMillis, range.endExclusiveMillis)
        }
        val cats = db.categoryDao().getAll().associateBy { it.id }
        return stored.map { s ->
            val e = s.entry
            val c = cats.getValue(e.categoryId)
            val parent = c.parentId?.let { cats.getValue(it) }
            ExportRow(
                id = s.id,
                type = e.type,
                parentCategory = parent?.name ?: c.name,
                childCategory = if (parent == null) "" else c.name,
                cnyCents = e.cnyCents,
                currency = e.currency,
                originalCents = e.originalCents,
                rateMicros = e.rateMicros,
                occurredAt = e.occurredAt,
                tags = e.tags.sorted(),
                note = e.note,
            )
        }
    }
}
