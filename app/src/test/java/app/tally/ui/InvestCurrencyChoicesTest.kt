package app.tally.ui

import app.tally.core.invest.InvestCurrency
import app.tally.ui.ledger.BASE_CURRENCIES
import org.junit.Assert.assertEquals
import org.junit.Test

/** M7-1.03: the base-currency choices on the new-ledger page and the investment currency list must not drift apart. */
class InvestCurrencyChoicesTest {

    @Test
    fun `M7-1_03 app base-currency choices equal the invest currency list`() {
        assertEquals(InvestCurrency.entries.map { it.code }, BASE_CURRENCIES.map { it.first })
    }
}
