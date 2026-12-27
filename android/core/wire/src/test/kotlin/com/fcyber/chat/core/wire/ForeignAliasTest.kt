package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Audit 2026-12-26 (6th round): names sent by OTHER people are cleaned before they are shown. */
class ForeignAliasTest {
    @Test
    fun `invisible and direction characters are removed`() {
        assertEquals("Mamá", Primitives.cleanForeignAlias("Ma​má"))           // zero-width space
        assertEquals("tnemyap", Primitives.cleanForeignAlias("‮tnemyap"))   // right-to-left override
        assertEquals("Ana", Primitives.cleanForeignAlias("﻿Ana⁦"))      // BOM + isolate
        assertEquals("Juan Perez", Primitives.cleanForeignAlias("  Juan\n\t Perez  "))
    }

    @Test
    fun `normal names are unchanged`() {
        for (n in listOf("Fernando", "José María", "李小龍", "Ana 🙂")) assertEquals(n, Primitives.cleanForeignAlias(n))
    }

    @Test
    fun `long names are capped and nothing-left becomes empty`() {
        val r = Primitives.cleanForeignAlias("x".repeat(100))
        assertEquals(32, r.length)
        assertTrue(Primitives.isValidAlias(r))
        assertEquals("", Primitives.cleanForeignAlias("​‮\u0007"))
        assertEquals("", Primitives.cleanForeignAlias(""))
        val emojis = Primitives.cleanForeignAlias("🙂".repeat(40)) // 2 chars each: never split a pair
        assertTrue(emojis.length <= 32 && Primitives.isValidAlias(emojis))
    }
}
