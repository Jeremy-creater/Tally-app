package app.tally.core.backup

import app.tally.core.backup.BackupIssue.BudgetNotTopExpense
import app.tally.core.backup.BackupIssue.DanglingBudgetCategory
import app.tally.core.backup.BackupIssue.DanglingRuleCategory
import app.tally.core.backup.BackupIssue.DuplicateBudget
import app.tally.core.backup.BackupIssue.DuplicateId
import app.tally.core.backup.BackupIssue.InvalidBudgetAmount
import app.tally.core.backup.BackupIssue.InvalidId
import app.tally.core.backup.BackupIssue.InvalidRuleAmount
import app.tally.core.backup.BackupIssue.InvalidTotalBudget
import app.tally.core.backup.BackupIssue.RuleTypeMismatch
import io.kotest.property.PropTestConfig
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** 备份格式第 2 版：多了分类预算和周期账。第 1 版文件照样能读；第 2 版缺内容算损坏；内容对不上就拒绝。 */
class BackupV2Test {
    private val s = BackupSamples.goldenV2
    private val rule = s.recurringRules.single()
    private val budget = s.categoryBudgets.single()

    private fun golden(): JsonObject = Json.parseToJsonElement(BackupSamples.goldenV2Text()).jsonObject

    private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

    private fun decode(o: JsonObject) = BackupCodec.decode(o.toString())

    private fun check(snapshot: BackupSnapshot) = BackupValidator.validate(snapshot)

    private fun invalid(issue: BackupIssue) = BackupValidation.Invalid(issue)

    // M23-01
    @Test
    fun `new snapshots are written as version 5 with both lists even when empty`() {
        val empty = BackupSnapshot(createdAt = 1, categories = emptyList(), tags = emptyList(), entries = emptyList(), entryTags = emptyList(), settings = emptyMap())
        val o = Json.parseToJsonElement(BackupCodec.encode(empty)).jsonObject
        assertEquals(JsonPrimitive(5), o["formatVersion"])
        assertEquals(JsonArray(emptyList()), o["categoryBudgets"])
        assertEquals(JsonArray(emptyList()), o["recurringRules"])
        assertEquals(BackupDecodeResult.Ok(empty), BackupCodec.decode(o.toString()))
    }

