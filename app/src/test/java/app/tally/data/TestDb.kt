package app.tally.data

import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.data.entity.CategoryEntity
import app.tally.data.entity.EntryEntity
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

/** 测试用：用生产的构建方式（含建库时写默认分类）开一个内存数据库。 */
fun inMemoryDb(): TallyDatabase =
    TallyDatabase.builder(ApplicationProvider.getApplicationContext(), name = null).build()

/** 一笔假的人民币支出。 */
fun cnyEntry(categoryId: Long, cents: Long = 3000, type: EntryType = EntryType.EXPENSE) = EntryEntity(
    type = type,
    cnyCents = cents,
    currency = Currency.CNY,
    originalCents = cents,
    rateMicros = 1_000_000,
    categoryId = categoryId,
    occurredAt = 1_796_081_400_000,
    note = "",
    createdAt = 1_796_081_400_000,
)

suspend fun TallyDatabase.category(name: String): CategoryEntity =
    categoryDao().findByName(name).single()

/** 断言这一步被数据库的约束拒绝（而不是悄悄成功）。 */
suspend fun expectConstraintViolation(block: suspend () -> Unit) {
    try {
        block()
    } catch (e: SQLiteConstraintException) {
        assertTrue(true)
        return
    }
    fail("expected SQLiteConstraintException, but the write succeeded")
}
