package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Owner-reported 2026-12-01: the keyboard's trailing space made a normal name "invalid". */
class AliasNormalizeTest {
    @Test
    fun `keyboard trailing space and double spaces are cleaned`() {
        assertFalse(Primitives.isValidAlias("Juan "))
        assertEquals("Juan", Primitives.normalizeAlias("Juan "))
        assertEquals("Juan Perez", Primitives.normalizeAlias("  Juan   Perez "))
        assertTrue(Primitives.isValidAlias(Primitives.normalizeAlias("José 👍 ")))
    }
}
