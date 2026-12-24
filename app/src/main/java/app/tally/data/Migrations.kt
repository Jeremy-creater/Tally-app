package app.tally.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.tally.core.category.CategoryIcons
import app.tally.core.category.CategoryNode
import app.tally.core.category.DefaultIcon
import app.tally.core.entry.EntryType

/** 数据库结构的升级脚本。发布过的脚本不再改（唯一例外见 8→9、10→11 的说明）；结构再变就加新的一段。 */
object Migrations {
    /** 第 2 版：加分类预算和周期账两张空表，原有的表一行都不碰。语句要和 app/schemas 的 2.json 一致。 */
    private val FROM_1_TO_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `category_budget` (`categoryId` INTEGER NOT NULL, `cents` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`categoryId`), FOREIGN KEY(`categoryId`) REFERENCES `category`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `recurring_rule` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`type` TEXT NOT NULL, `categoryId` INTEGER NOT NULL, `currency` TEXT NOT NULL, " +
                    "`originalCents` INTEGER NOT NULL, `note` TEXT NOT NULL, `frequency` TEXT NOT NULL, " +
                    "`startDay` INTEGER NOT NULL, `handledThroughDay` INTEGER, `lastGeneratedDay` INTEGER, " +
                    "`paused` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`categoryId`) " +
                    "REFERENCES `category`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_recurring_rule_categoryId` ON `recurring_rule` (`categoryId`)")
        }
    }

    /** 第 3 版：加自动记账的四张空表，原有的表一行都不碰。语句要和 app/schemas 的 3.json 一致。 */
    private val FROM_2_TO_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `pending_payment` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`identity` TEXT NOT NULL, `type` TEXT NOT NULL, `cents` INTEGER NOT NULL, `merchant` TEXT NOT NULL, " +
                    "`occurredAt` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_pending_payment_identity` ON `pending_payment` (`identity`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `merchant_rule` (`merchant` TEXT NOT NULL, `type` TEXT NOT NULL, " +
                    "`categoryId` INTEGER NOT NULL, `trusted` INTEGER NOT NULL, PRIMARY KEY(`merchant`, `type`), " +
                    "FOREIGN KEY(`categoryId`) REFERENCES `category`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_merchant_rule_categoryId` ON `merchant_rule` (`categoryId`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `seen_notification` (`identity` TEXT NOT NULL, `seenAt` INTEGER NOT NULL, " +
                    "`entryId` INTEGER, PRIMARY KEY(`identity`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `unrecognized_notification` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`source` TEXT NOT NULL, `title` TEXT NOT NULL, `text` TEXT NOT NULL, `postedAt` INTEGER NOT NULL)",
            )
        }
    }

    /** 第 4 版：账目和待确认的账各加一个可空的来源列，原有的行不填。语句要和 app/schemas 的 4.json 一致。 */
    private val FROM_3_TO_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `entry` ADD COLUMN `source` TEXT")
            db.execSQL("ALTER TABLE `pending_payment` ADD COLUMN `source` TEXT")
        }
    }

    /**
     * 第 5 版：分类加图标列，再按名字给每个分类（含隐藏的）填上；只写这一列，别的一概不碰。语句要和 app/schemas 的 5.json 一致。
     */
    private val FROM_4_TO_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `category` ADD COLUMN `icon` TEXT NOT NULL DEFAULT ''")
            val categories = db.query("SELECT id, parentId, type, name, sortOrder, hidden FROM category").use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val parentId = if (c.isNull(1)) null else c.getLong(1)
                        add(CategoryNode(c.getLong(0), parentId, EntryType.valueOf(c.getString(2)), c.getString(3), c.getInt(4), c.getInt(5) != 0))
                    }
                }
            }
            for (category in CategoryIcons.fill(categories, ICONS_V5)) {
                db.execSQL("UPDATE category SET icon = ? WHERE id = ?", arrayOf<Any>(category.icon, category.id))
            }
        }
    }

    /**
     * 第 6 版：两个默认子分类改名，结构不变。只改支出二级分类里名字正好是旧默认名的 name 列；
     * 同一个一级下已经有新名的不改，同一个一级下有几个旧名只改 id 最小的。
     */
    private val FROM_5_TO_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for ((old, new) in listOf("零食饮料水果" to "零食水果", "旅行住宿门票" to "旅行出游")) {
                db.execSQL(
                    "UPDATE category SET name = ? WHERE type = 'EXPENSE' AND parentId IS NOT NULL AND name = ? " +
                        "AND NOT EXISTS (SELECT 1 FROM category s WHERE s.parentId = category.parentId AND s.name = ?) " +
                        "AND id = (SELECT MIN(s.id) FROM category s WHERE s.parentId = category.parentId AND s.name = ?)",
                    arrayOf<Any>(new, old, new, old),
                )
            }
        }
    }

    /**
     * 第 7 版：加投资账本的五张空表和它们的索引，原有的表一行都不碰。每个账本库（含收支账本）都加。
     * 语句要和 app/schemas 的 7.json 一致。
     */
    private val FROM_6_TO_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `invest_portfolio` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`name` TEXT NOT NULL, `currency` TEXT NOT NULL, `targetBp` INTEGER, `sortOrder` INTEGER NOT NULL, `colorKey` TEXT)",
            )
            db.execSQL("CREATE TABLE IF NOT EXISTS `invest_market` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `invest_security` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`portfolioId` INTEGER NOT NULL, `marketId` INTEGER, `name` TEXT NOT NULL, `code` TEXT, `sortOrder` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`portfolioId`) REFERENCES `invest_portfolio`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT , " +
                    "FOREIGN KEY(`marketId`) REFERENCES `invest_market`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_invest_security_portfolioId` ON `invest_security` (`portfolioId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_invest_security_marketId` ON `invest_security` (`marketId`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `invest_trade` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`securityId` INTEGER NOT NULL, `type` TEXT NOT NULL, `occurredAt` INTEGER NOT NULL, `qtyE8` INTEGER NOT NULL, " +
                    "`priceE6` INTEGER NOT NULL, `fee` INTEGER NOT NULL, `gross` INTEGER NOT NULL, `note` TEXT NOT NULL DEFAULT '', " +
                    "FOREIGN KEY(`securityId`) REFERENCES `invest_security`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_invest_trade_securityId_occurredAt_id` ON `invest_trade` (`securityId`, `occurredAt`, `id`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `invest_price` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`securityId` INTEGER NOT NULL, `priceE6` INTEGER NOT NULL, `enteredAt` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`securityId`) REFERENCES `invest_security`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_invest_price_securityId_enteredAt` ON `invest_price` (`securityId`, `enteredAt`)")
        }
    }

    /** 第 8 版：加兑换记录一张空表和它的索引，原有的表一行都不碰。语句要和 app/schemas 的 8.json 一致。 */
    private val FROM_7_TO_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `invest_exchange` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`occurredAt` INTEGER NOT NULL, `fromCurrency` TEXT NOT NULL, `fromMinor` INTEGER NOT NULL, " +
                    "`toCurrency` TEXT NOT NULL, `toMinor` INTEGER NOT NULL, `channel` TEXT NOT NULL, `note` TEXT NOT NULL)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_invest_exchange_occurredAt_id` ON `invest_exchange` (`occurredAt`, `id`)")
        }
    }

    /**
     * 第 9 版：兑换的换入金额从“分”改成放大 1e8 的整数（可以存 8 位小数）：列改名 toMinor → toE8，原有的值乘 1e6，
     * 精确不变。超过 9e12 分（乘完会放不进整数，实际不会有）的原样不动，不让 SQLite 把乘积悄悄变成小数。
     * 语句要和 app/schemas 的 9.json 一致。
     *
     * 这段发布过，后来特意重写过一次（0.18.0）：原来用的 `RENAME COLUMN` 要 SQLite 3.25，安卓 10 自带的是 3.22，
     * 在安卓 10 上升级会失败。现在改成重建表（见 [rebuild]），只用 3.22 认识的语句，升级后的结构和每一行都和原来一样。
     */
    private val FROM_8_TO_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            rebuild(
                db,
                table = "invest_exchange",
                createNew = "CREATE TABLE IF NOT EXISTS `invest_exchange_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`occurredAt` INTEGER NOT NULL, `fromCurrency` TEXT NOT NULL, `fromMinor` INTEGER NOT NULL, " +
                    "`toCurrency` TEXT NOT NULL, `toE8` INTEGER NOT NULL, `channel` TEXT NOT NULL, `note` TEXT NOT NULL)",
                columns = "`id`, `occurredAt`, `fromCurrency`, `fromMinor`, `toCurrency`, `toE8`, `channel`, `note`",
                select = "`id`, `occurredAt`, `fromCurrency`, `fromMinor`, `toCurrency`, " +
                    "CASE WHEN `toMinor` <= 9000000000000 THEN `toMinor` * 1000000 ELSE `toMinor` END, `channel`, `note`",
                indices = listOf("CREATE INDEX IF NOT EXISTS `index_invest_exchange_occurredAt_id` ON `invest_exchange` (`occurredAt`, `id`)"),
            )
        }
    }

    /**
     * 第 10 版：加资金记录表（空表）；兑换加两列“换出来自账本外”“换入去向账本外”，旧记录都填 1（账本外 → 账本外），
     * 这样升级后任何现金和净转入都不变，兑换的金额、汇率也一行不动。语句要和 app/schemas 的 10.json 一致。
     */
    private val FROM_9_TO_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `invest_cash` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`occurredAt` INTEGER NOT NULL, `kind` TEXT NOT NULL, `currency` TEXT NOT NULL, `amountE8` INTEGER NOT NULL, " +
                    "`channel` TEXT NOT NULL, `note` TEXT NOT NULL)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_invest_cash_occurredAt_id` ON `invest_cash` (`occurredAt`, `id`)")
            db.execSQL("ALTER TABLE `invest_exchange` ADD COLUMN `fromExternal` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `invest_exchange` ADD COLUMN `toExternal` INTEGER NOT NULL DEFAULT 1")
        }
    }

    /** 第 5 版发布时的默认图标表，冻结在这里：以后默认表变了，升级脚本的结果也不变。 */
    private val ICONS_V5: List<DefaultIcon> = buildList {
        fun expense(parent: String, icon: String, children: String) {
            add(DefaultIcon(EntryType.EXPENSE, null, parent, icon))
            for (pair in children.split(" ")) {
                val (name, childIcon) = pair.split("=")
                add(DefaultIcon(EntryType.EXPENSE, parent, name, childIcon))
            }
        }
        expense("餐饮", "🍜", "三餐=🍜 买菜做饭=🥬 零食饮料水果=🥤")
        expense("居住", "🏠", "房贷=🏦 物业费=🏠 水费=💧 电费=💡 燃气费=🔥 维修装修=🔧")
        expense("交通", "🚗", "车贷=🚘 充电=⚡ 停车过路=🅿️ 车险=🛡️ 保养维修=🛠️ 公共交通=🚌 打车=🚕")
        expense("购物", "🛍️", "日用品=🧻 服饰鞋包=👕 美妆个护=💄 数码电器=💻 家居家纺=🛋️")
        expense("通讯订阅", "📱", "话费=📞 宽带=🌐 会员订阅=🎫")
        expense("医疗健康", "💊", "看病=🏥 药品=💊 体检=🩺 运动健身=🏃")
        expense("学习", "📚", "书籍=📖 课程=🎓 考试认证=📝")
        expense("娱乐", "🎮", "电影演出=🎬 游戏=🎮 旅行住宿门票=✈️ 其他娱乐=🎲")
        expense("人情", "🧧", "孝敬长辈=👵 红包礼金=🧧 请客聚餐=🍻 送礼=🎁")
        expense("金融", "💰", "人身保险=☔ 手续费=🧾 利息=💹 投资亏损=📉")
        expense("其他", "📦", "其他=📦")
        for (pair in "工资=💼 年终奖=🏆 副业=🧰 投资理财=📈 其他=📦".split(" ")) {
            val (name, icon) = pair.split("=")
            add(DefaultIcon(EntryType.INCOME, null, name, icon))
        }
    }

    /**
     * 第 11 版（F12-12）：价格从放大 1e6 改成放大 1e8，两张表的列改名 priceE6 → priceE8 并乘 100；数量、成交额、手续费不动。
     * SQLite 里乘过了头会悄悄变成小数，所以超过 [PRICE_OVERFLOW_ABOVE] 的直接记成整数上限。语句要和 app/schemas 的 11.json 一致。
     *
     * 这段发布过，后来特意重写过一次（0.18.0）：原来用的 `RENAME COLUMN` 要 SQLite 3.25，安卓 10 自带的是 3.22，
     * 在安卓 10 上升级会失败。现在改成重建两张表（见 [rebuild]），只用 3.22 认识的语句，升级后的结构和每一行都和原来一样。
     */
    private val FROM_10_TO_11 = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            val price = "CASE WHEN `priceE6` > $PRICE_OVERFLOW_ABOVE THEN ${Long.MAX_VALUE} ELSE `priceE6` * 100 END"
            rebuild(
                db,
                table = "invest_trade",
                createNew = "CREATE TABLE IF NOT EXISTS `invest_trade_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`securityId` INTEGER NOT NULL, `type` TEXT NOT NULL, `occurredAt` INTEGER NOT NULL, `qtyE8` INTEGER NOT NULL, " +
                    "`priceE8` INTEGER NOT NULL, `fee` INTEGER NOT NULL, `gross` INTEGER NOT NULL, `note` TEXT NOT NULL DEFAULT '', " +
                    "FOREIGN KEY(`securityId`) REFERENCES `invest_security`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                columns = "`id`, `securityId`, `type`, `occurredAt`, `qtyE8`, `priceE8`, `fee`, `gross`, `note`",
                select = "`id`, `securityId`, `type`, `occurredAt`, `qtyE8`, $price, `fee`, `gross`, `note`",
                indices = listOf(
                    "CREATE INDEX IF NOT EXISTS `index_invest_trade_securityId_occurredAt_id` ON `invest_trade` (`securityId`, `occurredAt`, `id`)",
                ),
            )
            rebuild(
                db,
                table = "invest_price",
                createNew = "CREATE TABLE IF NOT EXISTS `invest_price_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`securityId` INTEGER NOT NULL, `priceE8` INTEGER NOT NULL, `enteredAt` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`securityId`) REFERENCES `invest_security`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                columns = "`id`, `securityId`, `priceE8`, `enteredAt`",
                select = "`id`, `securityId`, $price, `enteredAt`",
                indices = listOf("CREATE INDEX IF NOT EXISTS `index_invest_price_securityId_enteredAt` ON `invest_price` (`securityId`, `enteredAt`)"),
            )
        }
    }

    /**
     * 重建一张表，代替 SQLite 3.25 才有的 `RENAME COLUMN` 和 3.35 才有的 `DROP COLUMN`（安卓 10 自带 3.22）：
     * 按导出结构建 `<table>_new` → 把旧表的行按 [select] 拷过去 → 自增计数接着旧表的数 → 删旧表 →
     * `<table>_new` 改名成 `<table>`（`RENAME TO` 早就支持）→ 按导出结构建索引。
     *
     * 自增计数一定要接上：不接的话，删掉的最大编号会被新记录重新用上。
     * 注意：Room 在事务里跑升级，`PRAGMA foreign_keys=OFF` 在这里不起作用。现在没有别的表用外键指向被重建的三张表，
     * 所以删旧表不会连带删别的表的数据；以后如果有表指向它们，再重建前必须先处理。
     */
    private fun rebuild(db: SupportSQLiteDatabase, table: String, createNew: String, columns: String, select: String, indices: List<String>) {
        val temp = "${table}_new"
        db.execSQL(createNew)
        db.execSQL("INSERT INTO `$temp` ($columns) SELECT $select FROM `$table`")
        db.execSQL("DELETE FROM sqlite_sequence WHERE name = '$temp'")
        db.execSQL("INSERT INTO sqlite_sequence (name, seq) SELECT '$temp', seq FROM sqlite_sequence WHERE name = '$table'")
        db.execSQL("DROP TABLE `$table`")
        db.execSQL("ALTER TABLE `$temp` RENAME TO `$table`")
        indices.forEach(db::execSQL)
    }

    /** 再大就乘不进 64 位整数了（Long.MAX / 100）。 */
    private const val PRICE_OVERFLOW_ABOVE = Long.MAX_VALUE / 100

    val ALL: Array<Migration> = arrayOf(FROM_1_TO_2, FROM_2_TO_3, FROM_3_TO_4, FROM_4_TO_5, FROM_5_TO_6, FROM_6_TO_7, FROM_7_TO_8, FROM_8_TO_9, FROM_9_TO_10, FROM_10_TO_11)
}
