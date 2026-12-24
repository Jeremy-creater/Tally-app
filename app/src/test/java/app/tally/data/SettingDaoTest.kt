package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.pair
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** 键值设置：读到的是最后一次写入的值，每个键只有一行。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class SettingDaoTest {

    // W3-12 (example)
    @Test
    fun `overwriting a setting keeps one row with the last value`(): Unit = runBlocking {
        val db = inMemoryDb()
        try {
            val dao = db.settingDao()
            dao.put("rate.USD", "7000000")
            dao.put("rate.USD", "7100000")
            assertEquals("7100000", dao.get("rate.USD"))
            assertEquals(1, dao.countKey("rate.USD"))
        } finally {
            db.close()
        }
    }

    // W3-12
    @Test
    fun `get returns the last value put for every key`(): Unit = runBlocking {
        val puts = Arb.list(Arb.pair(Arb.element("rate.USD", "rate.USDT", "x"), Arb.string()), 1..20)
        checkAll(PropTestConfig(iterations = 30), puts) { ops ->
            val db = inMemoryDb()
            try {
                val dao = db.settingDao()
                ops.forEach { (k, v) -> dao.put(k, v) }
                val last = ops.associate { it }
                for ((k, v) in last) {
                    assertEquals("value of $k after $ops", v, dao.get(k))
                    assertEquals("rows for $k", 1, dao.countKey(k))
                }
                assertNull(dao.get("missing"))
            } finally {
                db.close()
            }
        }
    }
}
