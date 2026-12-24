package app.tally.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.category.DefaultCategories
import app.tally.core.entry.EntryType
import app.tally.data.entity.EntryTagCrossRef
import app.tally.data.entity.TagEntity
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 数据库 v1：建库时写默认分类（只写一次），以及外键约束。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class TallyDatabaseTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val opened = mutableListOf<TallyDatabase>()
    private val fileName = "w3-test.db"

    private fun open(name: String? = null): TallyDatabase =
        (if (name == null) inMemoryDb() else TallyDatabase.builder(context, name).build()).also { opened += it }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(fileName)
    }

    // W3-03
    @Test
    fun `fresh database holds exactly the PRD default categories in order`(): Unit = runBlocking {
        val db = open()
        val all = db.categoryDao().getAll()
        val parents = all.filter { it.parentId == null }
        val children = all.filter { it.parentId != null }
        assertEquals(16, parents.size)
        assertEquals(11, parents.count { it.type == EntryType.EXPENSE })
        assertEquals(5, parents.count { it.type == EntryType.INCOME })
        assertEquals(44, children.size)
        assertTrue("no default is hidden", all.none { it.hidden })

        assertEquals(
            listOf("餐饮", "居住", "交通", "购物", "通讯订阅", "医疗健康", "学习", "娱乐", "人情", "金融", "其他"),
            db.categoryDao().parents(EntryType.EXPENSE).map { it.name },
        )
        assertEquals(
            listOf("工资", "年终奖", "副业", "投资理财", "其他"),
            db.categoryDao().parents(EntryType.INCOME).map { it.name },
        )
        val transport = db.categoryDao().parents(EntryType.EXPENSE).single { it.name == "交通" }
        assertEquals(
            listOf("车贷", "充电", "停车过路", "车险", "保养维修", "公共交通", "打车"),
            db.categoryDao().children(transport.id).map { it.name },
        )
    }

    // W3-03 (added): every seeded child matches the core default table and its parent's type.
    @Test
    fun `seeded tree equals the core default table`(): Unit = runBlocking {
        val db = open()
        for (type in EntryType.entries) {
            val seeded = db.categoryDao().parents(type).map { p ->
                val kids = db.categoryDao().children(p.id)
                assertTrue("children of ${p.name} share its type", kids.all { it.type == p.type })
                p.name to kids.map { it.name }
            }
            assertEquals(DefaultCategories.of(type).map { it.name to it.children }, seeded)
        }
    }

    // W3-04
    @Test
    fun `reopening a file database does not seed again`(): Unit = runBlocking {
        val first = open(fileName)
        val dining = first.category("餐饮")
        first.categoryDao().update(dining.copy(name = "吃饭"))
        first.close()

        val again = open(fileName)
        assertEquals(60, again.categoryDao().count())
        assertEquals(1, again.categoryDao().findByName("吃饭").size)
        assertEquals(0, again.categoryDao().findByName("餐饮").size)
    }

    // W3-05
    @Test
    fun `seeding an already seeded database changes nothing`(): Unit = runBlocking {
        val db = open()
        val before = db.categoryDao().getAll()
        assertEquals(60, before.size)
        DatabaseSeeder.seed(db.openHelper.writableDatabase)
        assertEquals(before, db.categoryDao().getAll())
    }

    // W3-06
    @Test
    fun `a category in use cannot be deleted and nothing is lost`(): Unit = runBlocking {
        val db = open()
        val meals = db.category("三餐")
        val e1 = db.entryDao().insert(cnyEntry(meals.id))
        expectConstraintViolation { db.categoryDao().delete(meals) }
        assertEquals(60, db.categoryDao().count())
        assertEquals(meals.id, db.entryDao().getById(e1)?.categoryId)
    }

    // W3-06 (added): deleting the parent of a used child is refused too, keeping the whole branch.
    @Test
    fun `a parent whose child is in use cannot be deleted`(): Unit = runBlocking {
        val db = open()
        val meals = db.category("三餐")
        db.entryDao().insert(cnyEntry(meals.id))
        expectConstraintViolation { db.categoryDao().delete(db.category("餐饮")) }
        assertEquals(60, db.categoryDao().count())
    }

    // W3-07
    @Test
    fun `an entry pointing at a missing category is rejected`(): Unit = runBlocking {
        val db = open()
        expectConstraintViolation { db.entryDao().insert(cnyEntry(999_999)) }
        assertEquals(0, db.entryDao().count())
    }

    // W3-08
    @Test
    fun `deleting an entry removes its tag marks but keeps the tags`(): Unit = runBlocking {
        val db = open()
        val entryId = db.entryDao().insert(cnyEntry(db.category("打车").id))
        val travel = db.tagDao().insert(TagEntity(name = "旅行"))
        val japan = db.tagDao().insert(TagEntity(name = "日本"))
        db.tagDao().insertEntryTag(EntryTagCrossRef(entryId, travel))
        db.tagDao().insertEntryTag(EntryTagCrossRef(entryId, japan))
        assertEquals(2, db.tagDao().entryTagCount())

        db.entryDao().delete(db.entryDao().getById(entryId)!!)
        assertEquals(0, db.tagDao().entryTagCount())
        assertEquals(2, db.tagDao().count())
        assertNull(db.entryDao().getById(entryId))
    }

    // W3-08 (added): tag names are unique.
    @Test
    fun `a second tag with the same name is rejected`(): Unit = runBlocking {
        val db = open()
        db.tagDao().insert(TagEntity(name = "旅行"))
        expectConstraintViolation { db.tagDao().insert(TagEntity(name = "旅行")) }
        assertEquals(1, db.tagDao().count())
    }

    private sealed interface Op {
        val pick: Int
        data class AddEntry(override val pick: Int) : Op
        data class DeleteCategory(override val pick: Int) : Op
        data class DeleteEntry(override val pick: Int) : Op
    }

    // W3-09
    @Test
    fun `no sequence of writes leaves an entry without its category`(): Unit = runBlocking {
        val pick = Arb.int(0, 10_000)
        val op: Arb<Op> = Arb.choice(
            pick.map { Op.AddEntry(it) },
            pick.map { Op.DeleteCategory(it) },
            pick.map { Op.DeleteEntry(it) },
        )
        checkAll(PropTestConfig(iterations = 20), Arb.list(op, 1..30)) { ops ->
            val db = inMemoryDb()
            try {
                for (o in ops) {
                    when (o) {
                        is Op.AddEntry -> {
                            val cats = db.categoryDao().getAll()
                            if (cats.isNotEmpty()) {
                                val c = cats[o.pick % cats.size]
                                db.entryDao().insert(cnyEntry(c.id, type = c.type))
                            }
                        }
                        is Op.DeleteCategory -> {
                            val cats = db.categoryDao().getAll()
                            if (cats.isNotEmpty()) {
                                try {
                                    db.categoryDao().delete(cats[o.pick % cats.size])
                                } catch (_: android.database.sqlite.SQLiteConstraintException) {
                                    // refused because it is in use — that is the point
                                }
                            }
                        }
                        is Op.DeleteEntry -> {
                            val entries = db.entryDao().getAll()
                            if (entries.isNotEmpty()) db.entryDao().delete(entries[o.pick % entries.size])
                        }
                    }
                    assertEquals("dangling entries after $o", 0, danglingEntries(db))
                    assertEquals("orphan child categories after $o", 0, orphanChildren(db))
                }
            } finally {
                db.close()
            }
        }
    }

    private fun scalar(db: TallyDatabase, sql: String): Int =
        db.openHelper.readableDatabase.query(sql).use { c -> c.moveToFirst(); c.getInt(0) }

    private fun danglingEntries(db: TallyDatabase) =
        scalar(db, "SELECT COUNT(*) FROM entry WHERE categoryId NOT IN (SELECT id FROM category)")

    private fun orphanChildren(db: TallyDatabase) =
        scalar(db, "SELECT COUNT(*) FROM category WHERE parentId IS NOT NULL AND parentId NOT IN (SELECT id FROM category)")
}
