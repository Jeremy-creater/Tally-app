package app.tally.core.backup

import app.tally.core.backup.BackupIssue.BlankMerchant
import app.tally.core.backup.BackupIssue.BlankPendingIdentity
import app.tally.core.backup.BackupIssue.DanglingMerchantCategory
import app.tally.core.backup.BackupIssue.DuplicateId
import app.tally.core.backup.BackupIssue.DuplicateMerchantRule
import app.tally.core.backup.BackupIssue.DuplicatePendingIdentity
import app.tally.core.backup.BackupIssue.InvalidId
import app.tally.core.backup.BackupIssue.InvalidPendingAmount
import app.tally.core.backup.BackupIssue.InvalidPendingTime
import app.tally.core.backup.BackupIssue.MerchantTypeMismatch
import app.tally.core.backup.BackupIssue.TrustedIncomeMerchant
import app.tally.core.entry.EntryType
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
import org.junit.Assert.assertFalse
import org.junit.Test

/** 备份格式第 3 版：多了商户设置和待确认的账。旧文件照样能读；第 3 版缺内容算损坏；内容对不上就拒绝。 */
class BackupV3Test {
    private val s = BackupSamples.goldenV3
    private val shop = s.merchantRules[0]
    private val company = s.merchantRules[1]
    private val pending = s.pendingPayments.single()

    private fun golden(): JsonObject = Json.parseToJsonElement(BackupSamples.goldenV3Text()).jsonObject

    private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

    private fun decode(o: JsonObject) = BackupCodec.decode(o.toString())

    private fun check(snapshot: BackupSnapshot) = BackupValidator.validate(snapshot)

    private fun invalid(issue: BackupIssue) = BackupValidation.Invalid(issue)

    private fun ok(text: String) = (BackupCodec.decode(text) as BackupDecodeResult.Ok).snapshot

