package app.tally.core.backup

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.printableAscii
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

/** F21-8～F21-12：自动备份的纯规则（该不该备份、文件名、留几份、失败原因、备份页那一行）。全部假数据。 */
class AutoBackupRulesTest {
    private val sh = ZoneId.of("Asia/Shanghai")
    private val utc = ZoneId.of("UTC")
    private val ny = ZoneId.of("America/New_York")
    private val seed = 20261221L

    private fun at(text: String, zone: ZoneId = sh): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun utcAt(text: String): Long = Instant.parse(text).toEpochMilli()
    private fun auto(date: String) = "tally-auto-$date.json"

    // ---------- isDue ----------

    // 4.D1：边界表（上海时间）
    @Test
    fun `isDue boundary table in Shanghai`() {
        val now = at("2026-12-21T10:00")
        assertTrue("从没自动备份过", AutoBackupRules.isDue(null, now, sh))
        assertFalse("今天 00:00", AutoBackupRules.isDue(at("2026-12-21T00:00:00.000"), now, sh))
        assertFalse("今天 23:59:59.999", AutoBackupRules.isDue(at("2026-12-21T23:59:59.999"), now, sh))
        assertTrue("昨天最后一刻，今天刚过零点", AutoBackupRules.isDue(at("2026-12-20T23:59:59.999"), at("2026-12-21T00:00:00.001"), sh))
        assertTrue("记下的时间在明天（手机时间往回调过）", AutoBackupRules.isDue(at("2026-12-22T00:00:00.000"), now, sh))
        assertFalse("就是现在", AutoBackupRules.isDue(now, now, sh))
    }

    // 4.D2：按本地日期，不按 UTC；夏令时那天也按本地日期
    @Test
    fun `isDue follows the local date of the zone, not UTC`() {
        val last = utcAt("2026-12-20T16:30:00Z") // 上海 12-21 00:30，UTC 还是 12-20
        val now = utcAt("2026-12-21T02:00:00Z")
        assertFalse(AutoBackupRules.isDue(last, now, sh))
        assertTrue(AutoBackupRules.isDue(last, now, utc))
        // 纽约：03-07 23:59 本地 → 03-08 00:00 本地
        assertTrue(AutoBackupRules.isDue(utcAt("2026-03-08T04:59:00Z"), utcAt("2026-03-08T05:00:00Z"), ny))
    }

    // 4.D3：分区性质：只有落在今天 [00:00, 明天 00:00) 里才不用备份
    @Test
    fun `isDue is false exactly when last falls inside today`() = runBlocking<Unit> {
        val zones = listOf("Asia/Shanghai", "UTC", "America/New_York", "Pacific/Kiritimati", "Pacific/Pago_Pago").map(ZoneId::of)
        checkAll(
            PropTestConfig(seed = seed, iterations = 2000),
            Arb.long(0L..4_102_444_800_000L),
            Arb.element(zones),
            Arb.long(-100_000_000_000L..100_000_000_000L),
        ) { now, zone, d ->
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val s0 = today.atStartOfDay(zone).toInstant().toEpochMilli()
            val s1 = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val last = now + d
            assertEquals("now=$now zone=$zone last=$last", !(last >= s0 && last < s1), AutoBackupRules.isDue(last, now, zone))
            assertFalse(AutoBackupRules.isDue(now, now, zone))
            assertTrue(AutoBackupRules.isDue(null, now, zone))
        }
    }

    // ---------- fileName / parseDate ----------

    // 4.F1
    @Test
    fun `fileName pads month and day`() {
        assertEquals("tally-auto-2026-01-05.json", AutoBackupRules.fileName(LocalDate.of(2026, 1, 5)))
        assertEquals("tally-auto-2026-12-21.json", AutoBackupRules.fileName(LocalDate.of(2026, 12, 21)))
    }

    // 补充：手机语言用本地数字（波斯语、阿拉伯语）时，文件名照样是 ASCII 数字
    @Test
    fun `fileName uses ASCII digits whatever the phone language`() {
        val old = java.util.Locale.getDefault()
        try {
            for (tag in listOf("fa-IR", "ar-EG", "hi-IN-u-nu-deva")) {
                java.util.Locale.setDefault(java.util.Locale.forLanguageTag(tag))
                val name = AutoBackupRules.fileName(LocalDate.of(2026, 12, 21))
                assertEquals(tag, "tally-auto-2026-12-21.json", name)
                assertEquals(tag, LocalDate.of(2026, 12, 21), AutoBackupRules.parseDate(name))
            }
        } finally {
            java.util.Locale.setDefault(old)
        }
    }

