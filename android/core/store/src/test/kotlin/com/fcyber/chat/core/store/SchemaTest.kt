package com.fcyber.chat.core.store

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Static test over the schema (PRODUCTION_PLAN.md A6 acceptance: "schema contains no
 * table/column for message text"). Pure JVM -- no SQLCipher native lib or Android Keystore
 * needed, so this runs as a normal unit test, unlike the rest of this module's tests.
 */
class SchemaTest {
    private val forbiddenColumnNames = setOf("text", "body", "plaintext", "message", "content", "quote")
    private val forbiddenTableNames = setOf("messages", "message", "inbox", "chat", "chats")

    @Test
    fun `no message tables at all`() {
        for (table in Schema.TABLES) assertFalse(table.lowercase() in forbiddenTableNames, "table name looks like a message table: $table")
        assertEquals(10, Schema.TABLES.size)
    }

    @Test
    fun `no column in any table looks like message text`() {
        for (sql in Schema.CREATE_STATEMENTS) {
            val tableName = Regex("CREATE TABLE (\\w+)").find(sql)!!.groupValues[1]
            val columnNames = Regex("(?m)^\\s*(\\w+)\\s+(?:INTEGER|TEXT|BLOB)").findAll(sql).map { it.groupValues[1].lowercase() }.toList()
            assertTrue(columnNames.isNotEmpty(), "could not parse columns from: $sql")
            for (col in columnNames) {
                assertFalse(col in forbiddenColumnNames, "table $tableName has a column that looks like message text: $col")
            }
        }
    }

    @Test
    fun `free-form TEXT columns are only aliases, version labels, and ids -- never message content`() {
        // The TEXT-ish free-form fields allowed in this phase are the contact's own alias
        // (PRODUCTION_PLAN.md A6: "contacts/pins" are explicitly in scope), a purely local
        // nickname override for a contact (2026-11-09, never sent anywhere, address-book-style
        // rename), the terms-version label on the consent record (2026-11-08 liability-protection
        // decision), and the owner's own alias + UI language + appearance choice on the profile
        // record (A9 onboarding/settings) -- confirm nothing else carries a free-form TEXT column.
        val freeTextColumns = Schema.CREATE_STATEMENTS.flatMap { sql ->
            Regex("(?m)^\\s*(\\w+)\\s+TEXT\\b").findAll(sql).map { it.groupValues[1].lowercase() }
        }
        assertEquals(
            listOf(
                "address", "address", "base_key_hex", "uuid", "uuid", "alias", "nickname", "terms_version",
                "own_alias", "lang", "theme_mode", "accent",
            ).sorted(),
            freeTextColumns.sorted(),
        )
        assertEquals(1, freeTextColumns.count { it == "alias" })
        assertEquals(1, freeTextColumns.count { it == "nickname" })
        assertEquals(1, freeTextColumns.count { it == "terms_version" })
        assertEquals(1, freeTextColumns.count { it == "own_alias" })
        assertEquals(1, freeTextColumns.count { it == "lang" })
        assertEquals(1, freeTextColumns.count { it == "theme_mode" })
        assertEquals(1, freeTextColumns.count { it == "accent" })
    }
}
