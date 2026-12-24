package app.tally.core.backup

import app.tally.core.backup.BackupIssue.DanglingCategory
import app.tally.core.backup.BackupIssue.DanglingEntry
import app.tally.core.backup.BackupIssue.DanglingParent
import app.tally.core.backup.BackupIssue.DanglingTag
import app.tally.core.backup.BackupIssue.DuplicateEntryTag
import app.tally.core.backup.BackupIssue.DuplicateId
import app.tally.core.backup.BackupIssue.DuplicateTagName
import app.tally.core.backup.BackupIssue.EntryTypeMismatch
import app.tally.core.backup.BackupIssue.InconsistentAmount
import app.tally.core.backup.BackupIssue.InvalidAmount
import app.tally.core.backup.BackupIssue.InvalidId
import app.tally.core.backup.BackupIssue.NestedTooDeep
import app.tally.core.backup.BackupIssue.TypeMismatch
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** 恢复前检查备份内容前后是否一致：不一致就给出有类型的问题，绝不抛异常；正常导出的备份一律通过。 */
class BackupValidatorTest {
    private val s = BackupSamples.golden
    private val usd = s.entries[0] // id 1, USD 1050 @ 7.1234 → 7480
    private val cny = s.entries[1] // id 2, CNY 3000

    private fun invalid(issue: BackupIssue) = BackupValidation.Invalid(issue)

    private fun withEntry(e: BackupEntry) = s.copy(entries = listOf(e, cny))

    @Test
    fun `golden sample is valid`() {
        assertEquals(BackupValidation.Ok, BackupValidator.validate(s))
        assertEquals(BackupValidation.Ok, BackupValidator.validate(s.copy(categories = emptyList(), tags = emptyList(), entries = emptyList(), entryTags = emptyList())))
    }

    // W9-04
    @Test
    fun `entry pointing at a missing category is DanglingCategory`() {
        assertEquals(invalid(DanglingCategory(1)), BackupValidator.validate(withEntry(usd.copy(categoryId = 999))))
    }

    // W9-04
    @Test
    fun `entryTag pointing at a missing tag is DanglingTag`() {
        assertEquals(invalid(DanglingTag(77)), BackupValidator.validate(s.copy(entryTags = listOf(BackupEntryTag(1, 77)))))
    }

    // W9-04
    @Test
    fun `duplicate category id is DuplicateId`() {
        val dup = s.copy(categories = s.categories + BackupCategory(3, null, EntryType.INCOME, "副业", 1, false))
        assertEquals(invalid(DuplicateId(RowKind.CATEGORY, 3)), BackupValidator.validate(dup))
    }

    // W9-04
    @Test
    fun `child with a missing parent is DanglingParent`() {
        val orphan = s.copy(categories = s.categories + BackupCategory(9, 42, EntryType.EXPENSE, "孤儿", 0, false))
        assertEquals(invalid(DanglingParent(9)), BackupValidator.validate(orphan))
    }

    // W9-04
    @Test
    fun `child whose type differs from its parent is TypeMismatch`() {
        val mixed = s.copy(categories = s.categories + BackupCategory(9, 6, EntryType.EXPENSE, "奖金", 0, false))
        assertEquals(invalid(TypeMismatch(9)), BackupValidator.validate(mixed))
    }

    @Test
    fun `grandchild and self-parent categories are NestedTooDeep`() {
        val grandchild = s.copy(categories = s.categories + BackupCategory(9, 2, EntryType.EXPENSE, "早餐", 0, false))
        assertEquals(invalid(NestedTooDeep(9)), BackupValidator.validate(grandchild))
        val selfParent = s.copy(categories = s.categories + BackupCategory(9, 9, EntryType.EXPENSE, "自己", 0, false))
        assertEquals(invalid(NestedTooDeep(9)), BackupValidator.validate(selfParent))
    }

    @Test
    fun `entry in a category of the other type is EntryTypeMismatch`() {
        assertEquals(invalid(EntryTypeMismatch(2)), BackupValidator.validate(s.copy(entries = listOf(usd, cny.copy(categoryId = 6)))))
    }

    // W9-04
    @Test
    fun `cny amount not matching original times rate is InconsistentAmount`() {
        assertEquals(invalid(InconsistentAmount(1)), BackupValidator.validate(withEntry(usd.copy(cnyCents = 7479))))
        assertEquals(invalid(InconsistentAmount(1)), BackupValidator.validate(withEntry(usd.copy(cnyCents = 7481))))
    }

    // W9-04
    @Test
    fun `zero cny amount is InvalidAmount`() {
        assertEquals(invalid(InvalidAmount(1)), BackupValidator.validate(withEntry(usd.copy(cnyCents = 0))))
        assertEquals(invalid(InvalidAmount(1)), BackupValidator.validate(withEntry(usd.copy(cnyCents = -7480))))
    }