    // 4.F2 (i)：日期 → 文件名 → 日期
    @Test
    fun `parseDate of fileName gives the date back`() = runBlocking<Unit> {
        val min = LocalDate.of(1000, 1, 1).toEpochDay()
        val max = LocalDate.of(9999, 12, 31).toEpochDay()
        checkAll(PropTestConfig(seed = seed, iterations = 2000), Arb.long(min..max)) { day ->
            val d = LocalDate.ofEpochDay(day)
            assertEquals(d, AutoBackupRules.parseDate(AutoBackupRules.fileName(d)))
        }
    }

    // 4.F2 (ii)：认得出的名字一定能原样写回去；认不认得只看是不是真日期（年 ≥ 1000）
    @Test
    fun `accepted names round-trip and acceptance means a real date`() = runBlocking<Unit> {
        checkAll(PropTestConfig(seed = seed, iterations = 2000), Arb.int(0..9999), Arb.int(0..13), Arb.int(0..32)) { y, m, d ->
            val name = "tally-auto-%04d-%02d-%02d.json".format(y, m, d)
            val valid = y >= 1000 && runCatching { LocalDate.of(y, m, d) }.isSuccess
            val parsed = AutoBackupRules.parseDate(name)
            assertEquals(name, valid, parsed != null)
            if (parsed != null) assertEquals(name, AutoBackupRules.fileName(parsed))
        }
    }

    // 4.F3：不认的名字
    @Test
    fun `parseDate rejects anything but the strict form`() {
        val rejected = listOf(
            "tally-auto-2026-02-30.json",
            "tally-auto-2026-02-29.json",
            "tally-auto-2026-13-01.json",
            "tally-auto-2026-00-10.json",
            "tally-auto-2026-12-21 (1).json",
            "TALLY-AUTO-2026-12-21.json",
            "tally-auto-2026-12-21.JSON",
            "tally-auto-2026-12-21.json.bak",
            " tally-auto-2026-12-21.json",
            "tally-backup-2026-12-21.json",
            "tally-auto-26-12-21.json",
            "tally-auto-2026-1-5.json",
            "tally-auto-２０２６-12-21.json",
            "",
        )
        for (n in rejected) assertNull(n, AutoBackupRules.parseDate(n))
        assertEquals(LocalDate.of(2028, 2, 29), AutoBackupRules.parseDate("tally-auto-2028-02-29.json"))
    }

    // ---------- toDelete ----------

    private fun days(from: LocalDate, count: Int) = (0 until count).map { AutoBackupRules.fileName(from.plusDays(it.toLong())) }

    // 4.C1：例子
    @Test
    fun `toDelete keeps the seven newest and ignores other files`() {
        val jw = auto("2026-12-21")
        assertEquals(emptySet<String>(), AutoBackupRules.toDelete(emptyList(), jw))
        assertEquals(emptySet<String>(), AutoBackupRules.toDelete(days(LocalDate.of(2026, 12, 15), 7), jw))
        assertEquals(setOf(auto("2026-12-14")), AutoBackupRules.toDelete(days(LocalDate.of(2026, 12, 14), 8), jw))

        val others = listOf("tally-backup-2026-12-01.json", "我的账.json", "tally-auto-2026-11-01 (1).json")
        val names = days(LocalDate.of(2026, 12, 2), 20) + others
        val expected = days(LocalDate.of(2026, 12, 2), 13).toSet()
        val result = AutoBackupRules.toDelete(names, jw)
        assertEquals(expected, result)
        for (o in others) assertFalse(o, o in result)
    }

    // 4.C2：刚写的那份永远留，算在 7 份里（F21-9）
    @Test
    fun `just written file is kept even when later dates exist`() {
        val jw = auto("2026-12-21")
        val names = days(LocalDate.of(2026, 12, 22), 7) + jw
        assertEquals(setOf(auto("2026-12-22")), AutoBackupRules.toDelete(names, jw))
    }

    private val nonMatching = listOf(
        "tally-backup-2026-12-01.json", "tally-auto-2026-12-01 (1).json", "TALLY-AUTO-2026-12-01.json",
        "tally-auto-2026-12-01.json.bak", "tally-auto-2026-02-30.json", "我的备份.json",
    )

