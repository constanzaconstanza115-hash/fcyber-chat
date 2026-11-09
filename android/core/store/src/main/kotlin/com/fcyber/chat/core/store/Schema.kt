package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * SQLCipher schema (PRODUCTION_PLAN.md B.2/A6): identity, sessions, prekeys, contacts/pins,
 * settings. Deliberately NO message tables in this phase -- `TABLES` below is also the input to
 * a static test asserting that.
 */
object Schema {
    const val VERSION = 2

    val TABLES = listOf(
        "own_identity", "identities", "sessions", "prekeys", "signed_prekeys",
        "kyber_prekeys", "kyber_used_triples", "contacts", "consent", "profile",
    )

    /** The raw `CREATE TABLE` statements, exposed (not just executed) so a static test can scan them for a message-text column. */
    val CREATE_STATEMENTS: List<String> = listOf(
        """
        CREATE TABLE own_identity (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            uuid TEXT NOT NULL,
            registration_id INTEGER NOT NULL,
            classical_keypair BLOB NOT NULL,
            pq_seed BLOB NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE identities (
            address TEXT PRIMARY KEY,
            identity_key BLOB NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE sessions (
            address TEXT PRIMARY KEY,
            record BLOB NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE prekeys (
            id INTEGER PRIMARY KEY,
            record BLOB NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE signed_prekeys (
            id INTEGER PRIMARY KEY,
            record BLOB NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE kyber_prekeys (
            id INTEGER PRIMARY KEY,
            record BLOB NOT NULL,
            is_last_resort INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        // Persisted so the last-resort replay check (same key/signed-prekey/base-key triple used
        // twice) survives a process restart -- an in-memory-only check would reset on relaunch.
        """
        CREATE TABLE kyber_used_triples (
            kyber_id INTEGER NOT NULL,
            signed_prekey_id INTEGER NOT NULL,
            base_key_hex TEXT NOT NULL,
            PRIMARY KEY (kyber_id, signed_prekey_id, base_key_hex)
        )
        """.trimIndent(),
        """
        CREATE TABLE contacts (
            uuid TEXT PRIMARY KEY,
            alias TEXT,
            nickname TEXT,
            pinned_ik BLOB,
            pinned_pqik BLOB,
            last_iat INTEGER,
            is_contact INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        // The owner's liability-protection decision (2026-11-08): record which exact wording of
        // the terms the user accepted, and when -- a hash of the text, not the text itself (the
        // text lives in the app/UI, versioned; this is only proof of what was agreed to). No UI
        // reads or writes this yet (built in phase A9); this is just the storage, ready for it.
        """
        CREATE TABLE consent (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            terms_version TEXT NOT NULL,
            terms_hash BLOB NOT NULL,
            accepted_at INTEGER NOT NULL
        )
        """.trimIndent(),
        // The owner's own onboarding choices (A9): alias shown on their QR/My-alias screen, UI
        // language, the disappearing-message TTL (20 or 30 s), and the chosen appearance (dark/
        // light/auto + one of 5 accent colors, added after the owner asked for a light option
        // since "hay persona no le gusta el negro de fondo"). Never the other side's data.
        """
        CREATE TABLE profile (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            own_alias TEXT NOT NULL,
            lang TEXT NOT NULL,
            ttl_seconds INTEGER NOT NULL DEFAULT 30,
            theme_mode TEXT NOT NULL DEFAULT 'auto',
            accent TEXT NOT NULL DEFAULT 'teal'
        )
        """.trimIndent(),
    )

    fun create(db: SQLiteDatabase) {
        // PRAGMA statements must go through query()/rawQuery(), not execSQL() (verified on a real
        // device: execSQL's changed-row-count path rejects them with "unknown error (code 0)").
        db.rawQuery("PRAGMA secure_delete = ON", null).close()
        for (sql in CREATE_STATEMENTS) db.execSQL(sql)
    }

    /**
     * Real migration, not a placeholder: VERSION 1 (every build up to and including the one that
     * first shipped real contacts, 2026-11) had no `nickname` column on `contacts`. An existing
     * phone's database file was created once by [create] and is never recreated, so a query that
     * now mentions `nickname` fails outright on that old file ("no such column: nickname") unless
     * this adds it. Each future schema change gets its own `if (oldVersion < N)` step here, never
     * replacing an earlier one -- a device skipping several versions at once must still apply all
     * of them in order.
     */
    fun migrate(db: SQLiteDatabase, oldVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE contacts ADD COLUMN nickname TEXT")
        }
    }
}