    // M23-01
    @Test
    fun `every valid version 5 snapshot survives encode and decode and stays valid`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), BackupSamples.validSnapshots) { snap ->
            assertEquals(5, snap.formatVersion)
            val decoded = BackupCodec.decode(BackupCodec.encode(snap))
            assertEquals(BackupDecodeResult.Ok(snap), decoded)
            assertEquals(BackupValidation.Ok, check((decoded as BackupDecodeResult.Ok).snapshot))
        }
    }

    // M23-02
    @Test
    fun `golden v2 sample decodes to the expected snapshot and is valid`() {
        assertEquals(BackupDecodeResult.Ok(s), BackupCodec.decode(BackupSamples.goldenV2Text()))
        assertEquals(BackupValidation.Ok, check(s))
    }

    // M23-03
    @Test
    fun `v1 sample still decodes, with no budgets and no recurring rules`() {
        val r = BackupCodec.decode(BackupSamples.goldenText()) as BackupDecodeResult.Ok
        assertEquals(1, r.snapshot.formatVersion)
        assertEquals(emptyList<BackupCategoryBudget>(), r.snapshot.categoryBudgets)
        assertEquals(emptyList<BackupRecurringRule>(), r.snapshot.recurringRules)
        assertEquals(BackupValidation.Ok, check(r.snapshot))
    }

    // M23-03: a v1 file has no such lists; anything under those names is an unknown field
    @Test
    fun `lists planted in a v1 file are ignored`() {
        val v1 = Json.parseToJsonElement(BackupSamples.goldenText()).jsonObject
        val planted = v1.with("categoryBudgets", golden().getValue("categoryBudgets")).with("recurringRules", JsonPrimitive("junk"))
        assertEquals(BackupDecodeResult.Ok(BackupSamples.golden), decode(planted))
    }

    // M23-04
    @Test
    fun `version 2 without either list is Corrupt, not empty`() {
        for (key in listOf("categoryBudgets", "recurringRules")) {
            assertEquals(key, BackupDecodeResult.Corrupt, decode(JsonObject(golden() - key)))
            assertEquals(key, BackupDecodeResult.Corrupt, decode(golden().with(key, JsonNull)))
        }
        assertEquals(BackupDecodeResult.NewerVersion(6), decode(golden().with("formatVersion", JsonPrimitive(6))))
    }

    // M23-04 / M23-05
    @Test
    fun `a rule missing any column or with an unknown value is Corrupt`() {
        val row = golden().getValue("recurringRules").jsonArray.single().jsonObject
        assertEquals(12, row.size)
        for (key in row.keys) {
            assertEquals(key, BackupDecodeResult.Corrupt, decode(golden().with("recurringRules", JsonArray(listOf(JsonObject(row - key))))))
        }
        for (key in listOf("frequency", "currency", "type")) {
            val bad = JsonObject(row + (key to JsonPrimitive("BOGUS")))
            assertEquals(key, BackupDecodeResult.Corrupt, decode(golden().with("recurringRules", JsonArray(listOf(bad)))))
        }
    }

    // M23-05
    @Test
    fun `rules that cannot be restored are rejected with their own reason`() {
        fun one(r: BackupRecurringRule) = check(s.copy(recurringRules = listOf(r)))
        assertEquals(invalid(DanglingRuleCategory(7)), one(rule.copy(categoryId = 999)))
        assertEquals(invalid(RuleTypeMismatch(7)), one(rule.copy(categoryId = 5)))
        for (cents in listOf(0L, -1L, 1_000_000_001L, Long.MIN_VALUE)) {
            assertEquals("$cents", invalid(InvalidRuleAmount(7)), one(rule.copy(originalCents = cents)))
        }
        assertEquals(invalid(InvalidId(RowKind.RULE, 0)), one(rule.copy(id = 0)))
        assertEquals(invalid(DuplicateId(RowKind.RULE, 7)), check(s.copy(recurringRules = listOf(rule, rule.copy(note = "同 id")))))
        for (cents in listOf(1L, 1_000_000_000L)) assertEquals("$cents", BackupValidation.Ok, one(rule.copy(originalCents = cents)))
    }

    // M23-05
    @Test
    fun `budgets that cannot be restored are rejected with their own reason`() {
        fun one(b: BackupCategoryBudget) = check(s.copy(categoryBudgets = listOf(b)))
        assertEquals(invalid(DanglingBudgetCategory(999)), one(budget.copy(categoryId = 999)))
        assertEquals(invalid(BudgetNotTopExpense(2)), one(budget.copy(categoryId = 2)))
        assertEquals(invalid(BudgetNotTopExpense(5)), one(budget.copy(categoryId = 5)))
        assertEquals(invalid(DuplicateBudget(1)), check(s.copy(categoryBudgets = listOf(budget, budget.copy(cents = 2)))))
        for (cents in listOf(0L, -1L, 1_000_000_001L)) {
            assertEquals("$cents", invalid(InvalidBudgetAmount(1)), one(budget.copy(cents = cents)))
        }
        for (cents in listOf(1L, 1_000_000_000L)) assertEquals("$cents", BackupValidation.Ok, one(budget.copy(cents = cents)))
    }

    // M23-05
    @Test
    fun `total budget must be plain whole cents within the cap`() {
        fun total(v: String) = check(s.copy(settings = s.settings + ("budget.total" to v)))
        for (v in listOf("", "abc", "0", "-1", "1.5", "1000000001", "99999999999999999999", "+5", "05", " 5", "５")) {
            assertEquals("<$v>", invalid(InvalidTotalBudget(v)), total(v))
        }
        for (v in listOf("1", "1000000000")) assertEquals(v, BackupValidation.Ok, total(v))
        assertEquals(BackupValidation.Ok, check(s.copy(settings = emptyMap())))
    }
}