    private val namesCase = arbitrary { rs ->
        val r = rs.random
        val minDay = LocalDate.of(2020, 1, 1).toEpochDay()
        val maxDay = LocalDate.of(2030, 12, 31).toEpochDay()
        val autos = (0 until r.nextInt(0, 41)).map { AutoBackupRules.fileName(LocalDate.ofEpochDay(r.nextLong(minDay, maxDay + 1))) }.toSet()
        val junk = (0 until r.nextInt(0, 11)).map {
            if (r.nextBoolean()) nonMatching[r.nextInt(nonMatching.size)]
            else (0 until r.nextInt(0, 15)).map { ('!'.code + r.nextInt(0, 90)).toChar() }.joinToString("")
        }
        val jw = if (autos.isNotEmpty() && r.nextDouble() < 0.8) autos.elementAt(r.nextInt(autos.size)) else {
            var n: String
            do n = AutoBackupRules.fileName(LocalDate.ofEpochDay(r.nextLong(minDay, maxDay + 1))) while (n in autos)
            n
        }
        (autos + junk).toList().shuffled(r) to jw
    }

    // 4.C3：不变量（只删认得的、不删刚写的、留 min(7, n) 份且留的都比删的新、再跑一次不删、跟顺序无关）
    @Test
    fun `toDelete invariants over generated folders`() = runBlocking<Unit> {
        checkAll(PropTestConfig(seed = seed, iterations = 1000), namesCase) { (names, jw) ->
            val result = AutoBackupRules.toDelete(names, jw)
            val matching = names.filter { AutoBackupRules.parseDate(it) != null }.toSet()
            val msg = "names=$names jw=$jw result=$result"
            assertTrue(msg, matching.containsAll(result))
            assertFalse(msg, jw in result)
            val kept = matching - result
            assertEquals(msg, minOf(7, matching.size), kept.size)
            if (jw in names) assertTrue(msg, jw in kept)
            val deletedDates = result.map { AutoBackupRules.parseDate(it)!! }
            for (k in kept - jw) {
                val kd = AutoBackupRules.parseDate(k)!!
                for (dd in deletedDates) assertTrue(msg, kd >= dd)
            }
            assertEquals(msg, emptySet<String>(), AutoBackupRules.toDelete(names - result, jw))
            assertEquals(msg, result, AutoBackupRules.toDelete(names.shuffled(Random(seed)), jw))
        }
    }

    // ---------- AutoBackupFailure ----------

    // 4.R1：原因原文（PRD F21-11、效果图）。No law: fixed text table.
    @Test
    fun `failure texts are exact`() {
        assertEquals("找不到这个文件夹或没有权限了，请换个文件夹", AutoBackupFailure.Folder.text)
        assertEquals("写不进这个文件夹（可能空间不够），下次打开 App 会再试", AutoBackupFailure.Write.text)
        assertEquals("账本「旅行」读不出来，没有写出备份", AutoBackupFailure.Ledger("旅行").text)
        assertEquals("账本「A「B」」读不出来，没有写出备份", AutoBackupFailure.Ledger("A「B」").text)
    }

    // ---------- AutoBackupError encode/decode ----------

    private val nameCodepoints = Arb.choice(
        Codepoint.printableAscii(),
        Arb.int(0x4E00..0x9FFF).map { Codepoint(it) },
        Arb.int(0x1F600..0x1F64F).map { Codepoint(it) },
    )
    private val ledgerName = Arb.choice(
        Arb.string(0..30, nameCodepoints),
        Arb.element("|", ":", "\n", "\\", "", "1700000000000|folder", "ledger:x"),
    )
    private val reason: Arb<AutoBackupFailure> = Arb.choice(
        Arb.constant(AutoBackupFailure.Folder),
        Arb.constant(AutoBackupFailure.Write),
        ledgerName.map { AutoBackupFailure.Ledger(it) },
    )

    // 4.E1：存进去再读出来不变
    @Test
    fun `encode then decode gives the same error`() = runBlocking<Unit> {
        checkAll(PropTestConfig(seed = seed, iterations = 2000), Arb.long(), reason) { t, r ->
            assertEquals(AutoBackupError(t, r), AutoBackupError.decode(AutoBackupError.encode(t, r)))
        }
        for (t in listOf(Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L)) {
            assertEquals(AutoBackupError(t, AutoBackupFailure.Folder), AutoBackupError.decode(AutoBackupError.encode(t, AutoBackupFailure.Folder)))
        }
    }

