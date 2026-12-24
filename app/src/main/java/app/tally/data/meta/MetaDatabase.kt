package app.tally.data.meta

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.tally.core.ledger.LedgerDefaults
import app.tally.data.dao.SettingDao
import app.tally.data.entity.SettingEntity

/**
 * 全 App 共用的小库 meta.db：账本登记表 + 设置表（应用锁、上次用的账本、自动记账目标账本）。
 * 和 TallyDatabase 一样：结构每变一次都要升版本号、写升级脚本和升级测试；不允许清库重建。
 */
@Database(entities = [LedgerEntity::class, SettingEntity::class], version = 1, exportSchema = true)
abstract class MetaDatabase : RoomDatabase() {
    abstract fun ledgerDao(): LedgerDao
    abstract fun settingDao(): SettingDao

    companion object {
        const val FILE_NAME = "meta.db"

        /** 生产用的构建方式；name 为空时建内存数据库（测试用）。 */
        fun builder(context: Context, name: String? = FILE_NAME): Builder<MetaDatabase> {
            val b = if (name == null) {
                Room.inMemoryDatabaseBuilder(context, MetaDatabase::class.java)
            } else {
                Room.databaseBuilder(context, MetaDatabase::class.java, name)
            }
            return b.addMigrations(*MetaMigrations.ALL).addCallback(SeedOnCreate)
        }

        fun open(context: Context): MetaDatabase = builder(context).build()
    }

    /** 只在第一次建 meta.db 时写入“生活账本”（id 1）；以后打开不再写，删掉了也不会长回来。 */
    private object SeedOnCreate : Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            val seed = LedgerDefaults.seed
            val values = ContentValues().apply {
                put("id", seed.id)
                put("name", seed.name)
                put("type", seed.type.encode())
                put("color", seed.colorKey)
                put("icon", seed.iconKey)
                put("sortOrder", 0)
                put("deleting", 0)
            }
            db.insert("ledger", SQLiteDatabase.CONFLICT_ABORT, values)
        }
    }
}