    // M35-01
    @Test
    fun `every merchant setting and pending column survives encode and decode`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), BackupSamples.validSnapshots) { snap ->
            val text = BackupCodec.encode(snap)
            val o = Json.parseToJsonElement(text).jsonObject
            assertEquals(JsonPrimitive(5), o["formatVersion"])
            assertEquals(snap.merchantRules.size, o.getValue("merchantRules").jsonArray.size)
            assertEquals(snap.pendingPayments.size, o.getValue("pendingPayments").jsonArray.size)
            assertEquals(BackupDecodeResult.Ok(snap), BackupCodec.decode(text))
            assertEquals(BackupValidation.Ok, check(snap))
        }
    }

    // M35-02
    @Test
    fun `golden v3 sample decodes to the expected snapshot, is valid, and the current version is 5`() {
        assertEquals(BackupDecodeResult.Ok(s), BackupCodec.decode(BackupSamples.goldenV3Text()))
        assertEquals(BackupValidation.Ok, check(s))
        assertEquals(5, BackupSnapshot.FORMAT_VERSION)
    }

    // M35-03
    @Test
    fun `v1 and v2 samples decode with no merchant settings and nothing pending`() {
        for (text in listOf(BackupSamples.goldenText(), BackupSamples.goldenV2Text())) {
            val snap = ok(text)
            assertEquals(emptyList<BackupMerchantRule>(), snap.merchantRules)
            assertEquals(emptyList<BackupPendingPayment>(), snap.pendingPayments)
            assertEquals(BackupValidation.Ok, check(snap))
        }
    }

    // M35-03: older formats have no such lists; anything under those names is an unknown field
    @Test
    fun `new lists planted in an older file are ignored`() {
        for (text in listOf(BackupSamples.goldenText(), BackupSamples.goldenV2Text())) {
            val planted = Json.parseToJsonElement(text).jsonObject
                .with("merchantRules", golden().getValue("merchantRules"))
                .with("pendingPayments", JsonPrimitive("junk"))
            assertEquals(BackupDecodeResult.Ok(ok(text)), decode(planted))
        }
    }

    // M35-04
    @Test
    fun `version 3 without any list is Corrupt, not empty, and version 6 is newer`() {
        for (key in listOf("merchantRules", "pendingPayments", "categoryBudgets", "recurringRules")) {
            assertEquals(key, BackupDecodeResult.Corrupt, decode(JsonObject(golden() - key)))
            assertEquals(key, BackupDecodeResult.Corrupt, decode(golden().with(key, JsonNull)))
        }
        assertEquals(BackupDecodeResult.NewerVersion(6), decode(golden().with("formatVersion", JsonPrimitive(6))))
    }

    // M35-04
    @Test
    fun `a merchant setting or pending row missing any column is Corrupt`() {
        for ((list, columns) in listOf("merchantRules" to 4, "pendingPayments" to 7)) {
            val row = golden().getValue(list).jsonArray.first().jsonObject
            assertEquals(columns, row.size)
            for (key in row.keys) {
                assertEquals("$list.$key", BackupDecodeResult.Corrupt, decode(golden().with(list, JsonArray(listOf(JsonObject(row - key))))))
            }
        }
    }

    // M35-05
    @Test
    fun `merchant settings that cannot be restored are rejected with their own reason`() {
        fun rules(vararg r: BackupMerchantRule) = check(s.copy(merchantRules = r.toList()))
        assertEquals(invalid(DanglingMerchantCategory("虚构超市")), rules(shop.copy(categoryId = 999)))
        assertEquals(invalid(MerchantTypeMismatch("虚构超市")), rules(shop.copy(categoryId = 5)))
        assertEquals(invalid(MerchantTypeMismatch("虚构公司")), rules(company.copy(categoryId = 2)))
        assertEquals(invalid(TrustedIncomeMerchant("虚构公司")), rules(company.copy(trusted = true)))
        for (name in listOf("", "  ", "\t")) assertEquals("<$name>", invalid(BlankMerchant(2)), rules(shop.copy(merchant = name)))
        assertEquals(invalid(DuplicateMerchantRule("虚构超市", EntryType.EXPENSE)), rules(shop, shop.copy(trusted = false)))
        assertEquals(BackupValidation.Ok, rules(shop, company.copy(merchant = shop.merchant)))
        assertEquals(BackupValidation.Ok, rules(shop.copy(trusted = false)))
    }

    // M35-05
    @Test
    fun `pending payments that cannot be restored are rejected with their own reason`() {
        fun rows(vararg p: BackupPendingPayment) = check(s.copy(pendingPayments = p.toList()))
        assertEquals(invalid(DuplicateId(RowKind.PENDING, 4)), rows(pending, pending.copy(identity = "other")))
        assertEquals(invalid(InvalidId(RowKind.PENDING, 0)), rows(pending.copy(id = 0)))
        assertEquals(invalid(DuplicatePendingIdentity(5)), rows(pending, pending.copy(id = 5)))
        for (identity in listOf("", "   ")) assertEquals(invalid(BlankPendingIdentity(4)), rows(pending.copy(identity = identity)))
        for (cents in listOf(0L, -1L, 1_000_000_001L, Long.MIN_VALUE)) {
            assertEquals("$cents", invalid(InvalidPendingAmount(4)), rows(pending.copy(cents = cents)))
        }
        assertEquals(invalid(InvalidPendingTime(4)), rows(pending.copy(occurredAt = -1)))
        assertEquals(invalid(InvalidPendingTime(4)), rows(pending.copy(createdAt = -1)))
        for (good in listOf(pending.copy(merchant = ""), pending.copy(cents = 1), pending.copy(cents = 1_000_000_000), pending.copy(occurredAt = 0, createdAt = 0))) {
            assertEquals("$good", BackupValidation.Ok, rows(good))
        }
        assertEquals(BackupValidation.Ok, rows(pending, pending.copy(id = 5, identity = "other", type = EntryType.INCOME)))
    }

    // M35-05: with many good rows around it, the reason names the bad one
    @Test
    fun `a rejection names the offending row, wherever it sits`() {
        val pendings = (1L..5L).map { pending.copy(id = it * 10, identity = "id$it") }
        val rules = (1..5).map { shop.copy(merchant = "店$it") }
        fun issueOf(snapshot: BackupSnapshot) = (check(snapshot) as BackupValidation.Invalid).issue
        for (i in 0 until 5) {
            val id = pendings[i].id
            fun broken(change: (BackupPendingPayment) -> BackupPendingPayment) =
                issueOf(s.copy(pendingPayments = pendings.toMutableList().also { it[i] = change(it[i]) }))
            assertEquals(id, (broken { it.copy(cents = 0) } as InvalidPendingAmount).pendingId)
            assertEquals(id, (broken { it.copy(occurredAt = -1) } as InvalidPendingTime).pendingId)
            assertEquals(id, (broken { it.copy(identity = " ") } as BlankPendingIdentity).pendingId)

            val name = rules[i].merchant
            fun badRule(change: (BackupMerchantRule) -> BackupMerchantRule) =
                issueOf(s.copy(merchantRules = rules.toMutableList().also { it[i] = change(it[i]) }))
            assertEquals(name, (badRule { it.copy(categoryId = 999) } as DanglingMerchantCategory).merchant)
            assertEquals(name, (badRule { it.copy(categoryId = 5) } as MerchantTypeMismatch).merchant)
            assertEquals(name, (badRule { it.copy(type = EntryType.INCOME, categoryId = 5) } as TrustedIncomeMerchant).merchant)
            val twice = issueOf(s.copy(merchantRules = rules + rules[i])) as DuplicateMerchantRule
            assertEquals(name to EntryType.EXPENSE, twice.merchant to twice.type)
            val sameIdentity = issueOf(s.copy(pendingPayments = pendings + pendings[i].copy(id = 99))) as DuplicatePendingIdentity
            assertEquals(99L, sameIdentity.pendingId)
            val sameId = issueOf(s.copy(pendingPayments = pendings + pendings[i].copy(identity = "新"))) as DuplicateId
            assertEquals(RowKind.PENDING to id, sameId.kind to sameId.id)
        }
    }

    // M35-11
    @Test
    fun `the file has no place for unrecognized text or the switch`() {
        val o = Json.parseToJsonElement(BackupCodec.encode(s)).jsonObject
        assertEquals(
            setOf(
                "magic", "formatVersion", "createdAt", "categories", "tags", "entries", "entryTags", "settings",
                "categoryBudgets", "recurringRules", "merchantRules", "pendingPayments",
            ),
            o.keys,
        )
        assertFalse(o.toString().contains("unrecognized", ignoreCase = true))
    }
}
