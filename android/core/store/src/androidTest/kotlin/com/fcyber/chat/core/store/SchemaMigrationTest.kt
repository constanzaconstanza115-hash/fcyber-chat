package com.fcyber.chat.core.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression test for a real bug found 2026-11-09: adding `nickname` to `contacts` broke every
 * existing install with "no such column: nickname", because [ChatDatabase] passed `Schema.VERSION`
 * as BOTH the current version and the minimum-supported version -- net.zetetic's
 * `SQLiteOpenHelper` treats "below minimum supported" as "wipe and recreate", not "upgrade", so
 * `onUpgrade`/`Schema.migrate` never ran and every older database looked unsupported. This
 * builds a database with the pre-nickname `contacts` shape directly (bypassing `Schema.create`,
 * which already has the column), opens it through the real [ChatDatabase], and asserts the
 * column gets added AND the existing row survives -- a wipe would also "fix" the missing column
 * but would silently destroy the owner's real identity and contacts, which is the actual harm.
 */
@RunWith(AndroidJUnit4::class)
class SchemaMigrationTest {
    private val dbName = "schema_migration_test.db"
    private val password = "fixed-test-password".toByteArray()

    @Before
    fun cleanStart() {
        // Normally only ChatDatabase's companion object does this; here the test opens a plain
        // SQLiteOpenHelper BEFORE any ChatDatabase exists, so it must load the native lib itself.
        System.loadLibrary("sqlcipher")
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun `upgrading from a pre-nickname database adds the column without wiping existing rows`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbPath = context.getDatabasePath(dbName).absolutePath

        // A database exactly as Schema.create would have produced it BEFORE the nickname column existed.
        val oldHelper = object : SQLiteOpenHelper(context, dbPath, password, null, 1, 1, null, null, false) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE contacts (
                        uuid TEXT PRIMARY KEY,
                        alias TEXT,
                        pinned_ik BLOB,
                        pinned_pqik BLOB,
                        last_iat INTEGER,
                        is_contact INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
        }
        oldHelper.writableDatabase.use { db ->
            db.execSQL("INSERT INTO contacts (uuid, alias, is_contact) VALUES ('peer-x', 'Old Alias', 1)")
        }

        // The real path a reinstalled/updated app takes -- must migrate, never wipe.
        val migratedDb = ChatDatabase(context, dbPath, password).writableDatabase
        val contact = ContactStore(migratedDb).get("peer-x")
        assertEquals("Old Alias", contact?.alias)
        assertNull("a migrated-in column must start null, not wipe the row", contact?.nickname)

        ContactStore(migratedDb).setNickname("peer-x", "Trabajo")
        assertEquals("Trabajo", ContactStore(migratedDb).get("peer-x")?.nickname)
        migratedDb.close()
    }
}
