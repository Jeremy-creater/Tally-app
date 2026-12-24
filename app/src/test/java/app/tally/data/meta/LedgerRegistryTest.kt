package app.tally.data.meta

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerIcons
import app.tally.core.ledger.LedgerList
import app.tally.core.ledger.LedgerNameResult
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerSlot
import app.tally.core.ledger.LedgerType
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/** 账本登记表：新建、改名、改色、改图标、排序、删除，上次用的账本和目标账本。 */
@RunWith(AndroidJUnit4::class)
class LedgerRegistryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "ledger-registry-test.db"
    private val opened = mutableListOf<MetaDatabase>()

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(name)
    }

    private fun memory(): MetaDatabase = MetaDatabase.builder(context, name = null).build().also { opened += it }
    private fun file(): MetaDatabase = MetaDatabase.builder(context, name).build().also { opened += it }

    private val green = LedgerPalette.colors[0].key

    private suspend fun LedgerRegistry.add(ledgerName: String, type: LedgerType = LedgerType.CASHBOOK): Long =
        when (val r = create(type, ledgerName, "book", green)) {
            is LedgerCreateResult.Created -> r.id
            is LedgerCreateResult.Rejected -> throw AssertionError("create $ledgerName rejected: ${r.reason}")
        }

    // M6-3.07
    @Test
    fun `M6-3_07 create appends a row with the given attributes`(): Unit = runBlocking {
        val db = memory()
        val registry = LedgerRegistry(db)
        val icon = LedgerIcons.all[2].key
        val color = LedgerPalette.colors[2].key
        assertEquals(LedgerCreateResult.Created(2), registry.create(LedgerType.CASHBOOK, "旅行", icon, color))
        assertEquals(
            listOf(listOf<Any>(1L, "生活账本", "CASHBOOK", green, "book", 0), listOf<Any>(2L, "旅行", "CASHBOOK", color, icon, 1)),
            ledgerRows(db),
        )
        assertEquals(
            listOf(
                Ledger(1, "生活账本", LedgerType.CASHBOOK, green, "book", 0),
                Ledger(2, "旅行", LedgerType.CASHBOOK, color, icon, 1),
            ),
            registry.list(),
        )
    }

    // M6-3.16（实现时补）：新建也按账本名规则检查，存去掉首尾空白的名字；不行就什么都不写。
    @Test
    fun `M6-3_16 create checks the name and writes nothing when it is refused`(): Unit = runBlocking {
        val db = memory()
        val registry = LedgerRegistry(db)
        val before = dump(db)
        assertEquals(LedgerCreateResult.Rejected(LedgerNameResult.Duplicate), registry.create(LedgerType.CASHBOOK, " 生活账本 ", "book", green))
        assertEquals(LedgerCreateResult.Rejected(LedgerNameResult.Blank), registry.create(LedgerType.CASHBOOK, "　", "book", green))
        assertEquals(LedgerCreateResult.Rejected(LedgerNameResult.TooLong), registry.create(LedgerType.CASHBOOK, "a".repeat(13), "book", green))
        assertEquals(before, dump(db))
        assertEquals(LedgerCreateResult.Created(2), registry.create(LedgerType.INVESTMENT, "  投资  ", "chart", green))
        assertEquals(listOf<Any>(2L, "投资", "INVESTMENT", green, "chart", 1), ledgerRows(db)[1])
    }

    // M6-3.08
    @Test
    fun `M6-3_08 ids are not reused after delete, across reopen`(): Unit = runBlocking {
        val first = file()
        val registry = LedgerRegistry(first)
        assertEquals(2L, registry.add("A"))
        assertEquals(3L, registry.add("B"))
        assertTrue(registry.delete(3) is LedgerDeleteResult.Deleted)
        assertEquals(4L, registry.add("C"))
        first.close()

        val again = LedgerRegistry(file())
        assertTrue(again.delete(4) is LedgerDeleteResult.Deleted)
        assertEquals(5L, again.add("D"))
        assertEquals(listOf(1L, 2L, 5L), again.list().map { it.id })
    }

    // M6-3.09：随机的新建/删除/排序，对照 core 的 LedgerList 模型。
    @OptIn(ExperimentalKotest::class)
    @Test
    fun `M6-3_09 random create, delete and move sequences keep the registry laws`(): Unit = runBlocking {
        val hit = mutableMapOf("created" to 0, "deleted" to 0, "last refused" to 0, "unknown refused" to 0, "moved" to 0)
        fun count(k: String) {
            hit[k] = hit.getValue(k) + 1
        }
        checkAll(PropTestConfig(iterations = 25), Arb.long()) { seed ->
            val r = Random(seed)
            val db = memory()
            val registry = LedgerRegistry(db)
            var model = LedgerList.of(listOf(LedgerSlot(1, 0)))
            var maxIssued = 1L
            var names = 0
            repeat(r.nextInt(0, 16)) { step ->
                val where = "seed $seed step $step"
                val before = dump(db)
                val pickId = { if (r.nextInt(5) == 0) 900L + r.nextInt(5) else model.ids.random(r) }
                when (r.nextInt(3)) {
                    0 -> {
                        val id = registry.add("L${names++}")
                        assertTrue("$where: id $id not above $maxIssued", id > maxIssued)
                        maxIssued = id
                        model = model.append(id)
                        count("created")
                    }
                    1 -> {
                        val id = pickId()
                        val expected = model.delete(id)
                        val actual = registry.delete(id)
                        when (expected) {
                            is LedgerDeleteResult.Deleted -> {
                                assertTrue("$where: $actual", actual is LedgerDeleteResult.Deleted)
                                assertEquals(where, expected.list.ids, (actual as LedgerDeleteResult.Deleted).list.ids)
                                model = expected.list
                                count("deleted")
                            }
                            else -> {
                                assertEquals(where, expected, actual)
                                assertEquals("$where: refused delete changed data", before, dump(db))
                                count(if (expected == LedgerDeleteResult.LastLedger) "last refused" else "unknown refused")
                            }
                        }
                    }
                    else -> {
                        val id = pickId()
                        val to = r.nextInt(-1, model.ids.size + 2)
                        val moved = registry.move(id, to)
                        if (id in model.ids) {
                            assertTrue(where, moved)
                            model = model.move(id, to)
                            count("moved")
                        } else {
                            assertEquals(where, false, moved)
                            assertEquals("$where: refused move changed data", before, dump(db))
                        }
                    }
                }
                val listed = registry.list()
                assertEquals(where, model.ids, listed.map { it.id })
                assertEquals(where, listed.indices.toList(), listed.map { it.sortOrder })
                assertEquals(where, listed.indices.map { "sortOrder=$it" }, rows(db.openHelper.readableDatabase, "SELECT sortOrder FROM ledger ORDER BY sortOrder").map { it.single() })
                assertTrue(where, listed.isNotEmpty())
            }
            db.close()
        }
        for ((branch, times) in hit) assertTrue("random sequences never reached: $branch", times > 0)
    }

    // M6-3.10
    @Test
    fun `M6-3_10 rename validates with LedgerName and writes nothing when refused`(): Unit = runBlocking {
        val db = memory()
        val registry = LedgerRegistry(db)
        assertEquals(2L, registry.add("Travel"))
        val before = dump(db)
        assertEquals(LedgerNameResult.Duplicate, registry.rename(2, " 生活账本 "))
        assertEquals(before, dump(db))
        assertEquals(LedgerNameResult.Blank, registry.rename(2, ""))
        assertEquals(before, dump(db))
        assertEquals(LedgerNameResult.TooLong, registry.rename(2, "一二三四五六七八九十一二三"))
        assertEquals(before, dump(db))
        assertEquals(LedgerNameResult.Ok("TRAVEL"), registry.rename(2, "TRAVEL"))
        assertEquals(LedgerNameResult.Ok("家"), registry.rename(1, "家"))
        assertEquals(listOf("家", "TRAVEL"), ledgerRows(db).map { it[1] })
    }

    // M6-3.11
    @Test
    fun `M6-3_11 recolor, re-icon and move persist after reopen`(): Unit = runBlocking {
        val first = file()
        val registry = LedgerRegistry(first)
        registry.add("二")
        registry.add("三")
        val color = LedgerPalette.colors[5].key
        val icon = LedgerIcons.all[3].key
        assertTrue(registry.setColor(2, color))
        assertTrue(registry.setIcon(2, icon))
        assertTrue(registry.move(3, 0))
        first.close()

        val db = file()
        assertEquals(
            listOf(
                listOf<Any>(3L, "三", "CASHBOOK", green, "book", 0),
                listOf<Any>(1L, "生活账本", "CASHBOOK", green, "book", 1),
                listOf<Any>(2L, "二", "CASHBOOK", color, icon, 2),
            ),
            ledgerRows(db),
        )
        assertEquals(listOf(3L, 1L, 2L), LedgerRegistry(db).list().map { it.id })
    }

    // M6-3.12
    @Test
    fun `M6-3_12 the last ledger cannot be deleted`(): Unit = runBlocking {
        val db = memory()
        val registry = LedgerRegistry(db)
        val before = dump(db)
        assertEquals(LedgerDeleteResult.LastLedger, registry.delete(1))
        assertEquals(LedgerDeleteResult.LastLedger, registry.markDeleting(1))
        assertEquals(before, dump(db))
        assertEquals(listOf(1L), registry.list().map { it.id })
    }

    // M6-3.13
    @Test
    fun `M6-3_13 last-used and target are stored in meta's setting table`(): Unit = runBlocking {
        val fresh = LedgerRegistry(memory())
        assertEquals(null, fresh.lastUsed())
        assertEquals(null, fresh.target())

        val first = file()
        val registry = LedgerRegistry(first)
        registry.add("二")
        registry.setLastUsed(2)
        registry.setTarget(2)
        first.close()

        val db = file()
        val again = LedgerRegistry(db)
        assertEquals(2L, again.lastUsed())
        assertEquals(2L, again.target())
        val sqlite = db.openHelper.readableDatabase
        assertEquals(listOf(listOf("value=2")), rows(sqlite, "SELECT value FROM setting WHERE `key` = 'target.ledgerId'"))
        assertEquals(listOf(listOf("value=2")), rows(sqlite, "SELECT value FROM setting WHERE `key` = 'ledger.lastId'"))
    }

    // M6-3.14（实现时补，决定 4/13）：删除做到一半先打“正在删”标记；标记的账本不再列出，重开仍在，之后能把删除做完，id 1 也一样且不重建。
    @Test
    fun `M6-3_14 a ledger marked as deleting is hidden, survives reopen and can be finished`(): Unit = runBlocking {
        val first = file()
        val registry = LedgerRegistry(first)
        registry.add("二")
        registry.add("三")
        val marked = registry.markDeleting(2)
        assertTrue("$marked", marked is LedgerDeleteResult.Deleted)
        assertEquals(listOf(1L, 3L), (marked as LedgerDeleteResult.Deleted).list.ids)
        assertEquals(listOf(1L, 3L), registry.list().map { it.id })
        assertEquals(listOf(0, 1), registry.list().map { it.sortOrder })
        assertEquals(listOf(2L), registry.markedForDeletion())
        // 标记的账本不能再改，也不参与重名检查
        assertEquals(false, registry.setColor(2, green))
        assertEquals(false, registry.move(2, 0))
        assertEquals(LedgerCreateResult.Created(4), registry.create(LedgerType.CASHBOOK, "二", "book", green))
        first.close()

        val db = file()
        val again = LedgerRegistry(db)
        assertEquals(listOf(2L), again.markedForDeletion())
        assertEquals(listOf(listOf("deleting=1")), rows(db.openHelper.readableDatabase, "SELECT deleting FROM ledger WHERE id = 2"))
        assertTrue(again.delete(2) is LedgerDeleteResult.Deleted)
        assertEquals(emptyList<Long>(), again.markedForDeletion())
        assertEquals(listOf(1L, 3L, 4L), again.list().map { it.id })

        // 生活账本（id 1）被标记后也照样删完，不会再长出一本新的生活账本
        assertTrue(again.markDeleting(1) is LedgerDeleteResult.Deleted)
        assertTrue(again.delete(1) is LedgerDeleteResult.Deleted)
        db.close()
        val third = LedgerRegistry(file())
        assertEquals(listOf(3L, 4L), third.list().map { it.id })
        assertEquals(listOf(0, 1), third.list().map { it.sortOrder })
        assertEquals(LedgerCreateResult.Created(5), third.create(LedgerType.CASHBOOK, "生活账本", "book", green))
    }

    // M6-3.15（实现时补）：对不存在的账本改色、改图标、排序都被拒绝且什么都不变；改名不存在的账本是调用方的错，直接报错。
    @Test
    fun `M6-3_15 operations on an unknown ledger change nothing`(): Unit = runBlocking {
        val db = memory()
        val registry = LedgerRegistry(db)
        val before = dump(db)
        assertEquals(false, registry.setColor(9, green))
        assertEquals(false, registry.setIcon(9, "book"))
        assertEquals(false, registry.move(9, 0))
        assertEquals(LedgerDeleteResult.NotFound, registry.delete(9))
        assertEquals(LedgerDeleteResult.NotFound, registry.markDeleting(9))
        try {
            registry.rename(9, "新名字")
            fail("renaming an unknown ledger must fail")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("9"))
        }
        assertEquals(before, dump(db))
    }
}
