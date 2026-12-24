package app.tally.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** F21-2..F21-4：备份页上“上次备份”那一行怎么写、什么时候警示。全部假数据。 */
class BackupFreshnessTest {
    private val sh = ZoneId.of("Asia/Shanghai")
    private val utc = ZoneId.of("UTC")

    private fun at(text: String, zone: ZoneId = sh): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun describe(last: String?, now: String, zone: ZoneId = sh) =
        BackupFreshness.describe(last?.let { at(it, zone) }, at(now, zone), zone)

    // F21-2：从没备份过
    @Test
    fun `never backed up says so and warns`() {
        val r = BackupFreshness.describe(null, at("2026-12-21T09:00"), sh)
        assertEquals("上次备份：还没备份过", r.text)
        assertTrue(r.warn)
        assertEquals("手机丢了或卸载，账会跟着没", r.hint)
    }

    // F21-2：同一个本地日期都算“今天”，不管差几小时
    @Test
    fun `same local day is today, from midnight to the last minute`() {
        for (last in listOf("2026-12-21T00:00", "2026-12-21T12:00", "2026-12-21T23:59")) {
            val r = describe(last, "2026-12-21T23:59")
            assertEquals(last, "上次备份：今天", r.text)
            assertFalse(last, r.warn)
            assertNull(last, r.hint)
        }
    }

    // F21-2：按本地日期数，不按 24 小时数：昨天 23:00 备份，今天 01:00 看是 1 天前
    @Test
    fun `counts local calendar days, not 24-hour spans`() {
        val r = describe("2026-12-20T23:00", "2026-12-21T01:00")
        assertEquals("上次备份：1 天前（12月20日）", r.text)
        assertFalse(r.warn)
    }

    // F21-2：同样差不到 24 小时，但不跨午夜的是今天
    @Test
    fun `less than 24 hours but same day is still today`() {
        assertEquals("上次备份：今天", describe("2026-12-21T00:30", "2026-12-21T23:30").text)
    }

    // F21-2：天数在时区之间要按手机的时区算
    @Test
    fun `the zone decides which day the backup belongs to`() {
        // 同一瞬间：UTC 的 12-20 16:30 = 上海的 12-21 00:30
        val last = at("2026-12-20T16:30", utc)
        val now = at("2026-12-21T01:00", sh)
        assertEquals("上次备份：今天", BackupFreshness.describe(last, now, sh).text)
        // 在 UTC 手机上看同一对时间：last 是 12-20，now（上海 01:00 = UTC 前一天 17:00）是 12-20，也是今天
        assertEquals("上次备份：今天", BackupFreshness.describe(last, now, utc).text)
    }

    // F21-3：满 7 天（含）才警示，6 天不警示
    @Test
    fun `warns from the seventh day, not before`() {
        val six = describe("2026-12-15T09:00", "2026-12-21T09:00")
        assertEquals("上次备份：6 天前（12月15日）", six.text)
        assertFalse(six.warn)
        assertNull(six.hint)

        val seven = describe("2026-12-14T09:00", "2026-12-21T09:00")
        assertEquals("上次备份：7 天前（12月14日）", seven.text)
        assertTrue(seven.warn)
        assertEquals("手机丢了或卸载，账会跟着没", seven.hint)
    }

    // F21-3：按日历日，7 天前的 23:59 到 7 天后的 00:00 也是 7 天
    @Test
    fun `seven calendar days apart is seven even if under seven times 24 hours`() {
        val r = describe("2026-12-14T23:59", "2026-12-21T00:01")
        assertEquals("上次备份：7 天前（12月14日）", r.text)
        assertTrue(r.warn)
    }

    // F21-2：不是今年的带年份
    @Test
    fun `a backup from an earlier year shows the year`() {
        val r = describe("2026-12-30T09:00", "2027-01-02T09:00")
        assertEquals("上次备份：3 天前（2026年12月30日）", r.text)
        assertFalse(r.warn)
    }

    // F21-4：记下的时间比现在还晚（改过系统时间）：按今天，不出现负数天
    @Test
    fun `a time in the future counts as today`() {
        val r = describe("2026-12-25T09:00", "2026-12-21T09:00")
        assertEquals("上次备份：今天", r.text)
        assertFalse(r.warn)
    }

    // F21-3：很久以前也照写
    @Test
    fun `a very old backup shows a large day count and warns`() {
        val r = describe("2025-12-21T09:00", "2026-12-21T09:00")
        assertEquals("上次备份：365 天前（2025年12月21日）", r.text)
        assertTrue(r.warn)
    }
    // F21-6：首页提醒的标题要单独的天数（“已 N 天没备份”）；从没备份过没有天数，今天是 0，时间在将来也按 0
    @Test
    fun `days is null when never backed up and the local day count otherwise`() {
        assertNull(BackupFreshness.describe(null, at("2026-12-21T09:00"), sh).days)
        assertEquals(0L, describe("2026-12-21T00:30", "2026-12-21T23:30").days)
        assertEquals(1L, describe("2026-12-20T23:00", "2026-12-21T01:00").days)
        assertEquals(6L, describe("2026-12-15T09:00", "2026-12-21T09:00").days)
        assertEquals(7L, describe("2026-12-14T23:59", "2026-12-21T00:01").days)
        assertEquals(0L, describe("2026-12-25T09:00", "2026-12-21T09:00").days)
    }
}