    // 4.E2：读不懂的一律当“写不进去”，从不抛异常
    @Test
    fun `garbage decodes as the generic write failure`() {
        assertNull(AutoBackupError.decode(null))
        val table = listOf(
            "" to null, "abc" to null, "123" to 123L, "123|" to 123L, "|folder" to null,
            "123|unknown" to 123L, "x|folder" to null, "9999999999999999999999|folder" to null,
        )
        for ((s, t) in table) {
            assertEquals(s, AutoBackupError(t, AutoBackupFailure.Write), AutoBackupError.decode(s))
        }
        // 不规范的数字（前导 +、前导 0）不算有效编码
        assertEquals(AutoBackupFailure.Write, AutoBackupError.decode("+5|folder")!!.reason)
        assertEquals(AutoBackupFailure.Write, AutoBackupError.decode("05|folder")!!.reason)
    }

    @Test
    fun `random strings that are not valid encodings decode as write failure`() = runBlocking<Unit> {
        checkAll(PropTestConfig(seed = seed, iterations = 1000), Arb.string(0..40)) { s ->
            val d = AutoBackupError.decode(s)
            assertNotNull(d)
            val valid = d!!.at != null && AutoBackupError.encode(d.at!!, d.reason) == s
            if (!valid) assertEquals(s, AutoBackupFailure.Write, d.reason)
        }
        // 刻意构造的近似编码
        checkAll(PropTestConfig(seed = seed, iterations = 500), Arb.long(), Arb.boolean(), Arb.string(0..10)) { t, plus, tail ->
            val s = (if (plus) "+$t" else "0$t") + "|folder" + tail
            val d = AutoBackupError.decode(s)!!
            if (d.at == null || AutoBackupError.encode(d.at!!, d.reason) != s) assertEquals(s, AutoBackupFailure.Write, d.reason)
        }
    }

    // ---------- statusLine ----------

    // 4.S1
    @Test
    fun `status line for successes`() {
        val now = at("2026-12-21T10:00")
        fun line(last: Long?) = AutoBackupRules.statusLine(last, null, now, sh)
        assertEquals("上次自动备份：今天", line(at("2026-12-21T00:01")))
        assertEquals("上次自动备份：1 天前（12月20日）", line(at("2026-12-20T23:59")))
        assertEquals("上次自动备份：3 天前（12月18日）", line(at("2026-12-18T12:00")))
        assertEquals("上次自动备份：356 天前（2025年12月30日）", line(at("2025-12-30T12:00")))
        assertEquals("上次自动备份：今天", line(at("2026-12-25T12:00")))
        assertNull(line(null))
    }

    // 4.E3：比上次成功更新的失败，显示失败那一行
    @Test
    fun `newer failure wins over an older success`() {
        val now = at("2026-12-21T10:00")
        assertEquals(
            "上次自动备份失败（12月21日）：找不到这个文件夹或没有权限了，请换个文件夹",
            AutoBackupRules.statusLine(at("2026-12-18T12:00"), AutoBackupError(at("2026-12-21T09:00"), AutoBackupFailure.Folder), now, sh),
        )
        assertEquals(
            "上次自动备份失败（2025年12月30日）：账本「旅行」读不出来，没有写出备份",
            AutoBackupRules.statusLine(null, AutoBackupError(at("2025-12-30T12:00"), AutoBackupFailure.Ledger("旅行")), now, sh),
        )
    }

    // 补充：失败比成功还早（正常不会出现，成功会清掉失败）→ 显示成功那一行；失败没有可读的时间 → 不写日期
    @Test
    fun `older failure yields to success and an undated failure shows no date`() {
        val now = at("2026-12-21T10:00")
        assertEquals(
            "上次自动备份：今天",
            AutoBackupRules.statusLine(at("2026-12-21T09:00"), AutoBackupError(at("2026-12-20T09:00"), AutoBackupFailure.Write), now, sh),
        )
        assertEquals(
            "上次自动备份失败：写不进这个文件夹（可能空间不够），下次打开 App 会再试",
            AutoBackupRules.statusLine(null, AutoBackupError(null, AutoBackupFailure.Write), now, sh),
        )
    }
}
