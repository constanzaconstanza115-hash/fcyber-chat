package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * SQLCipher schema (PRODUCTION_PLAN.md B.2/A6): identity, sessions, prekeys, contacts/pins,
 * settings. No table ever holds an OPENED message or message history. The one exception, owner
 * decision E2 (2026-11-07, "mensajes sin abrir cifrados en el teléfono máximo 1 hora"), is
 * `unopened`: a received message that has not been opened yet, kept (inside this encrypted file,
 * secure_delete on) at most 1 hour and deleted the moment it is opened -- so it survives Android
 * killing the app instead of being lost (audit 2026-11-12). `outbox` holds only already-sealed
 * ciphertext waiting to reach the relay. `SchemaTest` pins both shapes.
 */
object Schema {
    const val VERSION = 13

    val TABLES = listOf(
        "own_identity", "identities", "sessions", "prekeys", "signed_prekeys",
        "kyber_prekeys", "kyber_used_triples", "contacts", "consent", "profile",
        "unopened", "outbox",
        // VERSION 4 (groups, Phase 1 B.7): group metadata + its members. No message content.
        "chat_groups", "group_members",
        // VERSION 5 (member-initiated leave): tombstone of groups the user voluntarily left, so a
        // stale/in-flight roster that still lists them does not resurrect the group. No message content.
        "left_groups",
        // VERSION 6 (owner 2026-11-28): uuids the owner blocked. Incoming messages from a blocked
        // sender are dropped client-side (the server is deliberately kept blind to who-talks-to-whom,
        // so it cannot enforce a block -- the app does). No message content.
        "blocked",
        // VERSION 7 (owner 2026-12-01, "Cambiar mi link"): the owner's own invitation passes and the
        // passes this phone still has to present to people it scanned. Random secrets + times only.
        "invites", "pending_intros",
        // VERSION 8 (owner 2026-12-02): message requests from non-contacts -- uuid, typed name, time.
        "message_requests",
        // VERSION 10 (owner 2026-12-02): per-chat pin/mute/archive flags, and "this contact's security
        // key changed" notices (uuid + the new public key + when). No message content.
        "chat_prefs", "key_changes",
        // VERSION 12 (audit 16, 2026-12-28): our own last sender certificate (public, proof of our uuid).
        "own_cert",
        // VERSION 13 (owner 2026-12-28, "Transferir a teléfono nuevo"): this account's own signed MOVED
        // links (public: old/new uuid + public keys + signatures), the contacts not yet confirmed on the
        // new account, and old uuids of contacts that moved (old -> new). No message content.
        "move_chain", "move_pending", "moved_away",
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
            full_name TEXT,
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
    ) + V3_STATEMENTS + V4_STATEMENTS + V5_STATEMENTS + V6_STATEMENTS + V7_STATEMENTS + V8_STATEMENTS + V10_STATEMENTS + V12_STATEMENTS + V13_STATEMENTS

