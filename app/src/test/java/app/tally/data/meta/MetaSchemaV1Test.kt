package app.tally.data.meta

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 提交的 meta.db 结构文件 app/schemas/.../MetaDatabase/1.json 必须存在、能建库，并且和代码里的实体一致。 */
@RunWith(AndroidJUnit4::class)
class MetaSchemaV1Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "meta-schema-v1-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), MetaDatabase::class.java)

    @After
    fun tearDown() {
        context.deleteDatabase(name)
    }

    // M6-3.03
    @Test
    fun `M6-3_03 schema v1 is exported with the ledger and setting tables`() {
        val schema = InstrumentationRegistry.getInstrumentation().context.assets
            .open("app.tally.data.meta.MetaDatabase/1.json")
            .use { JSONObject(it.readBytes().toString(Charsets.UTF_8)).getJSONObject("database") }
        assertEquals(1, schema.getInt("version"))
        val entities = schema.getJSONArray("entities")
        val tables = (0 until entities.length()).map { entities.getJSONObject(it).getString("tableName") }.toSet()
        assertEquals(setOf("ledger", "setting"), tables)
    }

    // M6-3.03
    @Test
    fun `M6-3_03 the app opens a meta file built from the committed v1 schema`() {
        helper.createDatabase(name, 1).close()
        helper.runMigrationsAndValidate(name, 1, true).close()
        val db = MetaDatabase.builder(context, name).build()
        try {
            val sqlite = db.openHelper.writableDatabase
            assertEquals(1, sqlite.version)
            // 用提交的结构文件建的库不会触发“首次建库”，所以登记表是空的——种子只在 App 自己建库时写。
            assertTrue(rows(sqlite, "SELECT id FROM ledger").isEmpty())
        } finally {
            db.close()
        }
    }
}
