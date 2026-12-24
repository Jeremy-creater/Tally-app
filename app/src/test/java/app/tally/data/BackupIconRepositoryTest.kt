package app.tally.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.BackupCategory
import app.tally.core.backup.BackupCodec
import app.tally.core.backup.BackupDecodeResult
import app.tally.core.backup.BackupIssue
import app.tally.core.backup.BackupSnapshot
import app.tally.core.entry.EntryType
import app.tally.core.entry.EntryType.EXPENSE
import app.tally.core.entry.EntryType.INCOME
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import kotlin.random.Random

/** 备份和恢复带上分类图标；旧备份按名字配默认图标；恢复不了的文件一行都不改。 */
@RunWith(AndroidJUnit4::class)
class BackupIconRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val resolver: ContentResolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val db = inMemoryDb()
    private val other = inMemoryDb()
    private val repo = BackupRepository(db, resolver, clock = { 1_796_097_600_000L })

    @After
    fun close() {
        db.close()
        other.close()
    }

    private suspend fun categories(d: TallyDatabase) = CategoryRepository(d).all()

    private suspend fun icons(d: TallyDatabase) = categories(d).associate { it.id to it.icon }

    private fun category(id: Long, parentId: Long?, name: String, type: EntryType = EXPENSE, icon: String = "") =
        BackupCategory(id, parentId, type, name, id.toInt(), false, icon)

    private fun snapshot(version: Int, categories: List<BackupCategory>) = BackupSnapshot(
        formatVersion = version, createdAt = 1, categories = categories, tags = emptyList(), entries = emptyList(),
        entryTags = emptyList(), settings = emptyMap(),
    )

    private suspend fun restoreText(text: String): RestoreResult {
        val decoded = BackupCodec.decode(text) as BackupDecodeResult.Ok
        return repo.restore(decoded.snapshot)
    }

    // M2-25
    @Test
    fun `icons travel through a file into another database`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val categories = CategoryRepository(db)
        categories.setIcon(db.category("餐饮").id, "☕")
        categories.setIcon(db.category("三餐").id, "🚲")
        categories.setIcon(db.category("工资").id, "📦")
        categories.add(EXPENSE, db.category("餐饮").id, "外卖")
        categories.add(EXPENSE, null, "宠物")
        val before = categories(db)
        assertEquals("🚲", before.single { it.name == "三餐" }.icon)
        assertEquals("☕", before.single { it.name == "外卖" }.icon)

        val file = Uri.fromFile(tmp.newFile("icons.json"))
        repo.writeTo(file)
        val target = BackupRepository(other, resolver)
        val read = target.readFrom(file) as BackupDecodeResult.Ok
        assertEquals(RestoreResult.Ok, target.restore(read.snapshot))
        assertEquals(before, categories(other))
    }

    // M2-29
    @Test
    fun `old files get default icons by name, whatever they claim`(): Unit = runBlocking {
        val list = listOf(
            category(2, 9, "自定义"),
            category(9, null, "房贷"),
            category(1, null, "餐饮"),
            category(3, 1, "三餐"),
            category(4, null, "吃喝改名"),
            category(5, 4, "停车过路"),
            category(6, 1, "其他"),
            category(7, null, "工资", INCOME),
        )
        val expected = mapOf(
            1L to "🍜", 2L to "🏦", 3L to "🍜", 4L to "🏷️", 5L to "🅿️", 6L to "🍜", 7L to "💼", 9L to "🏦",
        )
        for (version in 1..4) {
            val json = JSONObject(BackupCodec.encode(snapshot(version, list)))
            val rows = json.getJSONArray("categories")
            for (i in 0 until rows.length()) rows.getJSONObject(i).put("icon", "🚀")

            assertEquals("v$version", RestoreResult.Ok, restoreText(json.toString()))
            assertEquals("v$version", expected, icons(db))
        }
    }

    // M2-30 / M2-32
    @Test
    fun `blank icons are filled and any other short icon is kept as it is`(): Unit = runBlocking {
        val list = listOf(
            category(1, null, "餐饮", icon = ""),
            category(2, 1, "三餐", icon = "  "),
            category(3, null, "居住", icon = "🚀"),
            category(4, 3, "自定义", icon = ""),
            category(5, null, "购物", icon = "x".repeat(16)),
        )
        assertEquals(RestoreResult.Ok, restoreText(BackupCodec.encode(snapshot(5, list))))
        assertEquals(mapOf(1L to "🍜", 2L to "🍜", 3L to "🚀", 4L to "🚀", 5L to "x".repeat(16)), icons(db))
    }

    private suspend fun namesAndIcons(d: TallyDatabase) = categories(d).associate { it.id to (it.name to it.icon) }

    // M51-R1：旧备份里的旧名字原样恢复，图标按名字配。
    @Test
    fun `old files keep the old subcategory names and get their icons`(): Unit = runBlocking {
        val list = listOf(
            category(1, null, "餐饮"),
            category(2, 1, "零食饮料水果"),
            category(3, null, "玩乐改名"),
            category(4, 3, "旅行住宿门票"),
        )
        val expected = mapOf(
            1L to ("餐饮" to "🍜"), 2L to ("零食饮料水果" to "🥤"), 3L to ("玩乐改名" to "🏷️"), 4L to ("旅行住宿门票" to "✈️"),
        )
        for (version in 1..4) {
            val json = JSONObject(BackupCodec.encode(snapshot(version, list)))
            val rows = json.getJSONArray("categories")
            for (i in 0 until rows.length()) rows.getJSONObject(i).put("icon", "🚀")

            assertEquals("v$version", RestoreResult.Ok, restoreText(json.toString()))
            assertEquals("v$version", expected, namesAndIcons(db))
        }
    }

    // M51-R2
    @Test
    fun `a format 5 file fills blank icons on old names and keeps chosen ones`(): Unit = runBlocking {
        val list = listOf(
            category(1, null, "餐饮", icon = "🍜"),
            category(2, 1, "零食饮料水果", icon = ""),
            category(3, null, "娱乐", icon = "🎮"),
            category(4, 3, "旅行住宿门票", icon = "  "),
            category(5, null, "宠物", icon = "🐶"),
            category(6, 5, "零食饮料水果", icon = "☕"),
        )
        assertEquals(RestoreResult.Ok, restoreText(BackupCodec.encode(snapshot(5, list))))
        assertEquals(
            mapOf(
                1L to ("餐饮" to "🍜"), 2L to ("零食饮料水果" to "🥤"), 3L to ("娱乐" to "🎮"),
                4L to ("旅行住宿门票" to "✈️"), 5L to ("宠物" to "🐶"), 6L to ("零食饮料水果" to "☕"),
            ),
            namesAndIcons(db),
        )
    }

    // M51-R3：恢复从不改分类名；恢复再备份，分类原样回来。
    @Test
    fun `restoring then exporting returns the same category names`(): Unit = runBlocking {
        val names = listOf("零食饮料水果", "旅行住宿门票", "零食水果", "旅行出游", "餐饮", "娱乐", "宠物", "it's")
        for (seed in 1..40) {
            val r = Random(seed)
            val ids = (1L..60L).shuffled(r).iterator()
            fun row(parentId: Long?, type: EntryType, order: Int) = BackupCategory(
                ids.next(), parentId, type, names.random(r), order, r.nextBoolean(), listOf("", "  ", "☕", "🚀").random(r),
            )
            val list = buildList {
                repeat(r.nextInt(1, 5)) { i ->
                    val parent = row(null, EntryType.entries.random(r), i)
                    add(parent)
                    repeat(r.nextInt(0, 6)) { j -> add(row(parent.id, parent.type, j)) }
                }
            }
            assertEquals("seed $seed", RestoreResult.Ok, restoreText(BackupCodec.encode(snapshot(5, list))))

            val out = repo.snapshot()
            assertEquals("seed $seed", 5, out.formatVersion)
            val before = list.sortedBy { it.id }
            val after = out.categories.sortedBy { it.id }
            assertEquals("seed $seed", before.map { it.copy(icon = "") }, after.map { it.copy(icon = "") })
            for ((a, b) in before.zip(after)) if (a.icon.isNotBlank()) assertEquals("seed $seed id ${a.id}", a.icon, b.icon)
        }
    }

    // M2-31
    @Test
    fun `an over long icon is refused with the database untouched`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val before = repo.snapshot()
        val categoriesBefore = categories(db)
        val bad = snapshot(5, listOf(category(1, null, "餐饮", icon = "🍜"), category(2, 1, "三餐", icon = "x".repeat(17))))

        assertEquals(RestoreResult.Invalid(BackupIssue.IconTooLong(2)), restoreText(BackupCodec.encode(bad)))
        assertEquals(before, repo.snapshot())
        assertEquals(categoriesBefore, categories(db))
    }
}
