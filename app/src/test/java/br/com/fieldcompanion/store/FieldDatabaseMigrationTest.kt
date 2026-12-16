package br.com.fieldcompanion.store

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Schema 2 → 3 (issue #4) keeps every saved copy and the work list. The test creates a schema 2
 * database with the exact SQL of app/schemas/…/2.json, writes rows, then opens it with Room and
 * [MIGRATION_2_3]: Room itself checks every migrated table against schema 3 when it opens (and
 * would fail on any difference), and the schema 2 rows must still be there. Plain SQLite under
 * Robolectric (the app uses SQLCipher; the SQL is the same).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FieldDatabaseMigrationTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun twoToThreeKeepsTheSavedCopiesAndTheWorkList() {
        createVersion(2) { db ->
            db.execSQL("INSERT INTO sites (id, name, area, synced_at) VALUES (1, 'HQ', 'Comms room', 1000)")
            db.execSQL(
                "INSERT INTO devices (id, site_id, name, role_id, role_slug, role_name, rack_id, position, u_height, face, primary_ip, asset_tag) " +
                    "VALUES (100, 1, 'SW-CORE-01', 2, 'switch', 'Switch', 11, 36, 1, 'FRONT', '10.20.1.2', 'PAT-004513')",
            )
            db.execSQL("INSERT INTO racks (id, site_id, name, u_height) VALUES (11, 1, 'Core Rack 01', 42)")
            db.execSQL("INSERT INTO device_ips (device_id, ip, site_id) VALUES (100, '192.0.2.2', 1)")
            db.execSQL(
                "INSERT INTO work_items (device_id, sort_order, checked, device_name, site_id, site_name, rack_name, rack_position, u_height) " +
                    "VALUES (100, 0, 1, 'SW-CORE-01', 1, 'HQ', 'Core Rack 01', 36, 1)",
            )
        }
        val room = Room.databaseBuilder(context, FieldDatabase::class.java, DB)
            .addMigrations(MIGRATION_2_3, MIGRATION_3_4).allowMainThreadQueries().build()
        try {
            val db = room.openHelper.writableDatabase // runs the migrations and Room's schema check
            assertEquals(4, db.version)
            db.query("SELECT name, synced_at, full_copy FROM sites").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("HQ", c.getString(0))
                assertEquals(1000L, c.getLong(1))
                assertEquals(0, c.getInt(2)) // an old copy: no connections until the next refresh
            }
            db.query("SELECT name, asset_tag, location_id FROM devices").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("SW-CORE-01", c.getString(0))
                assertEquals("PAT-004513", c.getString(1))
                assertTrue(c.isNull(2))
            }
            fun count(sql: String) = db.query(sql).use { c -> c.moveToFirst(); c.getInt(0) }
            assertEquals(1, count("SELECT COUNT(*) FROM work_items WHERE device_id = 100 AND checked = 1"))
            assertEquals(1, count("SELECT COUNT(*) FROM racks"))
            assertEquals(1, count("SELECT COUNT(*) FROM device_ips"))
            assertEquals(0, count("SELECT COUNT(*) FROM ports"))
        } finally {
            room.close()
            context.deleteDatabase(DB)
        }
    }

    /**
     * Schema 3 → 4 (issue #16) adds where an imported copy came from. Copies saved before it are
     * downloads: they keep their rows and read back without an import origin.
     */
    @Test fun threeToFourKeepsTheCopiesAsDownloads() {
        createVersion(3) { db ->
            db.execSQL("INSERT INTO sites (id, name, area, synced_at, full_copy) VALUES (1, 'HQ', 'Comms room', 1000, 1)")
            db.execSQL(
                "INSERT INTO ports (site_id, kind, id, device_id, name, sort_index) VALUES (1, 'INTERFACE', 1000, 100, 'Gi0/0', 0)",
            )
            db.execSQL(
                "INSERT INTO work_items (device_id, sort_order, checked, device_name, site_id, site_name, rack_name, rack_position, u_height) " +
                    "VALUES (100, 0, 0, 'SW-CORE-01', 1, 'HQ', NULL, NULL, 1)",
            )
        }
        val room = Room.databaseBuilder(context, FieldDatabase::class.java, DB).addMigrations(MIGRATION_3_4).allowMainThreadQueries().build()
        try {
            val db = room.openHelper.writableDatabase // runs the migration and Room's schema check
            assertEquals(4, db.version)
            db.query("SELECT name, synced_at, full_copy, imported_at, exported_by, package_expires_at FROM sites").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("HQ", c.getString(0))
                assertEquals(1000L, c.getLong(1))
                assertEquals(1, c.getInt(2))
                assertTrue(c.isNull(3))
                assertTrue(c.isNull(4))
                assertTrue(c.isNull(5))
            }
            fun count(sql: String) = db.query(sql).use { c -> c.moveToFirst(); c.getInt(0) }
            assertEquals(1, count("SELECT COUNT(*) FROM ports"))
            assertEquals(1, count("SELECT COUNT(*) FROM work_items"))
            val site = runBlocking { room.dao().site(1) }!!
            assertEquals(null, with(Codecs) { site.importOrigin() })
        } finally {
            room.close()
            context.deleteDatabase(DB)
        }
    }

    /** Creates [DB] as Room's schema [version] did, from the exported JSON (tables, indexes, identity). */
    private fun createVersion(version: Int, fill: (SupportSQLiteDatabase) -> Unit) {
        fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        val schema = JSONObject(File("$SCHEMAS/$version.json").readText()).getJSONObject("database")
        val statements = schema.getJSONArray("entities").objects().flatMap { entity ->
            val table = entity.getString("tableName")
            val indices = entity.optJSONArray("indices")?.objects().orEmpty().map { it.getString("createSql") }
            (listOf(entity.getString("createSql")) + indices).map { it.replace(TABLE_NAME, table) }
        } + schema.getJSONArray("setupQueries").let { q -> (0 until q.length()).map { q.getString(it) } }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context).name(DB)
            .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                override fun onCreate(db: SupportSQLiteDatabase) = statements.forEach(db::execSQL)
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        try {
            fill(helper.writableDatabase)
        } finally {
            helper.close()
        }
    }

    private companion object {
        const val DB = "migration-test.db"
        /** Tests run in the module directory. */
        const val SCHEMAS = "schemas/br.com.fieldcompanion.store.FieldDatabase"
        const val TABLE_NAME = "\${TABLE_NAME}"
    }
}
