package app.tally.ui.invest

import androidx.lifecycle.SavedStateHandle
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** F20-24：选中的标的只跟着同一次拍照或选图、同一本账本走。全部假数据。 */
class ScanInboxPickTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val dir: File get() = tmp.root
    private val inbox = ScanInbox(SavedStateHandle())

    private fun recorded() = inbox.request?.let { it.ledgerId to it.securityId }

    @Test
    fun `the picker selection is used only in the ledger it was made in`() {
        inbox.pickStarted(1, 10)
        inbox.pickResult(dir, 1, listOf("content://fake/1"))
        assertEquals(1L to 10L, recorded())

        inbox.pickStarted(1, 10)
        inbox.pickResult(dir, 2, listOf("content://fake/2"))
        assertEquals(2L to null, recorded())
    }

    @Test
    fun `a cancelled picker or camera leaves nothing for a later batch`() {
        inbox.pickStarted(1, 10)
        inbox.pickResult(dir, 1, emptyList())
        inbox.open(dir, 1, listOf("content://fake/1"))
        assertEquals(1L to null, recorded())

        inbox.newPhoto(dir, 1, 10)
        inbox.photoResult(dir, false)
        inbox.newPhoto(dir, 1, null)
        inbox.photoResult(dir, true)
        assertEquals(1L to null, recorded())
    }
}
