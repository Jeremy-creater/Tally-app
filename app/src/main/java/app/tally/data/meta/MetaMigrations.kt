package app.tally.data.meta

import androidx.room.migration.Migration

/** meta.db 的升级脚本。结构每变一次加一条，并在 MetaDatabaseTest 的升级测试里加一个版本。 */
object MetaMigrations {
    val ALL: Array<Migration> = emptyArray()
}