    // W9-04
    @Test
    fun `two tags with the same name is DuplicateTagName`() {
        assertEquals(invalid(DuplicateTagName("旅行")), BackupValidator.validate(s.copy(tags = s.tags + BackupTag(3, "旅行"))))
    }

    // W9-04b
    @Test
    fun `entryTag pointing at a missing entry is DanglingEntry`() {
        assertEquals(invalid(DanglingEntry(999_999)), BackupValidator.validate(s.copy(entryTags = listOf(BackupEntryTag(999_999, 1)))))
    }

    // W9-04b
    @Test
    fun `duplicate entry and tag ids are DuplicateId with their kind`() {
        val five = cny.copy(id = 5)
        assertEquals(invalid(DuplicateId(RowKind.ENTRY, 5)), BackupValidator.validate(s.copy(entries = listOf(usd, five, five.copy(note = "另一笔")))))
        val tags = listOf(BackupTag(3, "旅行"), BackupTag(3, "日本"))
        assertEquals(invalid(DuplicateId(RowKind.TAG, 3)), BackupValidator.validate(s.copy(tags = tags, entryTags = emptyList())))
    }

    // W9-04b
    @Test
    fun `the same entryTag pair twice is DuplicateEntryTag`() {
        val snap = s.copy(
            tags = listOf(BackupTag(3, "旅行")),
            entries = listOf(usd, cny.copy(id = 5)),
            entryTags = listOf(BackupEntryTag(5, 3), BackupEntryTag(1, 3), BackupEntryTag(5, 3)),
        )
        assertEquals(invalid(DuplicateEntryTag(5, 3)), BackupValidator.validate(snap))
    }

    @Test
    fun `ids that are zero or negative are InvalidId`() {
        assertEquals(invalid(InvalidId(RowKind.ENTRY, 0)), BackupValidator.validate(withEntry(usd.copy(id = 0))))
        assertEquals(invalid(InvalidId(RowKind.TAG, -1)), BackupValidator.validate(s.copy(tags = listOf(BackupTag(-1, "x")), entryTags = emptyList())))
        val zeroCat = s.copy(categories = s.categories + BackupCategory(0, null, EntryType.EXPENSE, "零", 9, false))
        assertEquals(invalid(InvalidId(RowKind.CATEGORY, 0)), BackupValidator.validate(zeroCat))
    }

    // W9-04c: out-of-domain values must not reach FxConverter (which would throw)
    @Test
    fun `out of range original amount or rate is InvalidAmount without throwing`() {
        val cases = listOf(
            usd.copy(originalCents = 0),
            usd.copy(originalCents = 1_000_000_001),
            usd.copy(rateMicros = 0),
            usd.copy(rateMicros = 1_000_000_001),
            usd.copy(originalCents = Long.MIN_VALUE),
            usd.copy(rateMicros = Long.MAX_VALUE),
        )
        for (e in cases) {
            assertEquals("$e", invalid(InvalidAmount(1)), BackupValidator.validate(withEntry(e)))
        }
    }

    // W9-04c
    @Test
    fun `CNY entry with a foreign rate is InconsistentAmount even when the arithmetic matches`() {
        // 1000 × 7.000000 = 7000: consistent arithmetic, but a CNY entry must use rate 1.000000
        val odd = cny.copy(currency = Currency.CNY, originalCents = 1000, rateMicros = 7_000_000, cnyCents = 7000)
        assertEquals(invalid(InconsistentAmount(2)), BackupValidator.validate(s.copy(entries = listOf(usd, odd))))
    }

    // W9-05
    @Test
    fun `every well-formed snapshot validates Ok`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), BackupSamples.validSnapshots) { snap ->
            assertEquals(BackupValidation.Ok, BackupValidator.validate(snap))
        }
    }

    // W9-05
    @Test
    fun `validate never throws on arbitrary snapshots or arbitrary amounts`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), BackupSamples.snapshots(Arb.long())) { snap ->
            assertNotNull(BackupValidator.validate(snap))
        }
        checkAll(PropTestConfig(iterations = 1000), BackupSamples.validWithGarbageAmounts) { snap ->
            assertNotNull(BackupValidator.validate(snap))
        }
    }

    // W9-05 (soundness direction: a valid snapshot stays valid after an encode/decode trip)
    @Test
    fun `decoded valid snapshot is still valid`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 200), BackupSamples.validSnapshots) { snap ->
            val decoded = BackupCodec.decode(BackupCodec.encode(snap)) as BackupDecodeResult.Ok
            assertEquals(BackupValidation.Ok, BackupValidator.validate(decoded.snapshot))
        }
    }
}
