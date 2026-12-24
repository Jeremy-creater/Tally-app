package app.tally.data

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 提交的结构文件 app/schemas/.../1.json 必须能建库并通过 Room 校验，并且和代码里的实体一致。 */
@RunWith(AndroidJUnit4::class)
class SchemaV1Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "schema-v1-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @After
    fun tearDown() {
        context.deleteDatabase(name)
    }

    // W3-10
    @Test
    fun `committed v1 schema creates and validates`() {
        helper.createDatabase(name, 1).close()
        helper.runMigrationsAndValidate(name, 1, true).close()
    }

    // W3-10 (added): a database built from the committed JSON is accepted by the compiled app
    // (Room refuses to open it if the entities drifted from the committed schema without a version bump).
    @Test
    fun `app opens a database built from the committed v1 schema`(): Unit = runBlocking {
        helper.createDatabase(name, 1).close()
        val db = TallyDatabase.builder(context, name).build()
        try {
            assertEquals(0, db.entryDao().count())
            // 规格变化（M3-3）：应用现在是第 3 版结构（M2-2 时是 2），打开第 1 版的库会升级到 3。
            // 规格变化（M4-1）：账目加了来源列，现在是第 4 版。
            // 规格变化（M5-2）：分类加了图标列，现在是第 5 版。
            // 规格变化（M51-1）：两个默认子分类改名，现在是第 6 版。
            // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
            // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
            assertEquals(TALLY_DB_VERSION, db.openHelper.readableDatabase.version)
        } finally {
            db.close()
        }
    }
}
