package app.tally.data.meta

import androidx.sqlite.db.SupportSQLiteDatabase

/** 测试用：一条查询的全部行，每格写成“列名=值”。 */
fun rows(db: SupportSQLiteDatabase, sql: String): List<List<String?>> =
    db.query(sql).use { c ->
        buildList {
            while (c.moveToNext()) {
                add((0 until c.columnCount).map { "${c.getColumnName(it)}=${if (c.isNull(it)) null else c.getString(it)}" })
            }
        }
    }

private val metaTables = mapOf("ledger" to "id", "setting" to "`key`", "sqlite_sequence" to "name")

/** meta.db 里全部数据（登记表、设置表、自增计数）。 */
fun dump(db: SupportSQLiteDatabase): Map<String, List<List<String?>>> =
    metaTables.mapValues { (table, order) -> rows(db, "SELECT * FROM $table ORDER BY $order") }

fun dump(db: MetaDatabase) = dump(db.openHelper.readableDatabase)

/** 登记表里的 (id, 名字, 类型, 颜色, 图标, 排序号)，按排序号。 */
fun ledgerRows(db: MetaDatabase): List<List<Any>> =
    db.openHelper.readableDatabase.query("SELECT id, name, type, color, icon, sortOrder FROM ledger ORDER BY sortOrder, id").use { c ->
        buildList {
            while (c.moveToNext()) add(listOf(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getInt(5)))
        }
    }
