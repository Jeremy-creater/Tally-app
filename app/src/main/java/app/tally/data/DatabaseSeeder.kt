package app.tally.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.tally.core.category.CategoryIcons
import app.tally.core.category.DefaultCategories
import app.tally.core.entry.EntryType

/** 新建数据库时写入默认分类（PRD 6.2 / 6.3），一个数据库只写一次。 */
object DatabaseSeeder {
    fun seed(db: SupportSQLiteDatabase) {
        db.beginTransaction()
        try {
            val existing = db.query("SELECT COUNT(*) FROM category").use { c -> c.moveToFirst(); c.getLong(0) }
            if (existing == 0L) {
                for (type in EntryType.entries) {
                    DefaultCategories.of(type).forEachIndexed { i, parent ->
                        val parentId = insert(db, null, type, parent.name, i, icon(type, null, parent.name))
                        parent.children.forEachIndexed { j, child -> insert(db, parentId, type, child, j, icon(type, parent.name, child)) }
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun icon(type: EntryType, parent: String?, name: String): String =
        CategoryIcons.defaultIcon(type, parent, name) ?: CategoryIcons.FALLBACK

    private fun insert(db: SupportSQLiteDatabase, parentId: Long?, type: EntryType, name: String, sortOrder: Int, icon: String): Long {
        val values = ContentValues().apply {
            if (parentId == null) putNull("parentId") else put("parentId", parentId)
            put("type", type.name)
            put("name", name)
            put("sortOrder", sortOrder)
            put("hidden", 0)
            put("icon", icon)
        }
        return db.insert("category", SQLiteDatabase.CONFLICT_ABORT, values)
    }
}
