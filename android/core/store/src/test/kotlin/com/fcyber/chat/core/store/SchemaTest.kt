package com.fcyber.chat.core.store

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Static test over the schema (PRODUCTION_PLAN.md A6 acceptance: "schema contains no
 * table/column for message text"). Pure JVM -- no SQLCipher native lib or Android Keystore
 * needed, so this runs as a normal unit test, unlike the rest of this module's tests.
 *
 * Audit 2026-11-12: the ONE deliberate exception is `unopened` (owner decision E2, received
 * messages not yet opened, at most 1 hour, deleted on open) plus `outbox` (sealed ciphertext
 * only). They are pinned here by exact shape, so any other table that starts carrying message
 * content -- or any widening of these two -- still fails this test.
 */
class SchemaTest {
    private val forbiddenColumnNames = setOf("text", "body", "plaintext", "message", "content", "quote")
    private val forbiddenTableNames = setOf("messages", "message", "inbox", "chat", "chats", "history")
    private val pendingTables = setOf("unopened", "outbox")

    private fun tableName(sql: String) = Regex("CREATE TABLE (\\w+)").find(sql)!!.groupValues[1]
    private fun columns(sql: String) = Regex("(?m)^\\s*(\\w+)\\s+(?:INTEGER|TEXT|BLOB)").findAll(sql).map { it.groupValues[1].lowercase() }.toList()

    @Test
    fun `no message tables at all`() {
        for (table in Schema.TABLES) assertFalse(table.lowercase() in forbiddenTableNames, "table name looks like a message table: $table")
        assertEquals(25, Schema.TABLES.size)
        assertEquals(Schema.TABLES.toSet(), Schema.CREATE_STATEMENTS.map(::tableName).toSet())
    }

    @Test
    fun `no column in any table looks like message text`() {
        for (sql in Schema.CREATE_STATEMENTS) {
            val cols = columns(sql)
            assertTrue(cols.isNotEmpty(), "could not parse columns from: $sql")
            for (col in cols) assertFalse(col in forbiddenColumnNames, "table ${tableName(sql)} has a column that looks like message text: $col")
        }
    }

    @Test
    fun `the only message-carrying tables are unopened and outbox, with exactly these columns`() {
        val shapes = Schema.CREATE_STATEMENTS.filter { tableName(it) in pendingTables }.associate { tableName(it) to columns(it) }
        assertEquals(listOf("mid", "peer", "kind", "payload", "quote_payload", "queued_at"), shapes["unopened"])
        assertEquals(listOf("wire_mid", "to_inbox", "sealed", "created_at"), shapes["outbox"])
        val payloadLike = Schema.CREATE_STATEMENTS.filter { tableName(it) !in pendingTables }
            .flatMap(::columns).filter { it.contains("payload") || it == "sealed" }
        assertEquals(emptyList<String>(), payloadLike, "message payload columns outside the two pending tables")
    }

    @Test
    fun `free-form TEXT columns are only aliases, version labels, and ids -- never message content`() {
        // Allowed TEXT fields: the contact's own alias, a purely local nickname, the terms-version
        // label on the consent record, the owner's own alias + UI language + appearance, the
        // id/peer/kind labels of a pending (unopened) message -- whose content is a BLOB -- and the
        // group metadata (VERSION 4, B.7): a group's hex id + name + the creator/admin uuids, and
        // each member row's group-id + uuid, and the left-group tombstone's group-id (VERSION 5),
        // and the blocked uuid (VERSION 6). All ids/labels, never message content.
        val freeTextColumns = Schema.CREATE_STATEMENTS.flatMap { sql ->
            Regex("(?m)^\\s*(\\w+)\\s+TEXT\\b").findAll(sql).map { it.groupValues[1].lowercase() }
        }
        assertEquals(
            listOf(
                "address", "address", "base_key_hex", "uuid", "uuid", "alias", "nickname", "full_name", "terms_version",
                "own_alias", "lang", "theme_mode", "accent", "mid", "peer", "kind",
                "group_id", "name", "created_by", "admin_uuid", "group_id", "uuid",
                "group_id",
                "uuid", // VERSION 6: blocked.uuid
                "uuid", // VERSION 7: pending_intros.uuid (invites has no TEXT column)
                "uuid", "alias", // VERSION 8: message_requests.uuid + the name the stranger typed
                "thread_key", "uuid", // VERSION 10: chat_prefs.thread_key, key_changes.uuid
                "uuid", "old_uuid", "new_uuid", // VERSION 13: move_pending.uuid, moved_away old -> new
            ).sorted(),
            freeTextColumns.sorted(),
        )
    }

    @Test
    fun `VERSION 9 only adds member keys and the member's chosen name to group_members`() {
        assertEquals(
            listOf(
                "ALTER TABLE group_members ADD COLUMN ik BLOB",
                "ALTER TABLE group_members ADD COLUMN pqik_hash BLOB",
                "ALTER TABLE group_members ADD COLUMN alias TEXT",
            ),
            Schema.ALTER_STATEMENTS,
        )
    }
}