    /** Added in VERSION 3 (audit 2026-11-12); shared by [create] and [migrate] so both produce the same shape. */
    private val V3_STATEMENTS: List<String>
        get() = listOf(
            """
            CREATE TABLE unopened (
                mid TEXT PRIMARY KEY,
                peer TEXT NOT NULL,
                kind TEXT NOT NULL,
                payload BLOB NOT NULL,
                quote_payload BLOB,
                queued_at INTEGER NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE outbox (
                wire_mid BLOB PRIMARY KEY,
                to_inbox BLOB NOT NULL,
                sealed BLOB NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )

    /**
     * Added in VERSION 4 (groups, Phase 1 B.7). `chat_groups` holds a group's metadata and the
     * admin's hybrid signature over its roster; `group_members` holds that roster (uuid + the epoch
     * each member joined at). No message content ever lives here -- member identity KEYS are not
     * duplicated, they are looked up by uuid in `identities`/`contacts`. `group_id` is the 16-byte
     * id stored as lower-case hex TEXT (a TEXT primary key binds reliably on this SQLCipher build,
     * unlike a bound BLOB arg -- see the SqlStores note). The raw 16 bytes are what the admin signs.
     */
    private val V4_STATEMENTS: List<String>
        get() = listOf(
            """
            CREATE TABLE chat_groups (
                group_id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                created_by TEXT NOT NULL,
                admin_uuid TEXT NOT NULL,
                epoch INTEGER NOT NULL,
                admin_sig_c BLOB NOT NULL,
                admin_sig_pq BLOB NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE group_members (
                group_id TEXT NOT NULL,
                uuid TEXT NOT NULL,
                joined_epoch INTEGER NOT NULL,
                PRIMARY KEY (group_id, uuid)
            )
            """.trimIndent(),
        )

    /**
     * Added in VERSION 5 (member-initiated leave). When a non-admin voluntarily leaves a group it
     * cannot edit the admin-signed roster itself, so it deletes the group locally and records the
     * leave here. This tombstone stops a stale or in-flight roster (one the admin sent before it
     * processed the leave) from resurrecting the group: while a row exists, a roster that still lists
     * the user is ignored. The row is cleared once the admin's newer roster (at [left_epoch] or later)
     * drops the user, so a deliberate later re-add by the admin is still accepted. No message content.
     */
    private val V5_STATEMENTS: List<String>
        get() = listOf(
            """
            CREATE TABLE left_groups (
                group_id TEXT PRIMARY KEY,
                left_epoch INTEGER NOT NULL,
                left_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )

    /**
     * Added in VERSION 6 (owner 2026-11-28): the owner's blocklist. Just the blocked uuid and when
     * it was blocked -- the receive path drops any delivery whose sender is in here. No message content.
     */
    private val V6_STATEMENTS: List<String>
        get() = listOf(
            """
            CREATE TABLE blocked (
                uuid TEXT PRIMARY KEY,
                blocked_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )

    /**
     * Added in VERSION 7 (owner 2026-12-01, "Cambiar mi link"). The relay is kept blind to who talks
     * to whom, so it cannot decide who may contact you -- the phone does. Every invite link/QR now
     * carries a random 32-byte pass (`cs`, WIRE_SPEC W8). A stranger is accepted only if their first
     * record (the contact intro) presents a pass from `invites` that is not revoked, not expired and,
     * when single-use, not used yet. "Cambiar mi link" revokes them all. `pending_intros` is the other
     * side: the pass this phone must present to someone it just scanned, kept until that intro is
     * safely queued (survives an app restart). No message content in either table.
     */
    private val V7_STATEMENTS: List<String>
        get() = listOf(
            """
            CREATE TABLE invites (
                secret BLOB PRIMARY KEY,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                single_use INTEGER NOT NULL,
                used_at INTEGER,
                revoked INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
            """
            CREATE TABLE pending_intros (
                uuid TEXT PRIMARY KEY,
                secret BLOB NOT NULL
            )
            """.trimIndent(),
        )

    /**
     * Added in VERSION 8 (owner 2026-12-02, "Solicitudes de mensaje"). Someone who is not a contact
     * and whose intro carries no live invitation pass (an old/used/expired link) is no longer just
     * dropped silently: their self-chosen name lands here and the owner decides (accept / reject /
     * block). Only the uuid, the name they typed and when -- never message content (anything else
     * they send before being accepted is still dropped). Bounded by MessageRequestStore.MAX_ROWS.
     */
    private val V8_STATEMENTS: List<String>
        get() = listOf(
            """
            CREATE TABLE message_requests (
                uuid TEXT PRIMARY KEY,
                alias TEXT,
                received_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )

    /**
     * Added in VERSION 9 (owner 2026-12-02, group v2): each roster entry also keeps the member's
     * classical identity key, the SHA-256 of their ML-DSA key and the name they chose -- exactly what
     * the admin signed (GroupWire v2) -- so a member can reach another member who is not a contact,
     * and show their name. Keys and a self-chosen name only; never message content. Plain ALTERs, so
     * [create] and [migrate] produce the same shape.
     */
    val ALTER_STATEMENTS: List<String> get() = V9_STATEMENTS

    /**
     * Added in VERSION 10 (owner 2026-12-02). `chat_prefs`: per thread (a contact uuid or a group
     * thread key) whether it is pinned, muted (no notification) or archived. `key_changes`: a contact
     * whose identity key differs from the one pinned when they were added -- the owner decides
     * (accept the new key or block). Flags, ids and public keys only.
     */
    private val V10_STATEMENTS: List<String>
        get() = listOf(
            """
            CREATE TABLE chat_prefs (
                thread_key TEXT PRIMARY KEY,
                pinned INTEGER NOT NULL DEFAULT 0,
                muted INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
            """
            CREATE TABLE key_changes (
                uuid TEXT PRIMARY KEY,
                new_ik BLOB NOT NULL,
                seen_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )

    /**
     * Added in VERSION 12 (audit 16, 2026-12-28): the last sender certificate the relay issued us. Not a
     * secret (every message we send carries it). Kept so that, after the relay restarts, the app can
     * prove it held its uuid first even if the certificate has expired (the relay accepts it as proof
     * for up to 180 days). One row only.
     */
    private val V12_STATEMENTS: List<String>
        get() = listOf(
            """
            CREATE TABLE own_cert (
                id INTEGER PRIMARY KEY CHECK (id = 0),
                cert BLOB NOT NULL
            )
            """.trimIndent(),
        )

    private val V13_STATEMENTS: List<String>
        get() = listOf(
            """
            CREATE TABLE move_chain (
                idx INTEGER PRIMARY KEY,
                link BLOB NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE move_pending (
                uuid TEXT PRIMARY KEY
            )
            """.trimIndent(),
            """
            CREATE TABLE moved_away (
                old_uuid TEXT PRIMARY KEY,
                new_uuid TEXT NOT NULL,
                at INTEGER NOT NULL,
                noted INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )

    private val V9_STATEMENTS: List<String>
        get() = listOf(
            "ALTER TABLE group_members ADD COLUMN ik BLOB",
            "ALTER TABLE group_members ADD COLUMN pqik_hash BLOB",
            "ALTER TABLE group_members ADD COLUMN alias TEXT",
        )

    /**
     * PRAGMA statements must go through query()/rawQuery(), not execSQL() (verified on a real
     * device: execSQL's changed-row-count path rejects them with "unknown error (code 0)").
     * Audit 2026-11-12: two fixes. (1) An Android cursor is lazy -- `rawQuery(...).close()` without
     * stepping it never actually ran the statement, so it now steps it. (2) `secure_delete` is a
     * per-connection setting, not stored in the file, so setting it once at creation only covered
     * the very first session; [ChatDatabase.onOpen] now calls this on every open.
     */
    fun enableSecureDelete(db: SQLiteDatabase) {
        db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
    }

    fun create(db: SQLiteDatabase) {
        enableSecureDelete(db)
        for (sql in CREATE_STATEMENTS) db.execSQL(sql)
        for (sql in ALTER_STATEMENTS) db.execSQL(sql)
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
        if (oldVersion < 3) {
            enableSecureDelete(db)
            for (sql in V3_STATEMENTS) db.execSQL(sql)
        }
        if (oldVersion < 4) {
            for (sql in V4_STATEMENTS) db.execSQL(sql)
        }
        if (oldVersion < 5) {
            for (sql in V5_STATEMENTS) db.execSQL(sql)
        }
        if (oldVersion < 6) {
            for (sql in V6_STATEMENTS) db.execSQL(sql)
        }
        if (oldVersion < 7) {
            for (sql in V7_STATEMENTS) db.execSQL(sql)
        }
        if (oldVersion < 8) {
            for (sql in V8_STATEMENTS) db.execSQL(sql)
        }
        if (oldVersion < 9) {
            for (sql in V9_STATEMENTS) db.execSQL(sql)
        }
        if (oldVersion < 10) {
            for (sql in V10_STATEMENTS) db.execSQL(sql)
        }
        if (oldVersion < 11) {
            // VERSION 11 (owner 2026-12-13): optional full name the owner types for a contact; local only, never sent.
            db.execSQL("ALTER TABLE contacts ADD COLUMN full_name TEXT")
        }
        if (oldVersion < 12) {
            for (sql in V12_STATEMENTS) db.execSQL(sql)
        }
        if (oldVersion < 13) {
            for (sql in V13_STATEMENTS) db.execSQL(sql)
        }
    }
}
