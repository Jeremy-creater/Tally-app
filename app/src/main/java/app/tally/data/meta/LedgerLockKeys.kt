package app.tally.data.meta

import app.tally.data.dao.SettingDao

/**
 * 投资账本密码在 meta.db setting 表里的键（F22-7）：每本账本三行 `ledgerLock.<id>.enabled|pinHash|lockout`。
 * 账本登记表删账本、整机恢复提交时按这里的规则在同一个事务里删掉它们（见 [LedgerRegistry]）。
 */
object LedgerLockKeys {
    const val PREFIX = "ledgerLock."
    const val ENABLED = "enabled"
    const val PIN_HASH = "pinHash"
    const val LOCKOUT = "lockout"
    private val SUFFIXES = setOf(ENABLED, PIN_HASH, LOCKOUT)

    fun of(id: Long, suffix: String): String = "$PREFIX$id.$suffix"

    /** `ledgerLock.<id>.<三个之一>` 里的 id；别的键（含 id 不是数字的）是 null。 */
    fun idOf(key: String): Long? {
        if (!key.startsWith(PREFIX)) return null
        val rest = key.removePrefix(PREFIX)
        val dot = rest.indexOf('.')
        if (dot <= 0 || rest.substring(dot + 1) !in SUFFIXES) return null
        return rest.substring(0, dot).toLongOrNull()
    }

    /** 删掉 [id] 的三行；不开事务，由调用方包在自己的事务里。 */
    suspend fun deleteFor(dao: SettingDao, id: Long) {
        for (suffix in SUFFIXES) dao.delete(of(id, suffix))
    }

    /** 删掉全部以 `ledgerLock.` 开头的行（连读不懂的也删）；不开事务，由调用方包在自己的事务里。 */
    suspend fun deleteAll(dao: SettingDao) {
        for (row in dao.all()) if (row.key.startsWith(PREFIX)) dao.delete(row.key)
    }
}
