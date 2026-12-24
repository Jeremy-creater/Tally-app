package app.tally.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.tally.data.dao.BackupDao
import app.tally.data.dao.BudgetDao
import app.tally.data.dao.CategoryDao
import app.tally.data.dao.EntryDao
import app.tally.data.dao.NotificationDao
import app.tally.data.dao.RecurringDao
import app.tally.data.dao.SettingDao
import app.tally.data.dao.TagDao
import app.tally.data.entity.CategoryBudgetEntity
import app.tally.data.entity.CategoryEntity
import app.tally.data.entity.EntryEntity
import app.tally.data.entity.EntryTagCrossRef
import app.tally.data.entity.MerchantRuleEntity
import app.tally.data.entity.PendingPaymentEntity
import app.tally.data.entity.RecurringRuleEntity
import app.tally.data.entity.SeenNotificationEntity
import app.tally.data.entity.SettingEntity
import app.tally.data.entity.TagEntity
import app.tally.data.entity.UnrecognizedNotificationEntity
import app.tally.data.invest.InvestDao
import app.tally.data.invest.InvestCashEntity
import app.tally.data.invest.InvestExchangeEntity
import app.tally.data.invest.InvestMarketEntity
import app.tally.data.invest.InvestPortfolioEntity
import app.tally.data.invest.InvestPriceEntity
import app.tally.data.invest.InvestSecurityEntity
import app.tally.data.invest.InvestTradeEntity

/**
 * 本地数据库。结构每变一次都要升版本号、写升级脚本（Migration）和升级测试；
 * 不允许“结构不匹配就清库重建”。
 */
/** 数据库当前版本；升一版就只改这里，各个升级测试里“升完是最新版”的断言都跟着它。 */
const val TALLY_DB_VERSION = 11

@Database(
    entities = [
        CategoryEntity::class, EntryEntity::class, TagEntity::class, EntryTagCrossRef::class, SettingEntity::class,
        CategoryBudgetEntity::class, RecurringRuleEntity::class, PendingPaymentEntity::class, MerchantRuleEntity::class,
        SeenNotificationEntity::class, UnrecognizedNotificationEntity::class,
        InvestPortfolioEntity::class, InvestMarketEntity::class, InvestSecurityEntity::class, InvestTradeEntity::class,
        InvestPriceEntity::class, InvestExchangeEntity::class, InvestCashEntity::class,
    ],
    version = TALLY_DB_VERSION,
    exportSchema = true,
)
abstract class TallyDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun entryDao(): EntryDao
    abstract fun tagDao(): TagDao
    abstract fun settingDao(): SettingDao
    abstract fun backupDao(): BackupDao
    abstract fun budgetDao(): BudgetDao
    abstract fun recurringDao(): RecurringDao
    abstract fun notificationDao(): NotificationDao
    abstract fun investDao(): InvestDao

    companion object {
        const val FILE_NAME = "tally.db"

        /**
         * 生产用的构建方式；name 为空时建内存数据库（测试用）。
         * [seed] 为 false 时新建的库不写默认分类（投资账本用，结构完全一样）。
         */
        fun builder(context: Context, name: String? = FILE_NAME, seed: Boolean = true): Builder<TallyDatabase> {
            val b = if (name == null) {
                Room.inMemoryDatabaseBuilder(context, TallyDatabase::class.java)
            } else {
                Room.databaseBuilder(context, TallyDatabase::class.java, name)
            }
            b.addMigrations(*Migrations.ALL)
            // 内存库没有文件可保；文件库坏了不许删（见 KeepCorruptFiles）
            if (name != null) b.openHelperFactory(KeepCorruptFiles())
            if (seed) b.addCallback(SeedOnCreate)
            return b
        }

        fun open(context: Context): TallyDatabase = builder(context).build()
    }

    private object SeedOnCreate : Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) = DatabaseSeeder.seed(db)
    }
}
