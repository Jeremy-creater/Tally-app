package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerList
import app.tally.core.ledger.LedgerSlot
import app.tally.core.ledger.LedgerType
import app.tally.data.meta.LedgerCreateResult
import app.tally.ui.AppContainer
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 随机的账本操作序列（M6-6.17，基于模型）：每一步之后磁盘上的库文件和登记表一致、当前账本在登记表里，
 * 且和用 core 规则（[LedgerList]）算出的参照模型一致；重启不改变当前账本。假数据、真文件。
 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class LedgerHubModelTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private data class Op(val kind: Int, val id: Long, val to: Int)

    private val ops = Arb.list(Arb.bind(Arb.int(0..5), Arb.long(1L..9L), Arb.int(-1..5)) { k, id, to -> Op(k, id, to) }, 1..12)

    /** 参照模型：账本顺序、当前账本、下一个 id（不复用）。 */
    private class Model {
        var list: LedgerList = LedgerList.of(listOf(LedgerSlot(1, 0)))
        var current = 1L
        var next = 2L
        var names = 0
    }

    @Test
    fun `M6-6_17 random hub operation sequences keep disk and registry in agreement`() = runBlocking<Unit> {
        checkAll(PropTestConfig(iterations = 12), ops) { seq ->
            files.cleanUp()
            var c: AppContainer = files.start()
            val model = Model()
            for ((step, op) in seq.withIndex()) {
                val where = "step $step $op of $seq"
                when (op.kind) {
                    0, 1 -> {
                        val type = if (op.kind == 0) LedgerType.CASHBOOK else LedgerType.INVESTMENT
                        val result = c.hub.create(type, "账本${model.names++}")
                        assertEquals(where, LedgerCreateResult.Created(model.next), result)
                        model.list = model.list.append(model.next++)
                    }
                    2 -> {
                        val expected = model.list.delete(op.id)
                        if (expected is LedgerDeleteResult.Deleted) model.current = model.list.afterDelete(model.current, op.id)
                        val actual = c.hub.delete(op.id)
                        assertEquals(where, expected, actual)
                        if (expected is LedgerDeleteResult.Deleted) model.list = expected.list
                    }
                    3 -> {
                        val known = op.id in model.list.ids
                        val actual = c.hub.switchTo(op.id)
                        assertEquals(where, if (known) LedgerSwitchResult.Switched else LedgerSwitchResult.NotFound, actual)
                        if (known) model.current = op.id
                    }
                    4 -> {
                        val known = op.id in model.list.ids
                        assertEquals(where, known, requireNotNull(c.hub.registry).move(op.id, op.to))
                        if (known) model.list = model.list.move(op.id, op.to)
                    }
                    5 -> {
                        files.stop(c)
                        c = files.start()
                    }
                }
                assertEquals(where, model.list.ids, c.hub.ledgers().map { it.id })
                assertEquals(where, model.current, c.hub.current.value.id)
                assertEquals(where, model.current, requireNotNull(c.hub.registry).lastUsed())
                assertTrue(where, c.hub.current.value.id in c.hub.ledgers().map { it.id })
                assertEquals(where, model.list.ids, files.ledgerIds())
                assertEquals(where, model.list.ids.toSet(), files.fileIds())
            }
            files.stop(c)
        }
    }
}
