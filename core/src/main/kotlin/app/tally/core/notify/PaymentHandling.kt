package app.tally.core.notify

import app.tally.core.entry.EntryType

/** 认出一笔付款后怎么处理。 */
enum class Handling { AUTO_ENTER, PENDING }

object PaymentHandling {
    /** 直接入账只给：支出、有商户名、商户受信任、看起来没记过（PRD F10-3、F10-12）。 */
    fun decide(type: EntryType, merchant: String, trusted: Boolean, possibleDuplicate: Boolean): Handling =
        if (type == EntryType.EXPENSE && merchant.isNotEmpty() && trusted && !possibleDuplicate) {
            Handling.AUTO_ENTER
        } else {
            Handling.PENDING
        }
}
