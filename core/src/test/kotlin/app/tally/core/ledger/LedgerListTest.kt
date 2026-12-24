package app.tally.core.ledger

import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerListTest {
    private fun listOfIds(vararg ids: Long) = LedgerList.of(ids.mapIndexed { i, id -> LedgerSlot(id, i) })
    private fun LedgerList.pairs() = slots.map { it.id to it.sortOrder }

    @Test
    fun `M6-1_08 create appends with the next contiguous sort order`() {
        val list = LedgerList.of(listOf(LedgerSlot(1, 0), LedgerSlot(2, 1))).append(5)
        assertEquals(listOf(1L to 0, 2L to 1, 5L to 2), list.pairs())
        assertEquals(listOf(1L, 2L, 5L), list.ids)
    }

    @Test
    fun `M6-1_08 appending an id already in the list is refused`() {
        assertThrows(IllegalArgumentException::class.java) { listOfIds(1, 2).append(2) }
    }

    @Test
    fun `M6-1_09 non-contiguous stored orders are normalised without changing relative order`() {
        val list = LedgerList.of(listOf(LedgerSlot(3, 7), LedgerSlot(1, 2), LedgerSlot(9, 2), LedgerSlot(4, -1)))
        assertEquals(listOf(4L to 0, 1L to 1, 9L to 2, 3L to 3), list.pairs())
    }

    @Test
    fun `M6-1_09 an empty list or repeated ids cannot be built`() {
        assertThrows(IllegalArgumentException::class.java) { LedgerList.of(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { LedgerList.of(listOf(LedgerSlot(1, 0), LedgerSlot(1, 1))) }
    }

    @Test
    fun `M6-1_10 move puts the ledger at the target index, others keep relative order`() {
        val base = listOfIds(1, 2, 3, 4)
        assertEquals(listOf(3L, 1L, 2L, 4L), base.move(3, 0).ids)
        assertEquals(listOf(2L, 3L, 4L, 1L), base.move(1, 3).ids)
        assertEquals(listOf(1L, 2L, 3L, 4L), base.move(2, 1).ids)
        // 超出范围的位置夹到两端
        assertEquals(listOf(1L, 3L, 4L, 2L), base.move(2, 9).ids)
        assertEquals(listOf(3L, 1L, 2L, 4L), base.move(3, -1).ids)
        for (moved in listOf(base.move(3, 0), base.move(1, 3), base.move(2, 1), base.move(2, 9))) {
            assertEquals(listOf(0, 1, 2, 3), moved.slots.map { it.sortOrder })
        }
        assertThrows(IllegalArgumentException::class.java) { base.move(99, 0) }
    }

    @Test
    fun `M6-1_11 the only ledger cannot be deleted`() {
        val one = listOfIds(1)
        assertFalse(one.canDelete(1))
        assertEquals(LedgerDeleteResult.LastLedger, one.delete(1))
        assertEquals(listOf(1L to 0), one.pairs())

        val two = listOfIds(1, 2)
        assertTrue(two.canDelete(1))
        assertFalse(two.canDelete(7))
        val deleted = two.delete(1)
        assertTrue("expected Deleted, got $deleted", deleted is LedgerDeleteResult.Deleted)
        assertEquals(listOf(2L to 0), (deleted as LedgerDeleteResult.Deleted).list.pairs())
        assertEquals(LedgerDeleteResult.NotFound, two.delete(7))
        assertEquals(listOf(1L to 0, 2L to 1), two.pairs())
    }

    @Test
    fun `M6-1_12 afterDelete picks the next one, or the previous when it was last`() {
        val abc = listOfIds(1, 2, 3)
        val cases = listOf(
            Triple(2L, 2L, 3L),
            Triple(3L, 3L, 2L),
            Triple(1L, 1L, 2L),
            Triple(1L, 3L, 1L),
            Triple(3L, 1L, 3L),
        )
        for ((current, deleted, expected) in cases) {
            assertEquals("current=$current deleted=$deleted", expected, abc.afterDelete(current, deleted))
        }
        val moved = listOfIds(1, 5).move(5, 0)
        assertEquals(listOf(5L, 1L), moved.ids)
        assertEquals(1L, moved.afterDelete(5, 5))
    }

    @Test
    fun `M6-1_12 afterDelete refuses a ledger that cannot be deleted or an unknown current`() {
        assertThrows(IllegalArgumentException::class.java) { listOfIds(1).afterDelete(1, 1) }
        assertThrows(IllegalArgumentException::class.java) { listOfIds(1, 2).afterDelete(1, 7) }
        assertThrows(IllegalArgumentException::class.java) { listOfIds(1, 2).afterDelete(7, 1) }
    }

    @Test
    fun `M6-1_13 startup choice is last used if still present, else first by sort order`() {
        val list = listOfIds(3, 1, 2)
        assertEquals(2L, list.startup(2))
        assertEquals(3L, list.startup(7))
        assertEquals(3L, list.startup(null))
    }

    private sealed interface Op {
        data object Create : Op
        data class Delete(val pick: Int, val unknown: Boolean) : Op
        data class Move(val pick: Int, val index: Int) : Op
    }

    @Test
    fun `M6-1_14 random operation sequences keep every list invariant`(): Unit = runBlocking {
        val op: Arb<Op> = Arb.choice(
            Arb.int(0..0).map { Op.Create },
            Arb.bind(Arb.int(0..1000), Arb.boolean()) { p, u -> Op.Delete(p, u) },
            Arb.bind(Arb.int(0..1000), Arb.int(0..1000)) { p, i -> Op.Move(p, i) },
        )
        checkAll(Arb.list(op, 0..40)) { ops ->
            var list = listOfIds(1)
            val model = mutableListOf(1L)
            var nextId = 2L
            var current = 1L
            for (o in ops) {
                when (o) {
                    Op.Create -> {
                        list = list.append(nextId)
                        model += nextId
                        nextId++
                    }
                    is Op.Delete -> {
                        val id = if (o.unknown) 10_000L + o.pick else model[o.pick % model.size]
                        val before = list
                        val r = list.delete(id)
                        when {
                            id !in model -> {
                                assertEquals(LedgerDeleteResult.NotFound, r)
                                assertFalse(before.canDelete(id))
                            }
                            model.size == 1 -> {
                                assertEquals(LedgerDeleteResult.LastLedger, r)
                                assertFalse(before.canDelete(id))
                            }
                            else -> {
                                assertTrue(before.canDelete(id))
                                assertTrue("expected Deleted, got $r", r is LedgerDeleteResult.Deleted)
                                val next = before.afterDelete(current, id)
                                assertNotEquals(id, next)
                                if (id != current) assertEquals(current, next)
                                list = (r as LedgerDeleteResult.Deleted).list
                                model.remove(id)
                                current = next
                            }
                        }
                        if (r !is LedgerDeleteResult.Deleted) assertEquals(before.pairs(), list.pairs())
                    }
                    is Op.Move -> {
                        val id = model[o.pick % model.size]
                        val index = o.index % (model.size + 3) - 1 // -1..n+1
                        list = list.move(id, index)
                        model.remove(id)
                        model.add(index.coerceIn(0, model.size), id)
                    }
                }
                assertEquals("ops=$ops", model, list.ids)
                assertEquals(list.ids.size, list.ids.toSet().size)
                assertEquals((0 until list.ids.size).toList(), list.slots.map { it.sortOrder })
                assertTrue(list.ids.isNotEmpty())
                assertTrue("current $current not in ${list.ids}", current in list.ids)
            }
        }
    }
}
